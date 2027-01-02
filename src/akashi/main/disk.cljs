(ns akashi.main.disk
  "The graph as of some event, on disk, so that the next start goes on from there and only
  the parts in use are in memory. The log stays what counts: this is made from it, and is made
  anew whenever it doesn't belong to the log or the code that is there.

  One SQLite file has the pages of DataScript's three indexes, packed, and what windows draw
  as plain rows, since going through all pages for that takes long. All of a save becomes true
  at once, along with the event it goes up to."
  (:require ["fs" :as fs]
            ["node:sqlite" :refer [DatabaseSync]]
            ["zlib" :as zlib]
            [akashi.log :as log]
            [akashi.main.index :as index]
            [akashi.projection :as projection]
            [cognitect.transit :as transit]
            [datascript.core :as d]
            [datascript.storage :as storage])
  (:require-macros [akashi.main.source :refer [fingerprint]]))

(def ^:private made-by
  "What is on disk was made by this, or is of no use."
  (str "1 " (fingerprint "akashi/projection.cljc" "akashi/main/disk.cljs"
                         "datascript/storage.cljs" "me/tonsky/persistent_sorted_set.cljs")))

(def ^:private tables "
  pragma journal_mode = wal;
  pragma synchronous = normal;
  create table if not exists about (k text primary key, v text) without rowid;
  create table if not exists pages (addr integer primary key, inside integer not null, body blob not null);
  create table if not exists nodes (e integer primary key, id text not null, kind text, label text, state text);
  create table if not exists links (e integer primary key, f integer, rel text, t integer, origin text);
  create index if not exists pages_inside on pages (addr) where inside = 1;")

(def ^:private at-hand "How many pages stay in memory, of some 20 KB each there." 3000)
(def ^:private too-much "How many unused pages there may be before they are looked for." 20000)

(defonce ^:private open (atom nil)) ; {:file :db :asked {sql statement} :storage :saved db :swept?}

;; --- pages -------------------------------------------------------------------

(def ^:private writer (transit/writer :json))
(def ^:private reader (transit/reader :json))

(defn- pack
  "Each column by itself, which packs better: they have much in common."
  [^js datoms addresses]
  (let [es #js [] as #js [] vs #js [] txs #js []]
    (.forEach datoms (fn [d] (.push es (:e d)) (.push as (:a d)) (.push vs (:v d)) (.push txs (:tx d))))
    (.zstdCompressSync ^js zlib (transit/write writer [(vec es) (vec as) (vec vs) (vec txs) (some-> addresses vec)]))))

(defn- unpack [body]
  (let [[es as vs txs addresses] (transit/read reader (.toString (.zstdDecompressSync ^js zlib body) "utf8"))]
    {:datoms    (into-array (map (fn [e a v tx] (d/datom e a v tx)) es as vs txs))
     :addresses (some-> addresses into-array)}))

(defn- ^js statement [sql]
  (or (get-in @open [:asked sql])
      (let [s (.prepare ^js (:db @open) sql)]
        (swap! open assoc-in [:asked sql] s)
        s)))

(defn- put! [sql & args]
  (let [^js s (statement sql)] (.apply (.-run s) s (into-array args))))

(defn- ^js one [sql & args]
  (let [^js s (statement sql)] (.apply (.-get s) s (into-array args))))

(defn- new-storage
  "`waiting` has the pages that were stored but aren't on disk yet, where they have to be found
  too. Should writing them fail, they stay there and go along with the next."
  []
  (let [waiting (js/Map.)
        nodes   (js/Map.)] ; those used last are at the end
    (with-meta
      (reify
        storage/IStorage
        (-store [_ pairs _unused]
          (doseq [[addr data] pairs] (.set waiting addr data)))
        (-restore [_ addr]
          (if-let [data (.get waiting addr)]
            (if (> addr 1) (unpack (.-body ^js data)) data)
            (if (> addr 1)
              (if-let [row (one "select body from pages where addr = ?" addr)]
                (unpack (.-body row))
                (throw (js/Error. (str "Part of the saved graph is missing: " addr))))
              (some->> (one "select v from about where k = ?" (str "part " addr)) .-v (transit/read reader)))))
        storage/IPages
        (-page [_ datoms addresses] #js {:body (pack datoms addresses) :inside (if addresses 1 0)})
        (-node [this addr]
          (when-let [node (.get nodes addr)]
            (storage/-used this addr node)
            node))
        (-used [_ addr node]
          (.delete nodes addr)
          (.set nodes addr node)
          (when (< at-hand (.-size nodes)) (.delete nodes (.-value (.next (.keys nodes)))))))
      {:waiting waiting})))

(defn- put-pages! [^js waiting]
  (.forEach waiting
            (fn [^js data addr]
              (if (> addr 1)
                (put! "insert or replace into pages values (?, ?, ?)" addr (.-inside data) (.-body data))
                (put! "insert or replace into about values (?, ?)" (str "part " addr) (transit/write writer data))))))

(defn- in-use
  "A js/Set of the addresses of all pages that the saved graph consists of. Only pages with
  others under them are read, which are few."
  []
  (let [inside (js/Map.)
        found  (js/Set.)
        root   (transit/read reader (.-v (one "select v from about where k = 'part 0'")))]
    (doseq [^js row (es6-iterator-seq (.iterate (statement "select addr, body from pages where inside = 1")))]
      (.set inside (.-addr row) (.-body row)))
    (loop [todo (list (:eavt root) (:aevt root) (:avet root))]
      (when-let [addr (first todo)]
        (.add found addr)
        (recur (if-let [body (.get inside addr)] (into (rest todo) (:addresses (unpack body))) (rest todo)))))
    found))

(defn- sweep!
  "Takes unused pages off the disk. Returns how many."
  []
  (let [used (in-use)
        gone (into [] (comp (map (fn [^js row] (.-addr row))) (remove #(.has used %)))
                   (.all (statement "select addr from pages")))]
    (doseq [addr gone] (put! "delete from pages where addr = ?" addr))
    (count gone)))

;; --- rows --------------------------------------------------------------------

(def ^:private told-by #{:resource/id :resource/kind :resource/label :resource/state
                         :edge/id :edge/from :edge/to :edge/rel :edge/origin})

(defn- put-row!
  "What windows draw of entity `e`, if it is anything they do."
  [facts e]
  (let [{:resource/keys [id kind label state] :edge/keys [from to rel origin] k :edge/id} facts]
    (if id
      (put! "insert or replace into nodes values (?, ?, ?, ?, ?)" e id (some-> kind name) label (some-> state name))
      (put! "delete from nodes where e = ?" e))
    (if k
      (put! "insert or replace into links values (?, ?, ?, ?, ?)" e from rel to (name origin))
      (put! "delete from links where e = ?" e))))

(defn- facts-at [db e] (into {} (map (juxt :a :v)) (d/datoms db :eavt e)))

(defn- put-all-rows! [db]
  (put! "delete from nodes")
  (put! "delete from links")
  (let [[e facts] (reduce (fn [[at facts] {:keys [e a v]}]
                            (if (= at e)
                              [at (if (told-by a) (assoc! facts a v) facts)]
                              (do (when at (put-row! (persistent! facts) at))
                                  [e (cond-> (transient {}) (told-by a) (assoc! a v))])))
                          [nil nil] (d/datoms db :eavt))]
    (when e (put-row! (persistent! facts) e))))

;; --- saving ------------------------------------------------------------------

;; The graph that the rows on disk are of once those of `ids` are written. Any other graph, as
;; after one was made anew, needs all of them written.
(defonce ^:private rows (atom {:db nil :ids #{}}))

(defn note! "Takes the report of a transaction on the live graph." [{:keys [db-before db-after tx-data]}]
  (swap! rows (fn [{:keys [db ids]}]
                (if (and db (identical? db db-before))
                  {:db db-after :ids (into ids (comp (filter (comp told-by :a)) (map :e)) tx-data)}
                  {:db nil :ids #{}}))))

(defn- ours? [db] (and (some? (:storage @open)) (identical? (:storage @open) (d/storage db))))

(defn- about [k] (some-> (one "select v from about where k = ?" k) .-v))
(defn- about! [k v] (put! "insert or replace into about values (?, ?)" k (str v)))

(defn- write-all!
  "What is waiting, the rows, and what it is all about."
  [db event ^js waiting sweep?]
  (let [unused (+ (.-size waiting) (js/Number (or (about "unused") 0)))
        {:keys [ids] of :db} @rows]
    (put-pages! waiting)
    (if (identical? db of) (doseq [e ids] (put-row! (facts-at db e) e)) (put-all-rows! db))
    (about! "made by" made-by)
    (about! "seq" (:event/seq event))
    (about! "at" (:event/at event))
    ;; once after each start too, so that what the log forgot isn't kept here for long
    (let [sweep? (and sweep? (or (not (:swept? @open)) (< too-much unused)))]
      (when sweep? (sweep!))
      (about! "unused" (if sweep? 0 unused))
      sweep?)))

(defn save!
  "Has `db` on disk, which is the graph as of `event`. What is there already isn't written
  again. `sweep?` when no earlier graph is in use any more, whose pages may then go."
  [db event {:keys [sweep?]}]
  (when (and @open
             (not (identical? db (:saved @open)))
             ;; an empty one shares its only pages with `projection/empty-db`
             (seq (d/datoms db :eavt)))
    (if (ours? db)
      (d/store db)
      ;; made in memory, by going through the log: it shares nothing with what is there
      (let [store (new-storage)]
        (d/store db store)
        (swap! open assoc :storage store)))
    (let [^js file    (:db @open)
          ^js waiting (:waiting (meta (:storage @open)))]
      (.exec file "begin")
      (let [swept? (try
                     (let [swept? (write-all! db event waiting sweep?)]
                       (.exec file "commit")
                       swept?)
                     (catch :default e
                       (when (.-isTransaction file) (.exec file "rollback"))
                       (throw e)))]
        (.clear waiting)
        (reset! rows {:db db :ids #{}})
        (swap! open #(cond-> (assoc % :saved db) swept? (assoc :swept? true)))
        nil))))

;; --- loading -----------------------------------------------------------------

(defn- position
  "As of which event the saved graph is, or nil if it is of another log, or from so long ago
  that events after it were dropped since."
  [log]
  (let [n (js/Number (or (about "seq") 0))]
    (when (and (pos? n) (>= n (log/earliest log))
               (= (js/Number (about "at")) (:event/at (log/event-at log n))))
      n)))

(defn- once-each
  "Ids and labels are in several of what is read. Here those that are equal are one text."
  []
  (let [texts (js/Map.)]
    (fn [text] (or (.get texts text) (do (.set texts text text) text)))))

(defn- saved-with [log near from-rows]
  (when (and @open (= made-by (about "made by")))
    (when-let [n (when-let [n (position log)] (when (<= (- (log/latest log) n) near) n))]
      (let [store (new-storage)
            db    (d/restore store)]
        (swap! open assoc :storage store :saved db)
        (reset! rows {:db db :ids #{}})
        {:position n
         :db       db
         :index    (from-rows (.iterate (statement "select e, id, kind, label, state from nodes"))
                              (.iterate (statement "select f, rel, t, origin from links"))
                              (once-each))}))))

(defn saved
  "The graph that was saved, as {:position :db :index}, or nil when there is none of any use,
  which one is that lacks more than `near` events."
  [log near]
  (saved-with log near index/from-rows))

(defn saved-slowly
  "Resolves to that, and leaves the app room to respond meanwhile. Nothing may be saved until then."
  [log near]
  (let [{:keys [index] :as found} (saved-with log near index/from-rows-slowly)]
    (if found (.then index #(assoc found :index %)) (js/Promise.resolve nil))))

(defn close! []
  (some-> ^js (:db @open) .close)
  (reset! open nil)
  (reset! rows {:db nil :ids #{}}))

(defn- remove-files! [file]
  (doseq [end ["" "-wal" "-shm"]] (fs/rmSync (str file end) #js {:force true})))

(defn- try-open! [file]
  ;; made by us first, as SQLite would let others read it
  (fs/closeSync (fs/openSync file "a" 0600))
  (let [^js db (DatabaseSync. file)]
    (try
      (.exec db tables)
      (reset! open {:file file :db db :asked {}})
      (catch :default e (.close db) (throw e)))))

(defn open!
  "One that is damaged is made anew: everything in it comes from the log."
  [file]
  (close!)
  (try (try-open! file)
       (catch :default _ (remove-files! file) (try-open! file)))
  nil)

(defn write!
  "A graph to a file of its own, which `take!` can take from another process."
  [file db event]
  (remove-files! file)
  (open! file)
  (save! db event {})
  (close!))

(defn take!
  "Goes on with the graph in the file `made`, in place of that in `file`."
  [file made]
  (close!)
  (remove-files! file)
  (fs/renameSync made file)
  (open! file))

(defn start-over!
  "For when what was saved turned out to be of no use."
  []
  (when-let [{:keys [file]} @open]
    (close!)
    (remove-files! file)
    (try-open! file)
    nil))
