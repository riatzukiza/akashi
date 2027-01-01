(ns akashi.main.guard
  "How git is run to read a repository. Its settings can name programs for git to run, and looking at a
  folder must not run what somebody put in it. Cloning doesn't bring such settings, but unpacking an
  archive can. What you tell Akashi to do, like a commit, is done as git does it in a terminal."
  (:require [akashi.main.util :as util]
            [clojure.string :as str]))

(def flags
  "For every command. fsmonitor is a program itself, and signatures are checked by one."
  ["-c" "core.fsmonitor=false" "-c" "log.showSignature=false"])

(defn- environment
  "Ours, with these settings on top of those of the repository. Through the environment, as -c takes what is
  after the first = for the value, also when that is part of a name.
  No protocol may be used: git fetches objects that are missing, by way of programs that settings name."
  [settings]
  (let [env  (js/Object.assign #js {} js/process.env #js {"GIT_ALLOW_PROTOCOL" ""})
        from (let [n (js/parseInt (or (.. js/process -env -GIT_CONFIG_COUNT) "0"))] (if (pos? n) n 0))]
    (doseq [[i [k v]] (map-indexed vector settings)]
      (unchecked-set env (str "GIT_CONFIG_KEY_" (+ from i)) k)
      (unchecked-set env (str "GIT_CONFIG_VALUE_" (+ from i)) v))
    (when (seq settings) (unchecked-set env "GIT_CONFIG_COUNT" (str (+ from (count settings)))))
    env))

(defn env "For commands that don't look into files." [] (environment nil))

(defn- entries
  "[scope key value] of `git config --list --show-scope -z`."
  [text]
  (for [[scope entry] (partition 2 (str/split text #"\u0000" -1))
        :let [end (str/index-of entry "\n")]]
    [scope (if end (subs entry 0 end) entry) (if end (subs entry (inc end)) "true")]))

(defn filters-off
  "The [name value] of settings that leave only the filters you set up yourself, for all repositories. To see
  whether a file changed git runs the filter for it. One that a repository names, or changes, is as you have
  it, or does nothing. That of LFS runs more programs if a repository says so, and then none is left."
  [text]
  (let [found  (entries text)
        its?   #{"local" "worktree"}
        driver #(second (re-matches #"filter\.([\s\S]*)\.[^.]*" %))
        yours  (into {} (for [[scope k v] found :when (and (driver k) (not (its? scope)))] [k v]))
        more?  (some (fn [[scope k]] (and (its? scope) (str/starts-with? k "lfs.extension."))) found)
        names  (into (sorted-set) (comp (filter (fn [[scope]] (or more? (its? scope)))) (keep (comp driver second))) found)]
    (for [n names, [part nothing] [["clean" ""] ["smudge" ""] ["process" ""] ["required" "false"]]
          :let [k (str "filter." n "." part)]]
      [k (if more? nothing (get yours k nothing))])))

(defn looking
  "Resolves to the environment for a command that looks into files, such as `git status`. Rejects when the
  settings can't be read, as nothing is known of them then. Submodules have settings of their own, so such a
  command also needs --ignore-submodules=dirty."
  [repo]
  (.then (util/exec "git" (into flags ["-C" repo "config" "--list" "--show-scope" "-z"]) {:timeout 10000 :env (env)})
         #(environment (filters-off %))))
