(ns akashi.main.documents
  "All Markdown files and PDFs in the folders you added and how they link to each other, for the
  view of documents. It leaves none out for being too many, as the watcher does. What they link to
  is recorded, so that it is on the graph: websites, what is on GitHub, and files left out."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.main.address :as address]
            [akashi.main.files :as files]
            [akashi.main.ignore :as ignore]
            [akashi.main.markdown :as markdown]
            [akashi.main.remote :as remote]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [akashi.main.web :as web]
            [akashi.markdown :as reading]
            [clojure.string :as str]
            [reagent.core :as r]))

(defonce ^{:doc "{:files {path {:stamp :root :title :mentions :to}} :pictures [root path], :pdfs {path {:stamp :root}},
  and by path what each links :out to and what links :in to it}. :to is {address destination}. What is on GitHub
  goes by its id in place of a path."}
  library (r/atom nil))

(defonce ^{:doc "{:done :of} while many files are being read."} progress (r/atom nil))

(def ^:private types
  {".png" "image/png" ".jpg" "image/jpeg" ".jpeg" "image/jpeg" ".gif" "image/gif"
   ".webp" "image/webp" ".svg" "image/svg+xml" ".avif" "image/avif"})

(def ^:private pdf? address/pdf?)
(defn- type-of [p] (types (str/lower-case (path/extname p))))
(defn id->path [id] (when (and (string? id) (str/starts-with? id "file:/")) (path/normalize (subs id 5))))

;; --- how they link -----------------------------------------------------------

(def ^:private main-branches #{"" "HEAD" "main" "master"})

(defn- clones
  "{owner/name folders} of the repositories you have that are on GitHub."
  []
  (reduce (fn [m [slug dir]] (update m slug (fnil conj (sorted-set)) dir)) {}
          (for [{:keys [attrs edges]} (store/resources-from :git)
                :let  [dir (:git/repo attrs)]
                [rel to] edges
                :when (and dir (= "hosted at" rel))]
            [(subs to (count "github:")) dir])))

(defn- own-copy
  "Your own copy of a file on GitHub, if the link was to how it is now and not to another
  branch or an old version. Of several, the one closest to the file `p` that links to it."
  [clones p id]
  (let [{:keys [kind slug ref] at :path} (when id (remote/parse id))]
    (when (and (= :file kind) (contains? clones slug)
               (or (main-branches ref) (= ref (get-in (store/resource (str "github:" slug)) [:attrs :github/default-branch]))))
      (->> (clones slug)
           (sort-by (fn [dir] [(- (if p (markdown/shared p (str dir "/x")) 0)) (count dir) dir]))
           (some (fn [dir]
                   (let [to (path/join dir (if (= "" at) "README.md" at))]
                     (when (and (files/reachable? to) (fs/existsSync to)) to))))))))

(defn- lead
  "Where a mention in the file at `p` leads, see markdown/destination."
  [{:keys [files names clones]} p [how written]]
  (let [{:keys [root to]} (get files p)]
    (if (= :url how)
      (let [{:keys [id part] :as there} (get to written)]
        (if-let [own (own-copy clones p id)] (cond-> {:path own} part (assoc :part part)) there))
      (when-let [found (markdown/named (get names root) p written)] {:path found}))))

(defn- connect
  "The library with these files, and who links to whom worked out."
  [{:keys [files pictures pdfs clones]}]
  (let [names   (update-vals (group-by first (concat (map (fn [[p f]] [(:root f) p]) (concat files pdfs)) pictures))
                             #(markdown/by-name (map second %)))
        library {:files files :pictures pictures :pdfs pdfs :clones clones :names names}
        target  (fn [{:keys [path id]}] (or path (some-> id remote/same)))
        out     (into {} (keep (fn [[p {:keys [mentions]}]]
                                 (when-let [to (seq (into [] (comp (keep #(target (lead library p %))) (remove #{p}) (distinct))
                                                          mentions))]
                                   [p to])))
                      files)]
    (assoc library :out out
           :in (reduce-kv (fn [m p all] (reduce #(update %1 %2 conj p) m all)) {} out))))

(defn- stamp [^js stat] [(.-mtimeMs stat) (.-size stat)])

(defn- read-file [root p stamp]
  (let [{:keys [title mentions]} (some-> (markdown/read-text p) reading/about)]
    {:stamp stamp :root root :title title :mentions mentions
     :to    (into {} (keep (fn [[how url]]
                             (when (= :url how) (when-let [d (markdown/destination root p url)]
                                                   [url (merge d (some-> (:web d) remote/address))]))))
                  mentions)}))

;; --- finding them ------------------------------------------------------------

(def ^:private at-once 32)

(defn- in-folder
  "Resolves to {:folders :files} of what is in `dir`, adding what git ignores there to `hidden`."
  [hidden filter? dir]
  (-> (.readdir (.-promises fs) dir #js {:withFileTypes true})
      (.then (fn [entries]
               (.then (if (and filter? (some #(= ".git" (.-name ^js %)) entries)) (ignore/look-up dir) (js/Promise.resolve nil))
                      (fn [more]
                        (swap! hidden into more)
                        (reduce (fn [found ^js e]
                                  (let [p (path/join dir (.-name e))]
                                    (cond
                                      (or (files/ignored-names (.-name e)) (contains? @hidden p)) found
                                      (.isDirectory e)                                          (update found :folders conj p)
                                      (and (.isFile e) (or (markdown/markdown? p) (pdf? p) (type-of p))) (update found :files conj p)
                                      :else                                                     found)))
                                {} entries)))))
      (.catch (constantly nil)))) ; gone, or not ours to read

(defn- walk
  "Resolves to the Markdown files, PDFs and pictures below `root`."
  [root]
  (let [filter? (not (ignore/ignored? root))]
    (.then (if filter? (ignore/look-up root) (js/Promise.resolve #{}))
           (fn [ignored]
             (let [hidden (atom ignored)]
               (letfn [(step [todo found]
                         (if (empty? todo)
                           found
                           (.then (js/Promise.all (into-array (map #(in-folder hidden filter? %) (take at-once todo))))
                                  (fn [all]
                                    (step (into (drop at-once todo) (mapcat :folders) all)
                                          (into found (mapcat :files) all))))))]
                 (step (list root) [])))))))

(defn- stats
  "Resolves to {path stamp} of those that are still there."
  [paths]
  (letfn [(step [todo found]
            (if (empty? todo)
              found
              (.then (js/Promise.all
                      (into-array (for [p (take 200 todo)]
                                    (.then (.lstat (.-promises fs) p) #(vector p (stamp %)) (constantly nil)))))
                     (fn [all] (step (drop 200 todo) (into found (remove nil?) all))))))]
    (js/Promise.resolve (step paths {}))))

(def ^:private slice-ms "Reading goes on for this long before windows get a turn." 12)

(defn- read-all
  "Resolves to {path file} for `todo`, a list of [root path stamp]."
  [todo]
  (js/Promise.
   (fn [resolve reject]
     (let [total (count todo)]
       (letfn [(step [todo found]
                 (try
                   (let [end (+ (js/Date.now) slice-ms)]
                     (loop [todo todo found found]
                       (cond
                         (empty? todo) (do (reset! progress nil) (resolve found))
                         (< end (js/Date.now))
                         (do (when (< 200 total) (reset! progress {:done (count found) :of total}))
                             (js/setTimeout step 4 todo found))
                         :else (let [[root p stamp] (first todo)]
                                 (recur (rest todo) (assoc found p (read-file root p stamp)))))))
                   (catch :default e (reset! progress nil) (reject e))))]
         (step todo {}))))))

(defn scan!
  "Looks for what changed in any folder you added. Resolves to the paths of the Markdown files that did."
  []
  (.then (js/Promise.all (into-array (map walk (store/roots))))
         (fn [found]
           (let [known    (:files @library)
                 clones   (clones)
                 paths    (into [] (comp cat (distinct) (filter #(or (contains? known %) (files/reachable? %)))) found)
                 pictures (into #{} (comp (filter type-of) (map #(vector (files/root-of %) %))) paths)]
             (.then (stats (filter #(or (markdown/markdown? %) (pdf? %)) paths))
                    (fn [stamps]
                      (let [rooted (into {} (comp (remove (comp pdf? key)) (map (fn [[p s]] [p [(files/root-of p) s]]))) stamps)
                            pdfs   (into {} (comp (filter (comp pdf? key)) (map (fn [[p s]] [p {:root (files/root-of p) :stamp s}]))) stamps)
                            same?  (fn [p] (let [{:keys [root stamp]} (get known p)] (= [root stamp] (rooted p))))
                            todo   (for [[p [root s]] rooted :when (not (same? p))] [root p s])
                            gone   (remove rooted (keys known))]
                        (.then (read-all todo)
                               (fn [fresh]
                                 (when (or (nil? @library) (seq fresh) (seq gone) (not= [pictures pdfs clones] ((juxt :pictures :pdfs :clones) @library)))
                                   ;; one may have been looked at meanwhile, but then it is only read again
                                   (reset! library (connect {:files (into (apply dissoc (or known {}) gone) fresh) :pictures pictures :pdfs pdfs :clones clones})))
                                 (into (set gone) (keys fresh)))))))))))

(defn look!
  "Reads one file again right away, if it changed."
  [p]
  (when (and p @library (markdown/markdown? p))
    (let [{:keys [files]} @library
          now (when (files/reachable? p) (try (stamp (fs/lstatSync p)) (catch :default _ nil)))]
      (cond
        (and now (not= now (:stamp (get files p))))
        (reset! library (connect (assoc-in @library [:files p] (read-file (files/root-of p) p now))))
        (and (nil? now) (contains? files p))
        (reset! library (connect (update @library :files dissoc p)))))))

;; --- one of them -------------------------------------------------------------

(defn- real
  "What is at a path in a folder you added: [kind real-path], or nil. Follows symlinks, but
  only to somewhere else in those folders."
  [p]
  (when (and p (files/reachable? p))
    (when-let [to (files/real-path p)]
      (when (files/reachable? to)
        (let [stat (fs/statSync to)]
          (cond (.isDirectory stat) [:folder to] (.isFile stat) [:file to]))))))

(defn landing
  "Where going to `id` ends up: in a folder, at what introduces it."
  [id]
  (let [p (id->path id) [kind to] (real p)]
    (cond
      ;; some of what is on the web is more than a page, such as an issue on GitHub
      (str/starts-with? (str id) "web:") (:id (remote/address (subs id 4)))
      (remote/parse id) id
      (nil? p)         nil
      (= :folder kind) (files/file-id (or (some (fn [n] (when (some #{n} (try (fs/readdirSync to) (catch :default _ nil)))
                                                          (path/join to n)))
                                                ["README.md" "readme.md" "Readme.md" "index.md" "INDEX.md"])
                                          to))
      :else            (files/file-id (or to p)))))

(defn resource
  "A file that needn't be on the graph, as if it were, for what is done to a document."
  [id]
  (let [[kind to] (real (id->path id))]
    (if (= :file kind) (store/snapshot id :file (path/basename to) {:file/path to} []) (remote/resource id))))

(defn label [id]
  (if-let [p (id->path id)]
    (path/basename p)
    (let [{:keys [title label]} (remote/brief @remote/known id)] (or title label))))

(defn- shortened [root p] (if root (path/join (path/basename root) (path/relative root p)) p))

(defn- brief [library p]
  (let [root (files/root-of p)]
    {:id     (files/file-id p)
     :label  (path/basename p)
     :title  (get-in library [:files p :title])
     :folder (shortened root (path/dirname p))}))

(defn- on-web [web mention]
  (let [u (try (js/URL. web) (catch :default _ nil))]
    (when u {:mention mention :state :web :url web :label (str/replace (.-hostname u) #"^www\." "")
             :folder (str (.-pathname u) (.-search u))})))

(defn- entry [library p mention]
  (let [{:keys [web id part] to :path} (lead library p mention)]
    (cond
      id  (assoc (remote/brief @remote/known id) :mention mention :part part)
      web (on-web web mention)
      (= p to) {:mention mention :state :here :part part}
      to  (merge (brief library to) {:mention mention :part part :state (or (first (real to)) :missing)})
      ;; a name nothing has yet: it would go beside this one
      (= :name (first mention))
      (let [n  (str/replace (second mention) #"^(\.{0,2}/)+" "")
            to (path/join (path/dirname p) (if (markdown/markdown? n) n (str n ".md")))]
        (merge (brief library to) {:mention mention :state :missing})))))

(defn- in-it [library dir]
  (for [^js e (try (fs/readdirSync dir #js {:withFileTypes true}) (catch :default _ nil))
        :let [p (path/join dir (.-name e))]
        :when (and (not (files/ignored-names (.-name e))) (or (.isDirectory e) (contains? (:files library) p) (contains? (:pdfs library) p)))]
    (assoc (brief library p) :state (if (.isDirectory e) :folder :file))))

(defn- on-github-at
  "The id of what a file in a repository of yours is on GitHub."
  [clones p]
  (when-let [[dir slug] (->> (for [[slug dirs] clones, dir dirs :when (util/inside? dir p)] [dir slug])
                             (sort-by (fn [[dir slug]] [(- (count dir)) slug])) first)]
    (remote/file-id slug "" (path/relative dir p))))

(defn- remote-page [library id]
  (let [known @remote/known
        {:keys [mentions to files markdown? kind status]} (get known id)
        this? #(= (remote/same id) (some-> % remote/same))
        ;; a file there goes on to other files there, but from elsewhere you go to your own
        own   (fn [other] (when-not (str/starts-with? id "github-file:") (own-copy (:clones library) nil other)))]
    (assoc (remote/brief known id)
           :url       (remote/url id)
           :markdown? (boolean markdown?)
           :folder?   (= :folder kind)
           :own       (some-> (own-copy (:clones library) nil id) files/file-id)
           :status    status
           :out       (if (= :folder kind)
                        (mapv #(assoc (remote/brief known (:id %)) :kind (if (:folder? %) :directory :file)) files)
                        (into [] (keep (fn [[_ written :as mention]]
                                         (let [{:keys [web here? part] other :id} (get to written)]
                                           (cond (or here? (this? other)) {:mention mention :state :here :part part}
                                                 (own other) (assoc (brief library (own other)) :mention mention :part part :state :file)
                                                 other (assoc (remote/brief known other) :mention mention :part part)
                                                 web   (on-web web mention)))))
                              mentions))
           :in        (into (vec (sort-by (juxt :folder :label) (map #(brief library %) (get-in library [:in (remote/same id)]))))
                            (for [[other {:keys [to]}] known
                                  :when (and (not (this? other)) (some #(this? (:id %)) (vals to)))]
                              (remote/brief known other))))))

(defn page
  "What there is to say about the document `id`, without its text: how it is linked."
  [library id]
  (if-not (id->path id)
    (when (remote/parse id) (remote-page library id))
    (let [p (id->path id)]
    (let [[kind _] (real p)]
      (assoc (brief library p)
             :path      p
             :state     (cond kind kind (files/reachable? p) :missing :else :outside)
             :markdown? (markdown/markdown? p)
             :pdf?      (pdf? p)
             :github    (when (= :file kind) (on-github-at (:clones library) p))
             :modified  (first (:stamp (or (get-in library [:files p]) (get-in library [:pdfs p]))))
             :out       (if (= :folder kind)
                          (vec (sort-by (juxt :state :label) (in-it library p)))
                          (into [] (keep #(entry library p %)) (get-in library [:files p :mentions])))
             :in        (->> (get-in library [:in p]) (map #(brief library %)) (sort-by (juxt :folder :label)) vec))))))

(defn among
  "[from to] of the links between the documents around a page, of which it is no part itself."
  [library {:keys [id in out]}]
  (let [key-of (fn [id] (or (id->path id) (remote/same id)))
        by     (into {} (comp (keep :id) (remove #{id}) (map (juxt key-of identity))) (concat in out))
        known  @remote/known]
    (vec (distinct (for [[k from] by
                         to       (if (id->path from)
                                    (get-in library [:out k])
                                    (keep #(some-> (:id %) key-of) (vals (:to (get known from)))))
                         :let     [to (get by to)]
                         :when    (and to (not= from to))]
                     [from to])))))

(def ^:private most 80)

(defn- typed-address
  "The id of what someone typed or pasted: an address on the web, owner/name or owner/name#12."
  [text]
  (let [text (str/trim (str text))]
    (or (:id (remote/address text))
        (when-let [[_ slug n] (re-matches #"([\w-]+/[\w.-]+)#(\d{1,9})" text)] (str "issue:" (str/lower-case slug) "#" n))
        (when (and (re-matches #"[\w-]+/[\w.-]+" text) (not (markdown/markdown? text))) (remote/file-id text "" "")))))

(defn- on-github
  "The issues and pull requests on the graph with all of these words."
  [words]
  (when (seq words)
    (for [source [:github :race]
          {:resource/keys [id kind label] :keys [attrs]} (store/resources-from source)
          :when (#{:issue :pull-request} kind)
          :let [all (str (str/lower-case label) " " id)]
          :when (every? #(str/includes? all %) words)]
      [1 (- (or (:github/created attrs) 0)) id])))

(defn found
  "{:total :all} of the documents with every word of `text` in their title or path, those named
  after it first, then those changed last. Also :address, what `text` is itself the address of."
  [{:keys [files pdfs] :as library} text]
  (let [words (remove str/blank? (str/split (str/lower-case (str text)) #"\s+"))
        hits  (for [[p {:keys [title stamp]}] (concat files pdfs)
                    :let [title (str/lower-case (str title)) name (str/lower-case (path/basename p)) all (str title " " (str/lower-case p))]
                    :when (every? #(str/includes? all %) words)]
                [(if (every? #(or (str/includes? name %) (str/includes? title %)) words) 0 1) (- (first stamp)) p])]
    (let [hits  (concat hits (on-github words))
          known @remote/known]
      {:total   (count hits)
       :address (some->> (typed-address text) (remote/brief known))
       :all     (mapv (fn [[_ at p]]
                        (assoc (if (id->path (str "file:" p)) (brief library p) (remote/brief known p)) :modified (- at)))
                      (take most (sort hits)))})))

(def ^:private largest-picture (* 8 1024 1024))

(defn picture
  "As a data: address, since windows can't read files."
  [id]
  (let [[kind to] (real (id->path id))
        type      (some-> to type-of)]
    (when (and (= :file kind) type (<= (.-size (fs/statSync to)) largest-picture))
      (str "data:" type ";base64," (.toString (fs/readFileSync to) "base64")))))

(defn pdf
  "One of yours, or one that was fetched, in base64."
  [id]
  (let [[kind to] (real (id->path id))]
    (when-let [^js bytes (if (and (= :file kind) (pdf? to) (<= (.-size (fs/statSync to)) web/most-pdf))
                           (fs/readFileSync to)
                           (remote/pdf id))]
      (.toString bytes "base64"))))

(defn create!
  "Starts a document that something links to but that isn't there. Never replaces anything."
  [id]
  (let [p (id->path id)]
    (when-not (and p (markdown/markdown? p) (files/reachable? p))
      (throw (js/Error. "Only a Markdown file in a folder you added can be created here")))
    ;; a folder on the way may be a symlink that leads elsewhere
    (let [there (first (drop-while #(not (fs/existsSync %)) (iterate path/dirname (path/dirname p))))]
      (when-not (some-> (files/real-path there) files/reachable?)
        (throw (js/Error. "That path leads outside the workspace"))))
    (fs/mkdirSync (path/dirname p) #js {:recursive true})
    (fs/writeFileSync p (str "# " (path/basename p (path/extname p)) "\n\n") #js {:flag "wx"})))

;; --- on the graph ------------------------------------------------------------

(defn- links-of
  "Ids on the graph of all that the file at `p` links to, there or not."
  [library p]
  (let [{:keys [mentions to]} (get-in library [:files p])]
    (into #{} (comp (mapcat (fn [[how written :as mention]]
                              (let [{:keys [web path]} (if (= :url how) (get to written) (lead library p mention))]
                                (cond web (address/graph-ids web) path [(files/file-id path)]))))
                    (remove #{(files/file-id p)}))
          mentions)))

(defn- last-part [p] (last (remove str/blank? (str/split p #"/"))))

(defn- elsewhere
  "Snapshots of what an id that is no file is about, and of the website or repository it is on."
  [clones id]
  (let [repo (fn [slug] (store/snapshot (str "github:" slug) :github-repo slug
                                        {:github/repo slug :github/url (str "https://github.com/" slug)} nil))
        {:keys [kind slug number] p :path} (address/parse id)]
    (cond
      (str/starts-with? id "github:") [(repo (subs id (count "github:")))]

      (str/starts-with? id "web:")
      (let [url (subs id (count "web:")) site (web/site url) ^js u (js/URL. url)]
        [(store/snapshot (str "site:" site) :site site {:web/site site :web/url (.-origin u)} nil)
         (store/snapshot id :page (or (some-> (last-part (.-pathname u)) address/decoded) site)
                         {:web/site site :web/url url} [["in" (str "site:" site)]])])

      (= :file kind)
      [(repo slug)
       (store/snapshot id :page (last-part p) {:web/site "github.com" :web/url (address/url id)}
                       (cond-> [["in" (str "github:" slug)]]
                         (own-copy clones nil id) (conj ["copied to" (files/file-id (own-copy clones nil id))])))]

      kind
      [(repo slug)
       (store/snapshot id kind (str "#" number) {:github/repo slug :github/number number :github/url (address/url id)}
                       [["in" (str "github:" slug)]])])))

(defn snapshots
  "All that documents link to and nobody else reports, and the documents that do when there are
  too many files for them to be watched, with the folders they are in."
  [{:keys [files clones] :as library}]
  (let [links (into {} (keep (fn [p] (when-let [to (not-empty (links-of library p))] [p to]))) (keys files))
        all   (into #{} (mapcat val) links)
        there (fn [id] (contains? #{nil :documents} (:source (store/resource id))))
        paths (into (set (keys links)) (comp (keep id->path) (filter files/reachable?) (filter #(fs/existsSync %))) all)
        local (into {} (comp (mapcat #(files/lineage % #{:files})) (map (juxt :resource/id identity))) paths)
        web   (into {} (comp (remove id->path)
                             ;; it was written as an issue, but is known to be a pull request
                             (remove #(and (str/starts-with? % "issue:") (not (there (str/replace % #"^issue:" "pr:")))))
                             (remove #(and (str/starts-with? % "pr:") (contains? all (remote/same %)) (there %)))
                             (mapcat #(elsewhere clones %))
                             (map (juxt :resource/id identity)))
                    all)]
    (concat (for [[id s] local] (update s :edges into (map #(vector "links to" %)) (links (id->path id))))
            (store/unclaimed :documents (vals web)))))

(defonce ^:private recorded (atom nil)) ; {:library :at}

(def ^:private again-ms "What others report may have come or gone meanwhile." 60000)

(defn record!
  "Puts what documents link to on the graph, if that may have changed."
  []
  (let [now (js/Date.now) {:keys [library at]} @recorded]
    (when (and @akashi.main.documents/library
               (or (not (identical? library @akashi.main.documents/library)) (< again-ms (- now at))))
      (reset! recorded {:library @akashi.main.documents/library :at now})
      (store/reconcile! :documents (snapshots @akashi.main.documents/library)))))
