(ns akashi.main.origins
  "Which repository on GitHub a session worked in, also when the folder is gone and there is no clone.
  OpenCode gives each project an id: a sum of the address of its remote, or else its first commit. Both
  can be checked, so nothing goes by a name alone. Asks GitHub only while there is a project it can't tell."
  (:require ["crypto" :as crypto]
            ["fs" :as fs]
            ["path" :as path]
            [akashi.main.github :as github]
            [clojure.string :as str]))

(def ^:private day (* 24 60 60 1000))
(def ^:private retry "After an error, and when there is a new project, in ms." (* 10 60 1000))

;; {:file, :listed {slug repository}, :found {project slug}, :tried #{project}, :at when GitHub was last asked,
;;  :by-folder {folder slug}}
(defonce ^:private state (atom {}))

(defn- slug-of [{:keys [nameWithOwner]}] (str/lower-case nameWithOwner))

(defn sum "The id of a project with this remote." [full-name]
  (-> (crypto/createHash "sha1") (.update (str "git-remote:github.com/" full-name)) (.digest "hex")))

(defn by-sum "{id slug} of repositories, by how GitHub writes them and in lower case." [listed]
  (into {} (for [[slug {:keys [nameWithOwner]}] listed, written [nameWithOwner slug]] [(sum written) slug])))

(defn candidates
  "Those of the repositories that are called like a part of one of the folders, the likeliest first: of the
  owner that a folder names, and no fork."
  [listed folders]
  (let [parts (into #{} (mapcat #(str/split (str/lower-case %) #"/")) folders)]
    (->> (keys listed)
         (filter #(parts (second (str/split % #"/"))))
         (sort-by (fn [slug] [(if (parts (first (str/split slug #"/"))) 0 1) (if (:isFork (listed slug)) 1 0) slug])))))

(defn by-folder
  "{folder slug}, from {project folders}, of folders that all projects known to be there agree on."
  [projects found]
  (into {} (keep (fn [[folder slugs]] (when (= 1 (count slugs)) [folder (first slugs)])))
        (reduce (fn [m [folder slug]] (update m folder (fnil conj #{}) slug)) {}
                (for [[id folders] projects :let [slug (found id)] :when slug, folder folders] [folder slug]))))

(defn of
  "The \"owner/name\" that a session worked in, or nil. One whose program names no project goes by its folder."
  [project folder]
  (if project (get-in @state [:found project]) (get-in @state [:by-folder folder])))

(defn used "{slug repository} of those that sessions worked in." []
  (let [{:keys [found listed]} @state] (select-keys listed (vals found))))

;; --- asking ------------------------------------------------------------------------------

(def ^:private list-query
  "query{viewer{repositories(first:100%s,affiliations:[OWNER,COLLABORATOR,ORGANIZATION_MEMBER],ownerAffiliations:[OWNER,COLLABORATOR,ORGANIZATION_MEMBER]){
     pageInfo{hasNextPage endCursor}
     nodes{nameWithOwner url isPrivate isArchived isFork parent{nameWithOwner url isPrivate isArchived isFork}}}}}")

(defn- list!
  "Resolves to {slug repository} of all you have a part in, which are :mine?, and what those were forked from."
  ([] (list! nil {}))
  ([after found]
   (.then (github/graphql (str/replace list-query "%s" (if after (str ",after:" (js/JSON.stringify after)) "")) {})
          (fn [{{{:keys [nodes pageInfo]} :repositories} :viewer}]
            (let [yours (into {} (for [repo nodes :when repo] [(slug-of repo) (assoc (dissoc repo :parent) :mine? true)]))
                  found (merge (into {} (for [{r :parent} nodes :when r] [(slug-of r) r])) found)
                  found (merge found yours)]
              (if (:hasNextPage pageInfo) (list! (:endCursor pageInfo) found) found))))))

(defn- has-first?
  "Whether this is the first commit of a repository. Rejects if GitHub can't say now."
  [slug sha]
  (-> (github/gh "api" (str "repos/" slug "/commits/" sha) "--jq" ".parents|length")
      (.then #(= "0" (str/trim %)))
      (.catch (fn [e] (if (or (re-find #"HTTP 422" (ex-message e)) (github/refusal (ex-message e))) false (throw e))))))

(defn- first-that [f [x & more :as xs]]
  (if (empty? xs) (js/Promise.resolve nil) (.then (f x) #(if % x (first-that f more)))))

(defn- save! []
  (let [{:keys [file] :as s} @state]
    (when file
      (fs/writeFileSync (str file ".next") (js/JSON.stringify (clj->js {:at (:at s) :found (vec (:found s)) :tried (vec (:tried s)) :listed (vec (:listed s))}))
                        #js {:mode 0600})
      (fs/renameSync (str file ".next") file))))

(defn- learn! [projects found]
  (swap! state (fn [s] (let [found (merge (:found s) found)] (assoc s :found found :by-folder (by-folder projects found))))))

(defn open! "`dir` is where to keep what GitHub said." [dir]
  (let [file (path/join dir "origins.json")
        kept (try (js->clj (js/JSON.parse (fs/readFileSync file "utf8")) :keywordize-keys true) (catch :default _ nil))]
    ;; an earlier version didn't keep which are yours
    (reset! state {:file file :at (if (some (comp :mine? second) (:listed kept)) (:at kept) 0) :found (into {} (map vec) (:found kept)) :tried (set (:tried kept)) :listed (into {} (map vec) (:listed kept))})))

(defn poll!
  "`projects` is {id folders}. Cheap to call often."
  [projects]
  (learn! projects nil)
  (let [{:keys [at tried found]} @state
        unknown (remove (comp found key) projects)
        now     (js/Date.now)]
    (when (and (or (seq unknown) (and (zero? at) (seq projects))) (> (- now at) (if (every? (comp tried key) unknown) day retry)))
      (swap! state assoc :at now)
      (-> (list!)
          (.then (fn [listed]
                   (let [known (by-sum listed)]
                     (swap! state assoc :listed listed)
                     (learn! projects (into {} (keep (fn [[id]] (when-let [slug (known id)] [id slug]))) unknown))
                     ;; one at a time, which is what GitHub asks of its clients
                     (reduce (fn [waiting [id folders]]
                               (.then waiting
                                      (fn []
                                        (.then (first-that #(has-first? % id) (when (re-matches #"[0-9a-f]{40}" id) (candidates listed folders)))
                                               (fn [slug]
                                                 (when slug (learn! projects {id slug}))
                                                 (swap! state update :tried conj id))))))
                             (js/Promise.resolve nil)
                             (remove (comp known key) unknown)))))
          (.finally save!)))))
