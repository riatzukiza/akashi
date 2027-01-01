(ns akashi.main.markdown
  "Where the links in a Markdown file lead: to other files, to what is on GitHub
  and to other websites."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.main.address :as address]
            [akashi.main.util :as util]
            [akashi.markdown :as markdown]
            [clojure.string :as str]))

(def max-bytes "Larger ones were generated, and would hold everything up." (* 1024 1024))

(defn markdown? [p] (boolean (re-find #"(?i)\.(md|markdown|mdx)$" p)))

;; --- by name -----------------------------------------------------------------

(defn- without-extension [p] (if (markdown? p) (subs p 0 (.lastIndexOf p ".")) p))

(defn by-name
  "What `named` looks in: the paths under each name they go by, whatever the case. A PDF only
  goes by all of its name, as it may be beside a note that is called the same."
  [paths]
  (reduce (fn [m p]
            (let [file (str/lower-case (path/basename p)) short (without-extension file)]
              (cond-> (update m file conj p)
                (not (or (= file short) (str/ends-with? file ".pdf"))) (update short conj p))))
          {} paths))

(defn shared
  "How many folders two paths have in common."
  [a b]
  (count (take-while true? (map = (str/split a #"/") (str/split b #"/")))))

(defn named
  "The path that a wiki link in the file at `p` means, or nil. A name may start with folders.
  Of several with the same name it is the one closest to `p`."
  [index p link]
  (let [link (str/lower-case (str/replace link #"^(\.{0,2}/)+" ""))]
    (->> (get index (path/basename link))
         (filter (fn [to]
                   (let [to (str/lower-case to)]
                     (some #(str/ends-with? % (str "/" link)) [to (without-extension to)]))))
         (sort-by (fn [to] [(- (shared p to)) (count (str/split to #"/")) to]))
         first)))

;; --- by address --------------------------------------------------------------

(defn- top-of
  "The repository a file is in, or else the folder that was added: where \"/\" starts."
  [root p]
  (loop [dir (path/dirname p)]
    (cond
      (or (= root dir) (not (util/inside? root dir))) root
      (fs/existsSync (path/join dir ".git"))          dir
      :else                                           (recur (path/dirname dir)))))

(defn- decoded [s] (try (js/decodeURIComponent s) (catch :default _ s)))

(defn- local-path [root p url]
  (let [to (decoded (first (str/split url #"[?#]" 2)))]
    (cond
      (or (str/blank? to) (str/starts-with? to "//")) nil
      (not (path/isAbsolute to)) (path/resolve (path/dirname p) to)
      (util/inside? root to)     (path/resolve to)
      :else                      (path/join (top-of root p) (path/relative "/" to)))))

(defn destination
  "Where an address in the file at `p`, below `root`, leads: {:web address}, or a :path and maybe
  the :part of it, whether or not that exists. nil for what is neither, such as mailto:."
  [root p url]
  (cond
    (re-find #"(?i)^https?:" url)                         {:web url}
    (re-find #"(?i)^[a-z][a-z0-9+.-]*:" url)              nil
    (re-find #"(?i)^(www\.|[^/]+@[^/]+\.[^/]+$)" url) nil
    (str/starts-with? url "#")                            {:path p :part (decoded (subs url 1))}
    :else (when-let [to (local-path root p url)]
            (let [part (second (re-find #"#(.+)$" url))]
              (cond-> {:path to} part (assoc :part (decoded part)))))))

(defn read-text
  "The text of a file, nil if it is too large or not a file. Not through a symlink, which may
  lead out of the workspace."
  [p]
  (try (let [stat (fs/lstatSync p)]
         (when (and (.isFile stat) (<= (.-size stat) max-bytes))
           (fs/readFileSync p "utf8")))
       (catch :default _ nil)))

(defn targets
  "What the Markdown file at `p`, below `root`, links to: {:ids :names}, the ids whether or not
  that exists, and the names for `named` to look up. `file-id` gives the id of a path."
  [root p file-id]
  (when (markdown? p)
    (when-let [text (read-text p)]
      (let [{:keys [urls names]} (markdown/links text)]
        {:names names
         :ids   (into #{}
                      (comp (mapcat (fn [url]
                                      (let [{:keys [web path]} (destination root p url)]
                                        (cond web (address/graph-ids web) path [(file-id path)]))))
                            (remove #{(file-id p)}))
                      urls)}))))
