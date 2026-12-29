(ns akashi.main.ignore
  "Asks git what it ignores, instead of interpreting .gitignore here: that way
  nested rules, global excludes and tracked files all behave as they do in git."
  (:require ["child_process" :as cp]
            ["path" :as path]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(def ^:private max-buffer (* 16 1024 1024))

(defn- args [dir more]
  (clj->js (into ["-c" "core.fsmonitor=false" "-C" dir] more)))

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
                          #js {:encoding "utf8" :maxBuffer max-buffer :timeout 10000
                               :stdio #js ["ignore" "pipe" "ignore"]})
         nul-lines
         (into #{} (map #(path/resolve dir %))))
    (catch :default _ #{})))

(defn- check-in [repo paths]
  (js/Promise.
   (fn [resolve _]
     ;; exits with 1 when nothing matches; any failure means nothing gets hidden
     (let [child (cp/execFile "git" (args repo ["check-ignore" "-z" "--stdin"])
                              #js {:maxBuffer max-buffer :timeout 10000}
                              (fn [_ stdout _] (resolve (nul-lines (str stdout)))))]
       (.on (.-stdin child) "error" (fn [_]))
       (.end (.-stdin child) (str/join "\u0000" paths))))))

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
