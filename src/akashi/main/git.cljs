(ns akashi.main.git
  "Repositories found inside the workspace."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.main.files :as files]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(def ^:private max-commits 30)
(def ^:private max-changes "Files linked to one repository or commit." 200)

(defn git
  "fsmonitor is a program named by repo config; reading status must not run it."
  [repo & args]
  (util/exec "git" (into ["-c" "core.fsmonitor=false" "--no-optional-locks" "-C" repo] args)
             {:timeout 60000}))

(defn- nul-split [s] (str/split s #"\u0000" -1))

(defn parse-status
  "git status --porcelain=v2 --branch -z"
  [text]
  (loop [[entry & more] (nul-split text)
         acc {:changes []}]
    (cond
      (nil? entry) acc
      (str/starts-with? entry "# branch.head ") (recur more (assoc acc :head (subs entry 14)))
      (str/starts-with? entry "1 ")
      (recur more (update acc :changes conj (str/join " " (drop 8 (str/split entry #" " -1)))))
      ;; renames carry the original path as an extra entry
      (str/starts-with? entry "2 ")
      (recur (rest more) (update acc :changes conj (str/join " " (drop 9 (str/split entry #" " -1)))))
      (str/starts-with? entry "u ")
      (recur more (update acc :conflicts (fnil conj [])
                          (str/join " " (drop 10 (str/split entry #" " -1)))))
      (str/starts-with? entry "? ")
      (recur more (update acc :changes conj (str/replace (subs entry 2) #"/$" "")))
      :else (recur more acc))))

(defn- repo-id [repo] (str "repo:" repo))
(defn- commit-id [repo sha] (str "commit:" repo "#" sha))

(defn- describe-branch [repo line]
  (let [[name sha head] (nul-split line)]
    (store/snapshot (str "branch:" repo "#" name) :branch name
                    {:git/repo repo :git/branch name :git/current? (= "*" head)}
                    [["branch of" (repo-id repo)]
                     ["points to" (commit-id repo sha)]])))

(defn- describe-commit [repo record]
  (let [[header names] (str/split record #"\u001f" 2)
        [sha parents author at subject] (nul-split header)
        ;; git puts an empty entry and a line break before the first name
        changed (remove str/blank? (nul-split (str/replace names #"^\u0000?\n" "")))]
    (store/snapshot (commit-id repo sha) :commit (str (subs sha 0 7) " " subject)
                    {:git/repo repo :git/sha sha :git/subject subject :git/author author
                     :git/committed (* 1000 (js/parseInt at 10))
                     :git/files-changed (count changed)}
                    (concat
                     (for [p (str/split parents #" ") :when (seq p)]
                       ["child of" (commit-id repo p)])
                     (for [p (take max-changes changed)]
                       ["changed" (files/file-id (path/join repo p))])))))

(defn- hosted-at
  "git remote -v: the GitHub repositories among the remotes."
  [text]
  (distinct (keep #(some-> (re-find #"\t(.+) \(fetch\)" %) second github/parse-remote)
                  (str/split-lines text))))

(defn scan
  "Snapshots for one repository, its branches and recent commits."
  [repo]
  (-> (js/Promise.all
       #js [(git repo "status" "--porcelain=v2" "--branch" "-z")
            (git repo "for-each-ref" "--format=%(refname:short)%00%(objectname)%00%(HEAD)"
                 "refs/heads")
            (git repo "remote" "-v")])
      (.then
       (fn [[status refs remotes]]
         (let [branches (remove str/blank? (str/split-lines refs))]
           (.then
            ;; with no branches yet there is no history to ask for
            (if (seq branches)
              (git repo "-c" "log.showRoot=true" "log" "--branches" "-n" (str max-commits)
                   ;; without rename detection both the old and the new name are listed
                   "--name-only" "--no-renames" "--no-relative" "-z"
                   "--format=%x1e%H%x00%P%x00%an%x00%ct%x00%s%x1f")
              (js/Promise.resolve ""))
            (fn [log]
              (let [{:keys [head changes conflicts]} (parse-status status)
                    edges (fn [rel paths]
                            (for [p (take max-changes paths)]
                              [rel (files/file-id (path/join repo p))]))]
                (concat
                 [(store/snapshot (repo-id repo) :repo (path/basename repo)
                                  {:git/repo repo :git/head head
                                   :git/changes (+ (count changes) (count conflicts))
                                   :git/conflicts (not-empty conflicts)}
                                  (concat [["located at" (files/file-id repo)]]
                                          (for [slug (hosted-at remotes)]
                                            ["hosted at" (github/repo-id slug)])
                                          (edges "has conflicts in" conflicts)
                                          (edges "has changes in" changes)))]
                 (map #(describe-branch repo %) branches)
                 (->> (str/split log #"\u001e")
                      (remove str/blank?)
                      (map #(describe-commit repo %))))))))))))

(defn- repos []
  (->> (store/resources-from :files)
       (filter #(= :directory (:resource/kind %)))
       (map #(get-in % [:attrs :file/path]))
       (filter #(fs/existsSync (path/join % ".git")))))

(defn- last-known [repo]
  (->> (store/resources-from :git)
       (filter #(= repo (get-in % [:attrs :git/repo])))
       (map #(dissoc % :source))))

(defn poll! []
  (-> (js/Promise.all
       (into-array (for [repo (repos)]
                     ;; one unreadable repo must not look like a deleted one
                     (.catch (scan repo)
                             (fn [e]
                               (js/console.error "git:" repo (.-message e))
                               (last-known repo))))))
      (.then #(store/reconcile! :git (mapcat identity %)))))

(defn inspect [{:keys [attrs] :resource/keys [kind]}]
  (let [{:git/keys [repo sha branch]} attrs]
    (case kind
      :repo   (git repo "status" "--short" "--branch")
      :branch (git repo "log" "-n" "20" "--oneline" "--decorate" (str "refs/heads/" branch))
      :commit (git repo "show" "--stat" "--no-ext-diff" "--format=%H%n%an, %ad%n%n%B" sha))))
