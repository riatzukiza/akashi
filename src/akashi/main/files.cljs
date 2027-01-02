(ns akashi.main.files
  "Watches the workspace roots."
  (:require ["chokidar" :as chokidar]
            ["fs" :as fs]
            ["crypto" :as crypto]
            ["path" :as path]
            [akashi.main.ignore :as ignore]
            [akashi.main.markdown :as markdown]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(def max-entries
  "Per root. Beyond this the graph stops being readable and watches get costly."
  5000)

(def ignored-names
  "Skipped everywhere, also outside git repositories."
  #{".git" "node_modules" ".shadow-cljs" ".cpcache" ".venv" "__pycache__" ".cache"})

(defn file-id [p] (str "file:" p))

(defonce ^:private watchers (atom {}))

(defonce ^:private private-to-us (atom nil)) ; the folder with our log and what you typed

(defn root-of
  "The folder you added that a path is in, the innermost if there are more."
  [p]
  (last (sort-by count (filter #(util/inside? % p) (store/roots)))))

(defn real-path
  "Where a path leads, or nil if that is nowhere."
  [p]
  (try (fs/realpathSync p) (catch :default _ nil)))

(defn- linked [snapshot ids]
  (update snapshot :edges into (map #(vector "links to" %)) ids))

(defn- describe [root p]
  (when-let [stat (try (fs/lstatSync p) (catch :default _ nil))]
    (let [dir? (.isDirectory stat)]
      (store/snapshot (file-id p)
                      (if dir? :directory :file)
                      (path/basename p)
                      (cond-> {:file/path p}
                        (not dir?) (assoc :file/size (.-size stat)
                                          :file/modified (js/Math.round (.-mtimeMs stat))))
                      (when (not= p root)
                        [["in" (file-id (path/dirname p))]])))))

(defn reachable?
  "Whether a path is in a folder that was added, and not among what is skipped everywhere.
  Takes the path as it is, so give it the real one."
  [p]
  (when-let [root (when-not (some-> @private-to-us (util/inside? p)) (root-of p))]
    (not-any? ignored-names (str/split (path/relative root p) (re-pattern path/sep)))))

(defn lineage
  "Snapshots of a file or folder that isn't watched, as git ignores it or there are too many,
  and of the folders it is in, up to one that is. With only their paths, so that they
  differ from what the watcher says if it finds them after all. Not those that documents.cljs
  has, which knows more of them, unless it is what asks: then `theirs` is only #{:files}."
  ([p] (lineage p #{:files :documents}))
  ([p theirs]
   (when-let [root (root-of p)]
     (->> (iterate #(when (not= root %) (path/dirname %)) p)
          (take-while #(and % (not (theirs (store/source-of (file-id %))))))
          (map #(some-> (describe root %) (update :attrs select-keys [:file/path])))
          (remove nil?)))))

(defn- path-of [id] (subs id (count "file:")))

(defn known
  "The paths of what is on the graph because it is in a folder you added, all or only those of
  these `kinds`."
  [& kinds]
  (map path-of (if kinds (store/ids-from :files kinds) (store/ids-from :files))))

(defn- with-names
  "Snapshots of the files with [[wiki links]], linked to what those mean among `paths`.
  `wikis` is {path {:snapshot :names}}."
  [wikis paths]
  (let [index (markdown/by-name paths)]
    (for [[p {:keys [snapshot names]}] wikis]
      (linked snapshot (into [] (comp (keep #(markdown/named index p %)) (remove #{p}) (map file-id)) names)))))

;; Paths that the watcher told of since `touched!` was last asked.
(defonce ^:private touched (atom #{}))

(defn touched!
  "The paths of what came, went or changed since this was last asked."
  []
  (let [paths @touched] (reset! touched #{}) paths))

(defn- watch-root! [root private-dir on-status on-rules-changed]
  (let [seen    (atom #{})
        pending (atom #{})
        ready?  (atom false)
        closed? (atom false)
        full?   (atom false)
        repos   (atom #{root})
        wikis   (atom {}) ; what `with-names` takes
        hidden  (atom (ignore/existing root))
        ;; someone who adds an ignored folder by hand wants to see what is in it
        filter? (not (ignore/ignored? root))
        enter-repo! (fn [p]
                      (when (and (not (@repos p)) (fs/existsSync (path/join p ".git")))
                        (swap! repos conj p)
                        (swap! hidden into (ignore/existing p))))
        ignored (fn [p _stats]
                  (cond
                    (= p root) false
                    (contains? ignored-names (path/basename p)) true
                    ;; our own log: watching it would record itself forever
                    (util/inside? private-dir p) true
                    (and filter? (contains? @hidden p)) true
                    (contains? @seen p) false
                    (>= (count @seen) max-entries) (do (reset! full? true) true)
                    :else (do (enter-repo! p) (swap! seen conj p) false)))
        watcher (chokidar/watch root #js {:ignored                ignored
                                          :followSymlinks         false
                                          :ignorePermissionErrors true})
        record! (fn [paths ignored-paths]
                  (when-not @closed?
                    (doseq [p ignored-paths]
                      (swap! seen disj p)
                      (.unwatch watcher p))
                    (let [news  (vec (for [p paths
                                           :let [s (when-not (ignored-paths p) (describe root p))
                                                 {:keys [ids names]} (when s (markdown/targets root p file-id))]]
                                       {:path p :snapshot (some-> s (linked ids)) :names names}))
                          here  (filter :snapshot news)
                          gone  (into #{} (comp (remove :snapshot) (map :path)) news)
                          ;; what a name means can only change when a file comes or goes
                          named? (some (fn [{:keys [path names snapshot]}]
                                         (or (seq names) (not= (some? snapshot) (some? (store/resource (file-id path))))))
                                       news)]
                      (swap! wikis #(reduce (fn [m {:keys [path names] :as new}]
                                              (if (seq names) (assoc m path new) (dissoc m path)))
                                            % news))
                      (store/update! :files
                                     (concat (map :snapshot (remove (comp seq :names) here))
                                             (when (and named? (seq @wikis))
                                               (with-names @wikis
                                                 (->> (concat (filter #(util/inside? root %) (known :file))
                                                              (for [{:keys [snapshot path]} here :when (= :file (:resource/kind snapshot))] path))
                                                      (into #{} (remove gone))))))
                                     (map file-id gone)))))
        ;; batching turns a burst of writes to one file into one event a second
        flush!  (fn []
                  (when (and @ready? (seq @pending))
                    (let [paths @pending]
                      (reset! pending #{})
                      (-> (if filter?
                            (ignore/check @repos (disj paths root))
                            (js/Promise.resolve #{}))
                          (.then #(record! paths %))
                          (.catch #(js/console.error "could not record files:" %))))))
        timer   (js/setInterval flush! 1000)
        note!   (fn [p]
                  (swap! pending conj p)
                  (when @ready? (swap! touched conj p))
                  (when (and @ready? filter? (= ".gitignore" (path/basename p)))
                    (on-rules-changed root)))]
    (doto watcher
      (.on "add" note!)
      (.on "addDir" note!)
      (.on "change" note!)
      (.on "unlink" (fn [p] (swap! seen disj p) (note! p)))
      (.on "unlinkDir" (fn [p] (swap! seen disj p) (note! p)))
      (.on "error" (fn [e] (js/console.error "watch error:" (.-message e))))
      (.on "ready"
           (fn []
             ;; deleted while we were not running, or ignored since
             (doseq [p (known) :when (util/inside? root p)] (note! p))
             (reset! ready? true)
             (flush!)
             (on-status root (if @full? :limited :ok)))))
    {:close (fn []
              (reset! closed? true)
              (js/clearInterval timer)
              (.close watcher))}))

(defn sync-roots!
  "Starts and stops watchers to match the roots in the log."
  [private-dir on-status]
  (reset! private-to-us (or (real-path private-dir) private-dir))
  (let [roots (store/roots)]
    (doseq [[root {:keys [close]}] @watchers :when (not (roots root))]
      (close)
      (swap! watchers dissoc root)
      ;; nested roots: keep what another root still covers
      (store/update! :files []
                     (->> (known)
                          (filter #(and (util/inside? root %) (not (root-of %))))
                          (map file-id))))
    (doseq [root roots :when (not (@watchers root))]
      (if (fs/existsSync root)
        (swap! watchers assoc root
               (watch-root! root private-dir on-status
                            ;; different rules can reveal files as well as hide them
                            (fn [root]
                              (when-let [{:keys [close]} (@watchers root)]
                                (close)
                                (swap! watchers dissoc root)
                                (sync-roots! private-dir on-status)))))
        (on-status root :missing)))))

(defn stop! []
  (doseq [{:keys [close]} (vals @watchers)] (close))
  (reset! watchers {}))

(defn safe-path
  "Path of a known file, re-checked at the moment of use: a parent directory may
  have been swapped for a symlink leading out of the workspace."
  [resource]
  (let [p    (get-in resource [:attrs :file/path])
        real (path/join (fs/realpathSync (path/dirname p)) (path/basename p))]
    (when-not (root-of p)
      (throw (js/Error. "That file is outside the workspace")))
    (when-not (or (contains? (store/roots) p) (root-of real))
      (throw (js/Error. "That path now leads outside the workspace")))
    p))

(def ^:private preview-bytes (* 256 1024))

(defn- version-of [buf]
  (.. (crypto/createHash "sha256") (update buf) (digest "hex")))

(defn- line-end
  "nil when they are mixed: an editor would make them all the same."
  [text]
  (let [crlf (count (re-seq #"\r\n" text))
        cr   (count (re-seq #"\r" text))
        lf   (count (re-seq #"\n" text))]
    (cond (zero? cr) "\n" (= crlf cr lf) "\r\n")))

(defn preview
  "{:text, :version}, or with :read-only, why it can't be edited here. Lines end in \\n
  whatever they end in on disk; `write!` puts that back."
  [resource]
  (let [p    (safe-path resource)
        stat (fs/lstatSync p)]
    (when (.isFile stat)
      (let [fd  (fs/openSync p "r")
            all (js/Buffer.alloc (min preview-bytes (.-size stat)))
            buf (try (.subarray all 0 (fs/readSync fd all 0 (.-length all) 0))
                     (finally (fs/closeSync fd)))
            text (.toString buf "utf8")
            why  (cond
                   (> (.-size stat) (.-length buf))          "only the first 256 KB are shown"
                   (not (.equals buf (js/Buffer.from text))) "not UTF-8 text"
                   (nil? (line-end text))                    "it mixes kinds of line ends")]
        (if (.includes buf 0)
          {:text "(binary file)" :read-only "binary"}
          (cond-> {:text (.replace text (js/RegExp. "\r\n" "g") "\n")}
            why       (assoc :read-only why)
            (not why) (assoc :version (version-of buf))))))))

(defn write!
  "Replaces the text of a file, unless it is no longer the `version` that was edited."
  [resource version text]
  (let [p (safe-path resource)]
    (when-not (.isFile (fs/lstatSync p))
      (throw (js/Error. "That is not a regular file")))
    (let [now (fs/readFileSync p)]
      (when-not (= version (version-of now))
        (throw (js/Error. "Not saved: the file has changed on disk since you opened it. :e! loads the new text and drops your edits.")))
      (fs/writeFileSync p (.replace text (js/RegExp. "\n" "g") (line-end (.toString now "utf8")))
                        #js {:flag (bit-or fs/constants.O_WRONLY fs/constants.O_TRUNC
                                           (or fs/constants.O_NOFOLLOW 0))}))))
