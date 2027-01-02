(ns akashi.main.known
  "The last thing that was seen of each resource, which folders are watched, and where in the
  log each id is mentioned. All of it comes from the log, and is on disk as there can be
  hundreds of thousands: in memory that would be half a gigabyte.

  Each batch of events goes in at once, along with the number of its last one. So after a crash
  this is as of some event, and goes on from there."
  (:require ["fs" :as fs]
            ["node:sqlite" :refer [DatabaseSync]]
            [akashi.log :as log]
            [clio.extern.js.lines :as lines]
            [clojure.string :as str])
  (:require-macros [akashi.main.source :refer [fingerprint]]))

(def ^:private made-by (str "1 " (fingerprint "akashi/main/known.cljs" "akashi/log.cljc")))

(def ^:private tables "
  pragma journal_mode = wal;
  pragma synchronous = normal;
  create table if not exists about (k text primary key, v text) without rowid;
  create table if not exists latest (id text not null, source text not null, kind text, label text, repo text,
                                     at integer, sum integer not null, leads text, body text not null);
  create unique index if not exists latest_id on latest (id);
  create index if not exists latest_source on latest (source, kind, id);
  create index if not exists latest_kind on latest (kind);
  create index if not exists latest_repo on latest (source, repo) where repo is not null;
  create index if not exists latest_leads on latest (source) where leads is not null;
  create table if not exists mentions (id text, seq integer, primary key (id, seq)) without rowid;
  create table if not exists roots (seq integer primary key, path text, added integer);")

;; --- telling whether something is the same ------------------------------------

(defn- well-formed
  "Half of a pair of surrogates, as when a label was cut in the middle of one, can't be written."
  [^js s]
  (if (.isWellFormed s) s (.toWellFormed s)))

(defn clean
  "Data as it will be once it was written and read again."
  [x]
  (cond
    (string? x) (well-formed x)
    (map? x)    (reduce-kv (fn [m k v]
                             (let [k* (clean k) v* (clean v)]
                               (if (and (identical? k k*) (identical? v v*)) m (-> m (dissoc k) (assoc k* v*)))))
                           x x)
    (set? x)    (if (every? #(identical? % (clean %)) x) x (into #{} (map clean) x))
    (vector? x) (if (every? #(identical? % (clean %)) x) x (mapv clean x))
    (seq? x)    (mapv clean x)
    :else       x))

(defn- mix [h n] (let [h (js/Math.imul (bit-xor h n) 0x9E3779B1)] (bit-xor h (unsigned-bit-shift-right h 15))))

(defn- text-sum [h ^string s]
  (let [n (.-length s)]
    (loop [i 0 h (mix h n)]
      (if (< i n) (recur (inc i) (js/Math.imul (bit-xor h (.charCodeAt s i)) 0x01000193)) (mix h 7)))))

(defn- half-sum
  "Of data, whatever the order of what has none."
  [h x]
  (cond
    (string? x)     (text-sum (mix h 1) (well-formed x))
    (keyword? x)    (text-sum (mix h 2) (.-fqn x))
    (map? x)        (mix (mix (mix h 3) (count x)) (reduce-kv (fn [sum k v] (bit-or 0 (+ sum (mix (half-sum (half-sum h k) v) 11)))) 0 x))
    (set? x)        (mix (mix (mix h 4) (count x)) (reduce (fn [sum v] (bit-or 0 (+ sum (mix (half-sum h v) 13)))) 0 x))
    (sequential? x) (reduce half-sum (mix (mix h 5) (count x)) x)
    (nil? x)        (mix h 6)
    (true? x)       (mix h 8)
    (false? x)      (mix h 9)
    :else           (text-sum (mix h 10) (pr-str x)))) ; numbers

(defn sum
  "A whole number that is another one for other data, but for a chance of one in some 10^15."
  [x]
  (+ (* 4294967296 (bit-and (half-sum 0x2545F491 x) 0x1FFFFF))
     (unsigned-bit-shift-right (half-sum 0x811C9DC5 x) 0)))

;; Commits are read once and then told of again and again.
(def ^:private summed (js/WeakMap.))

(defn sum-once [resource]
  (or (.get summed resource)
      (let [n (sum resource)] (.set summed resource n) n)))

;; --- the file -----------------------------------------------------------------

(defonce ^:private open (atom nil)) ; {:file :db :asked {sql statement}}

(defn- ^js statement [sql]
  (or (get-in @open [:asked sql])
      (let [s (.prepare ^js (:db @open) sql)]
        (swap! open assoc-in [:asked sql] s)
        s)))

(defn- write! [sql & args] (let [^js s (statement sql)] (.apply (.-run s) s (into-array args))))
;; Without a file nothing is known.
(defn- ^js one [sql & args] (when @open (let [^js s (statement sql)] (.apply (.-get s) s (into-array args)))))
(defn- all [sql & args] (when @open (let [^js s (statement sql)] (array-seq (.apply (.-all s) s (into-array args))))))

(defn- about [k] (some-> (one "select v from about where k = ?" k) .-v))
(defn- about! [k v] (write! "insert or replace into about values (?, ?)" k (str v)))

(defn close! []
  (some-> ^js (:db @open) .close)
  (reset! open nil))

(defn- remove-files! [file]
  (doseq [end ["" "-wal" "-shm"]] (fs/rmSync (str file end) #js {:force true})))

(defn- try-open! [file]
  (fs/closeSync (fs/openSync file "a" 0600))
  (let [^js db (DatabaseSync. file)]
    (try
      (.exec db tables)
      (reset! open {:file file :db db :asked {}})
      (when-not (= made-by (or (about "made by") made-by)) (throw (js/Error. "Made by other code")))
      (catch :default e (.close db) (reset! open nil) (throw e)))))

(defn open!
  "One that is damaged, or was made by other code, is made anew."
  [file]
  (close!)
  (try (try-open! file)
       (catch :default _ (remove-files! file) (try-open! file)))
  nil)

(defn usable?
  "Whether what is in this file goes up to event `n` or further, and was made by this code."
  [file n]
  (and (fs/existsSync file)
       (let [^js db (DatabaseSync. file #js {:readOnly true})]
         (try
           (let [of #(some-> (.get (.prepare db "select v from about where k = ?") %) .-v)]
             (and (= made-by (of "made by")) (<= n (js/Number (or (of "seq") 0)))))
           (catch :default _ false)
           (finally (.close db))))))

(defn all-in-one-file!
  "What was written last is in a file beside it, and stays there when another process has this
  open. To be called before the file is moved."
  []
  (let [^js db (:db @open)]
    (.exec db "pragma busy_timeout = 10000")
    (when-not (zero? (.-busy (.get (.prepare db "pragma wal_checkpoint(truncate)"))))
      (throw (js/Error. "What is known can't be written, as something else is reading it")))))

(defn move! [file to]
  (remove-files! to)
  (fs/renameSync file to))

(defn start-over! []
  (when-let [{:keys [file]} @open]
    (close!)
    (remove-files! file)
    (try-open! file)
    nil))

(defn position
  "As of which event this is, as {:seq :id}."
  []
  {:seq (js/Number (or (about "seq") 0)) :id (not-empty (about "id"))})

(defn source-of [id] (some-> (one "select source from latest where id = ?" id) .-source keyword))

;; --- events -------------------------------------------------------------------

(def ^:private leading
  "Who tells of commits that others have, which git then looks for."
  #{:github :race :discord})

(defn- leads
  "The ids of commits that a resource leads to."
  [source edges]
  (when (leading source)
    (not-empty (str/join "\n" (sort (into #{} (comp (map second) (filter #(str/starts-with? % "commit:"))) edges))))))

(defonce ^:private changes (atom {})) ; {source how often anything of it changed}

(defn version
  "Another one once something a source told is different. For what takes long to work out."
  [source]
  [(:file @open) (get @changes source 0)])

(defn- put! [source at {:resource/keys [id kind label] :keys [attrs edges] :as resource}]
  (write! "insert or replace into latest (id, source, kind, label, repo, at, sum, leads, body) values (?, ?, ?, ?, ?, ?, ?, ?, ?)"
          id (name source) (subs (str kind) 1) label (or (:github/repo attrs) (:git/repo attrs)) at (sum resource) (leads source edges) (pr-str resource)))

(defn- track-one! [{:event/keys [seq at source type data] :as event}]
  ;; it may have been another source's until now
  (when-let [id (:resource/id data)]
    (doseq [s (distinct [source (source-of id)]) :when s] (swap! changes update s inc)))
  (doseq [id (log/mentioned event)]
    (write! "insert or ignore into mentions values (?, ?)" id seq))
  (case type
    :workspace/root-added   (write! "insert or replace into roots values (?, ?, 1)" seq (:path data))
    :workspace/root-removed (write! "insert or replace into roots values (?, ?, 0)" seq (:path data))
    :resource/observed      (put! source at data)
    ;; commands look these up
    :knowledge/note-added   (put! source at {:resource/id (:resource/id data) :resource/kind :note})
    (:resource/removed
     :knowledge/note-removed) (write! "delete from latest where id = ?" (:resource/id data))
    nil))

(defn- at-once! [f]
  (let [^js db (:db @open)]
    (.exec db "begin")
    (try (f) (.exec db "commit")
         (catch :default e (when (.-isTransaction db) (.exec db "rollback")) (throw e)))
    nil))

(defn track!
  "Takes in the next events, of which the last one has this `id`."
  [events id]
  (when (seq events)
    (at-once! (fn []
                (run! track-one! events)
                (about! "made by" made-by)
                (about! "seq" (:event/seq (peek events)))
                (about! "id" id)))))

(defn forget!
  "Where things were mentioned, for events up to and including `through` that `kept?` doesn't have."
  [through kept?]
  (let [gone (into [] (comp (map #(.-seq ^js %)) (remove kept?))
                   (all "select distinct seq from mentions where seq <= ?" through))]
    (.exec ^js (:db @open) "create temp table if not exists gone (seq integer primary key)")
    (at-once! (fn []
                (doseq [n gone] (write! "insert or ignore into gone values (?)" n))
                (write! "delete from mentions where seq in (select seq from gone)")
                (write! "delete from gone")))))

;; --- asking -------------------------------------------------------------------

(def ^:private read-body (lines/reader))

(defn- ->resource [^js row] (assoc (read-body (.-body row)) :source (keyword (.-source row))))

(defn resource [id] (when id (some-> (one "select source, body from latest where id = ?" id) ->resource)))

(defn- of-kinds [kinds] (str " and kind in (" (str/join ", " (repeat (count kinds) "?")) ")"))
(defn- spelled [kinds] (map #(subs (str %) 1) kinds))

(defn resources-from
  "All of a source, or only those of these `kinds`, in the order of their ids."
  ([source] (map ->resource (all "select source, body from latest where source = ? order by id" (name source))))
  ([source kinds]
   (map ->resource (apply all (str "select source, body from latest where source = ?" (of-kinds kinds) " order by id")
                          (name source) (spelled kinds)))))

(defn of-repo
  "What a source told of one repository, which has it in its :github/repo or :git/repo."
  [source repo]
  (map ->resource (all "select source, body from latest where source = ? and repo = ? order by id" (name source) repo)))

(defn ids-from
  ([source] (map #(.-id ^js %) (all "select id from latest where source = ?" (name source))))
  ([source kinds]
   (map #(.-id ^js %) (apply all (str "select id from latest where source = ?" (of-kinds kinds)) (name source) (spelled kinds)))))

(defn any-from? [source] (some? (one "select 1 from latest where source = ? limit 1" (name source))))

(defn labels-from
  "[kind id label] of those of these `kinds`."
  [source kinds]
  (map (fn [^js row] [(keyword (.-kind row)) (.-id row) (.-label row)])
       (apply all (str "select kind, id, label from latest where source = ?" (of-kinds kinds)) (name source) (spelled kinds))))

(defn leads-from
  "The ids of commits that anything of a source leads to."
  [source]
  (mapcat #(str/split (.-leads ^js %) #"\n")
          (all "select leads from latest where source = ? and leads is not null" (name source))))

(defonce ^:private told (atom {})) ; {source [version js/Map of id to sum]}

(defn- told-by
  "Of all that a source told, the sums. Git asks for its tens of thousands every few seconds,
  mostly without any news, so they stay in memory until there is."
  ^js [source]
  (let [now (version source) [before ours] (@told source)]
    (if (= now before)
      ours
      (let [ours (js/Map.)]
        (doseq [^js row (all "select id, sum from latest where source = ?" (name source))] (.set ours (.-id row) (.-sum row)))
        (swap! told assoc source [now ours])
        ours))))

(defn gone
  "The ids of what a source told that `present`, a js/Set, doesn't have."
  [source present]
  (into [] (remove #(.has ^js present %)) (es6-iterator-seq (.keys (told-by source)))))

(defn- sums
  "A function that gives [source sum] of an id. For many, all of a source are fetched together."
  [source n]
  (let [one (fn [id] (when-let [row (one "select source, sum from latest where id = ?" id)] [(keyword (.-source row)) (.-sum row)]))]
    (if (< n 500)
      one
      (let [ours (told-by source)]
        (fn [id] (if-let [sum (.get ours id)] [source sum] (one id)))))))

(defn unclaimed
  "Those of these resources that no other source told of last."
  [source resources]
  (let [resources (if (counted? resources) resources (vec resources))
        known     (sums source (count resources))]
    (filter #(contains? #{nil source} (first (known (:resource/id %)))) resources)))

(defn told?
  "A function of an id and a sum: whether that is how this source told of it last. For some `n`."
  [source n]
  (let [known (sums source n)]
    (fn [id sum] (= [source sum] (known id)))))

(defn news
  "Which of these resources are not known like this, or were told by another source."
  [source resources]
  (let [resources (if (counted? resources) resources (vec resources))
        told?     (told? source (count resources))]
    (remove (fn [r] (told? (:resource/id r) (sum-once r))) resources)))

(defn mark-of-repo
  "Another number when what a source told of these `kinds` in one repository is different."
  [source repo kinds]
  (let [^js row (apply one (str "select count(*) n, total(sum % 2147483647) a, total(sum % 1000003) b from latest where source = ? and repo = ?" (of-kinds kinds))
                       (name source) repo (spelled kinds))]
    [(.-n row) (.-a row) (.-b row)]))

(defn mentions [id n most]
  (map #(.-seq ^js %) (all "select seq from mentions where id = ? and seq <= ? order by seq desc limit ?" id n most)))

(defn roots-at [n]
  (reduce (fn [roots ^js row] (if (= 1 (.-added row)) (conj roots (.-path row)) (disj roots (.-path row))))
          (sorted-set) (all "select path, added from roots where seq <= ? order by seq" n)))
