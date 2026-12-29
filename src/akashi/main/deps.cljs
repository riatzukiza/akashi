(ns akashi.main.deps
  "What the projects in the workspace depend on: packages from npm and Maven, and
  Clojure namespaces requiring one another. Reads only files that package managers
  already wrote; it never runs them."
  (:require ["fs" :as fs]
            ["module" :as node-module]
            ["path" :as path]
            [akashi.main.files :as files]
            [akashi.main.store :as store]
            [cljs.reader :as edn]
            [cljs.tools.reader :as reader]
            [cljs.tools.reader.reader-types :as reader-types]
            [clojure.set :as set]
            [clojure.string :as str]))

(def max-packages
  "Per project and ecosystem, closest first. Large web projects lock thousands."
  300)

;; --- reading, once per change ------------------------------------------------

(def ^:private max-bytes (* 32 1024 1024))

(defonce ^:private cache (atom {})) ; path -> {:stamp :value}
(defonce ^:private touched (atom #{}))

(defn- cached
  "(f p), or nil without such a file. A file that can't be read right now, perhaps
  because it is half written, keeps the value it had."
  [p f]
  (swap! touched conj p)
  (let [stat (try (fs/lstatSync p) (catch :default _ nil))]
    (if-not (and stat (.isFile stat) (<= (.-size stat) max-bytes))
      (do (swap! cache dissoc p) nil)
      (let [stamp [(.-mtimeMs stat) (.-size stat)]
            old   (@cache p)]
        (if (= stamp (:stamp old))
          (:value old)
          (let [value (try (f p) (catch :default _ (:value old)))]
            (swap! cache assoc p {:stamp stamp :value value})
            value))))))

(defn- slurp [p] (fs/readFileSync p "utf8"))
(defn- read-json [p] (cached p #(js/JSON.parse (slurp %))))
(defn- read-edn [p]
  (cached p #(edn/read-string {:default (fn [_tag value] value)} (slurp %))))

;; --- packages ----------------------------------------------------------------
;; An ecosystem is {:packages {id {:name :version :needs #{id}}}, :direct {id relation}}

(def ^:private needs "depends on")
(def ^:private develops-with "develops with")

(defn- package-id [ecosystem package version]
  (str "package:" (name ecosystem) ":" package "@" version))

(defn- entries [^js o] (map vec (js/Object.entries (or o #js {}))))

(defn- parent-folders
  "Where Node looks for a dependency of the package at `at`, nearest first."
  [at]
  (loop [at at, acc []]
    (if (= "" at)
      (conj acc "")
      (let [i (.lastIndexOf at "node_modules/")]
        (recur (if (pos? i) (subs at 0 (dec i)) "") (conj acc at))))))

(defn npm
  "`present?` tells whether a path from the lock file is installed; optional
  packages for other platforms are locked too."
  [^js manifest ^js lock present?]
  (let [locked  (into {}
                      (filter (fn [[at ^js p]]
                                (and (str/includes? at "node_modules/")
                                     (.-version p)
                                     (or (not (.-optional p)) (present? at)))))
                      (entries (when lock (.-packages lock))))
        name-of (fn [at] (subs at (+ (.lastIndexOf at "node_modules/") 13)))
        id-of   (fn [at] (package-id :npm (name-of at) (.-version ^js (locked at))))
        find-in (fn [at dependency]
                  (some #(when (locked %) (id-of %))
                        (map #(str % (when (seq %) "/") "node_modules/" dependency)
                             (parent-folders at))))
        found   (reduce (fn [m [at ^js p]]
                          (let [wanted (mapcat (comp #(map first %) entries)
                                               [(.-dependencies p) (.-optionalDependencies p)
                                                (.-peerDependencies p)])]
                            (update m (id-of at)
                                    (fn [old]
                                      {:name    (name-of at)
                                       :version (.-version p)
                                       :needs   (into (:needs old #{}) (keep #(find-in at %)) wanted)}))))
                        {} locked)
        direct  (for [[rel wanted] [[develops-with (.-devDependencies manifest)]
                                    [needs (.-optionalDependencies manifest)]
                                    [needs (.-dependencies manifest)]]
                      [dependency version] (entries wanted)]
                  {:rel rel :name dependency :version version
                   :id  (or (find-in "" dependency) (package-id :npm dependency version))})]
    {:direct   (into {} (map (juxt :id :rel)) direct)
     :packages (into found (for [{:keys [id name version]} direct :when (not (found id))]
                             [id {:name name :version version :needs #{}}]))}))

(defn- maven-name
  "Maven coordinates; `nrepl` is short for `nrepl/nrepl`."
  [sym]
  (str (or (namespace sym) (name sym)) "/" (name sym)))

(defn- jar-package
  "Which package a jar in the local Maven repository belongs to."
  [jar]
  (when-let [[_ group artifact] (re-find #"/repository/(.+)/([^/]+)/[^/]+/[^/]+\.jar$" jar)]
    (str (str/replace group "/" ".") "/" artifact)))

(defn maven
  "`declared` is {name version}. `classpath` is what shadow-cljs saved after
  resolving them, or nil."
  [declared {:keys [dependencies deps-resolved]}]
  (let [chosen  (into {} (map (fn [[sym version]] [(maven-name sym) version])) (keys deps-resolved))
        chosen  (merge declared chosen)
        id-of   #(package-id :maven % (chosen %))
        ;; the compiler itself, which shadow-cljs adds to every project
        tools   (when deps-resolved
                  (remove declared (map (comp maven-name first) dependencies)))]
    {:direct   (merge (into {} (map (juxt id-of (constantly develops-with))) tools)
                      (into {} (map (juxt id-of (constantly needs))) (keys declared)))
     :packages (into (into {} (map (fn [n] [(id-of n) {:name n :version (chosen n) :needs #{}}]))
                           (keys declared))
                     (for [[[sym version] wanted] deps-resolved]
                       [(id-of (maven-name sym))
                        {:name    (maven-name sym)
                         :version version
                         :needs   (into #{} (comp (map (comp maven-name first))
                                                  (filter chosen) (map id-of))
                                        wanted)}]))}))

(defn nearest
  "Ids of up to `n` packages, those the project names itself first."
  [n {:keys [direct packages]}]
  (loop [seen #{} level (sort (keys direct))]
    (let [level (->> level (remove seen) distinct (take (- n (count seen))))]
      (if (empty? level)
        seen
        (recur (into seen level) (sort (mapcat (comp :needs packages) level)))))))

;; --- namespaces --------------------------------------------------------------

(defn- read-ns-form [text features]
  (let [in (reader-types/string-push-back-reader text)]
    (binding [reader/*data-readers* {}
              reader/*default-data-reader-fn* (fn [_tag value] value)]
      (loop [tries 3]
        (when (pos? tries)
          (let [form (reader/read {:read-cond :allow :features features :eof nil} in)]
            (if (and (seq? form) (= 'ns (first form))) form (recur (dec tries)))))))))

(defn- required [form clauses]
  (for [[clause & specs] (filter seq? form)
        :when (clauses clause)
        spec  specs
        :let  [lib (if (vector? spec) (first spec) spec)]
        :when (and (or (symbol? lib) (string? lib))
                   ;; only a name for keywords; nothing is loaded
                   (not (and (vector? spec) (some #{:as-alias} spec))))]
    lib))

(defn parse-ns
  "{:name :needs}, or nil. `platforms` are those the file is for. :needs has
  [platform lib] pairs; :macros is a platform of its own, since macros are Clojure
  code that ClojureScript only uses while compiling."
  [text platforms]
  (let [forms (keep (fn [p] (when-let [f (read-ns-form text #{p})] [p f])) platforms)]
    (when-let [n (second (second (first forms)))]
      {:name  (str n)
       :needs (into #{}
                    (remove #(= n (second %)))
                    (for [[platform form] forms
                          [as clauses]    {platform #{:require :use}
                                           :macros  #{:require-macros :use-macros}}
                          lib             (required form clauses)]
                      [as lib]))})))

(defn- platforms-of [p]
  (case (path/extname p) ".clj" [:clj] ".cljs" [:cljs] [:cljs :clj]))

(def ^:private language
  "What every namespace uses says nothing about any of them."
  #{"org.clojure/clojure" "org.clojure/clojurescript"})

(defn jar-namespaces
  "Names of the Clojure sources in a jar, from the directory at its end."
  [jar]
  (let [fd (fs/openSync jar "r")]
    (try
      (let [size   (.-size (fs/fstatSync fd))
            read   (fn [start n]
                     (let [buf (js/Buffer.alloc n)] (fs/readSync fd buf 0 n start) buf))
            tail-n (min size 65557) ; the end record and its longest comment
            tail   (read (- size tail-n) tail-n)
            end    (.lastIndexOf tail (js/Buffer.from #js [0x50 0x4b 5 6]))
            _      (when (neg? end) (throw (js/Error. "not a jar")))
            dir    (read (.readUInt32LE tail (+ end 16)) (.readUInt32LE tail (+ end 12)))]
        (loop [at 0, acc []]
          (if (or (> (+ at 46) (.-length dir)) (not= 0x02014b50 (.readUInt32LE dir at)))
            acc
            (let [n     (.readUInt16LE dir (+ at 28))
                  entry (.toString dir "utf8" (+ at 46) (+ at 46 n))]
              (recur (+ at 46 n (.readUInt16LE dir (+ at 30)) (.readUInt16LE dir (+ at 32)))
                     (if-let [[_ p] (re-find #"^(.+)\.clj[cs]?$" entry)]
                       (conj acc (-> p (str/replace "/" ".") (str/replace "_" "-")))
                       acc))))))
      (finally (fs/closeSync fd)))))

(defn- npm-name
  "The package behind an import like \"react-dom/client\", or nil if Node has it."
  [import]
  (when-not (or (node-module/isBuiltin import) (str/starts-with? import "."))
    (let [[a b] (str/split import #"/")]
      (if (str/starts-with? import "@") (str a "/" b) a))))

;; --- the whole picture -------------------------------------------------------

(def ^:private manifests #{"package.json" "shadow-cljs.edn" "deps.edn"})

(defn- project-id [dir] (str "project:" dir))
(defn- ns-id [p] (str "namespace:" p))

(defn- maven-declared [dir]
  (into {}
        (concat
         (for [[sym spec] (:deps (read-edn (path/join dir "deps.edn")))]
           [(maven-name sym) (or (:mvn/version spec) (:git/tag spec) (:git/sha spec) "local")])
         (for [[sym version] (:dependencies (read-edn (path/join dir "shadow-cljs.edn")))]
           [(maven-name sym) (str version)]))))

(defn duplicates
  "Ids of npm packages that a project has in more than one version. Maven always
  settles on one."
  [{:keys [packages] :as ecosystem}]
  (->> (nearest js/Infinity ecosystem)
       (group-by #(:name (packages %)))
       vals
       (filter next)
       (into [] cat)
       sort
       vec))

(defn- read-project [dir manifest-paths]
  (let [^js manifest (or (read-json (path/join dir "package.json")) #js {})
        classpath    (when (some #(= "shadow-cljs.edn" (path/basename %)) manifest-paths)
                       (read-edn (path/join dir ".shadow-cljs" "classpath.edn")))
        ecosystems   {:npm   (npm manifest (read-json (path/join dir "package-lock.json"))
                                  #(fs/existsSync (path/join dir %)))
                      :maven (maven (maven-declared dir) classpath)}
        shown        (into {} (for [[k e] ecosystems] [k (nearest max-packages e)]))]
    {:dir       dir
     :label     (or (.-name manifest) (path/basename dir))
     :manifests manifest-paths
     :total     (reduce + (map #(count (nearest js/Infinity %)) (vals ecosystems)))
     :duplicates (not-empty (duplicates (:npm ecosystems)))
     :direct    (for [[k e] ecosystems, [id rel] (:direct e) :when ((shown k) id)] [rel id])
     :packages  (into {} (for [[k e] ecosystems, id (shown k)]
                           [id (-> (get-in e [:packages id])
                                   (assoc :ecosystem k)
                                   (update :needs set/intersection (shown k)))]))
     ;; import name -> package id, for what the project names itself
     :npm-names (into {} (for [id (keys (:direct (:npm ecosystems))) :when ((:npm shown) id)]
                           [(get-in ecosystems [:npm :packages id :name]) id]))
     :jars      (let [ids (into {} (for [id (:maven shown)]
                                     [(get-in ecosystems [:maven :packages id :name]) id]))]
                  (for [jar (:files classpath)
                        :let [n (jar-package jar)]
                        :when (and (ids n) (not (language n)))]
                    [jar (ids n)]))}))

(defn- describe-project [{:keys [dir label manifests total direct packages duplicates]}]
  (store/snapshot (project-id dir) :project label
                  {:project/path dir
                   :project/packages total
                   :project/duplicates duplicates
                   :project/packages-shown (when (< (count packages) total) (count packages))}
                  (concat direct (map #(vector "described by" (files/file-id %)) manifests))))

(defn- describe-packages
  "Projects share the packages they have in common."
  [projects]
  (for [[id {:keys [name version ecosystem needs]}]
        (apply merge-with (fn [a b] (update a :needs into (:needs b))) {} (map :packages projects))]
    (store/snapshot id :package name
                    {:package/name name :package/version version
                     :package/from (case ecosystem :npm "npm" :maven "Maven")}
                    (map #(vector "depends on" %) needs))))

(defn- describe-namespaces [projects sources]
  (let [by-dir     (into {} (map (juxt :dir identity)) projects)
        project-of (fn [p]
                     (loop [dir (path/dirname p)]
                       (or (by-dir dir)
                           (let [parent (path/dirname dir)] (when (not= parent dir) (recur parent))))))
        parsed     (for [p sources
                         :let [n (cached p #(parse-ns (slurp %) (platforms-of %)))]
                         :when n]
                     (assoc n :path p :project (project-of p)))
        by-name    (group-by :name parsed)
        in-jars    (into {} (for [{:keys [dir jars]} projects]
                              [dir (into {} (for [[jar id] jars, n (cached jar jar-namespaces)]
                                              [n id]))]))]
    (for [{:keys [name needs path project]} parsed]
      (store/snapshot
       (ns-id path) :namespace name
       {:namespace/name name :namespace/path path}
       (cons ["defined in" (files/file-id path)]
             (mapcat (fn [[platform lib]]
                       (if (string? lib)
                         (when-let [id (get (:npm-names project) (npm-name lib))]
                           [["requires" id]])
                         (let [rel   (if (= :macros platform) "uses macros from" "requires")
                               runs? (fn [f] (some #{(if (= :macros platform) :clj platform)}
                                                   (platforms-of (:path f))))
                               found (filter runs? (by-name (str lib)))
                               ours  (filter #(= (:dir project) (:dir (:project %))) found)]
                           (if (seq found)
                             (for [f (if (seq ours) ours found) :when (not= path (:path f))]
                               [rel (ns-id (:path f))])
                             (when-let [id (get-in in-jars [(:dir project) (str lib)])]
                               [[rel id]])))))
                     needs))))))

(defn describe
  "Snapshots for everything the files at `paths` declare or require."
  [paths]
  (reset! touched #{})
  (let [projects (for [[dir ps] (group-by path/dirname (filter (comp manifests path/basename) paths))]
                   (read-project dir (sort ps)))
        sources  (filter #(re-find #"\.clj[cs]?$" %) paths)
        result   (doall (concat (map describe-project projects)
                                (describe-packages projects)
                                (describe-namespaces projects sources)))]
    (swap! cache select-keys @touched)
    result))

(defn poll! []
  (->> (store/resources-from :files)
       (filter #(= :file (:resource/kind %)))
       (map #(get-in % [:attrs :file/path]))
       describe
       (store/reconcile! :deps)))
