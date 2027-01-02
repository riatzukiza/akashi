(ns akashi.main.ignore
  "Asks git what it ignores, instead of interpreting .gitignore here: that way
  nested rules, global excludes and tracked files all behave as they do in git."
  (:require ["child_process" :as cp]
            ["path" :as path]
            [akashi.main.guard :as guard]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(def ^:private max-buffer (* 16 1024 1024))

(defn- args [dir more]
  (clj->js (into guard/flags (into ["-C" dir] more))))

(defn- nul-lines [s] (remove str/blank? (str/split s #"\u0000")))

(defn existing
  "Absolute paths below `dir` that git ignores right now, as a set. A fully ignored
  directory is listed once, without its contents. Empty when `dir` is not in a repo.
  Synchronous, because the watcher decides synchronously whether to descend."
  [dir]
  (try
    (->> (cp/execFileSync "git"
                          (args dir ["ls-files" "--others" "--ignored" "--exclude-standard"
                                     "--directory" "-z"])
                          #js {:encoding "utf8" :env (guard/env) :maxBuffer max-buffer :timeout 10000
                               :stdio #js ["ignore" "pipe" "ignore"]})
         nul-lines
         (into #{} (map #(path/resolve dir %))))
    (catch :default _ #{})))

(defn look-up
  "The same, but resolves to them, so that nothing waits for git meanwhile."
  [dir]
  (-> (util/exec "git" (args dir ["ls-files" "--others" "--ignored" "--exclude-standard" "--directory" "-z"]) {:env (guard/env)})
      (.then (fn [out] (into #{} (map #(path/resolve dir %)) (nul-lines out))))
      (.catch (constantly #{}))))

(defn ignored?
  "Whether git ignores the whole of `dir`, as a repository around it may. One that is a
  repository itself isn't: there its own rules count. By the rules alone, as a single
  tracked file in it would otherwise make it look wanted."
  [dir]
  (try
    (cp/execFileSync "git" (args dir ["check-ignore" "--no-index" "-q" dir]) #js {:timeout 10000 :stdio "ignore" :env (guard/env)})
    true
    (catch :default _ false)))

(defn- check-in [repo paths]
  ;; exits with 1 when nothing matches; any failure means nothing gets hidden
  (.then (util/exec "git" (args repo ["check-ignore" "-z" "--stdin"]) {:timeout 10000 :env (guard/env) :input (str/join "\u0000" paths)})
         nul-lines
         (constantly nil)))

(defn check
  "Resolves to the set of `paths` that are ignored, each judged by the innermost of
  `repos` containing it."
  [repos paths]
  (let [innermost (fn [p] (->> repos
                               (filter #(and (not= % p) (util/inside? % p)))
                               (sort-by count)
                               last))]
    (-> (js/Promise.all
         (into-array (for [[repo ps] (group-by innermost paths) :when repo]
                       (check-in repo ps))))
        (.then #(into #{} cat %)))))
