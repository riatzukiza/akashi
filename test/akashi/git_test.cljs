(ns akashi.git-test
  "What is checked out in a clone, and how far behind that is, with a real git."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(defn- tmp [] (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))))
(defn- rm [d] (fs/rmSync d #js {:recursive true :force true}))

(defn- git! [dir & args]
  (str/trim (str (cp/execFileSync "git" (clj->js (into ["-C" dir "-c" "user.name=T" "-c" "user.email=t@example.com" "-c" "commit.gpgsign=false"
                                                        "-c" "protocol.file.allow=always"]
                                                       args))
                                  #js {:stdio #js ["ignore" "pipe" "ignore"]}))))

(defn- commit! [dir subject] (git! dir "commit" "-q" "--allow-empty" "-m" subject) (git! dir "rev-parse" "HEAD"))

(defn- source!
  "A repository with three commits. Returns where it is, and their shas."
  [root]
  (let [dir (path/join root "source")]
    (fs/mkdirSync dir)
    (git! dir "init" "-q" "-b" "main")
    (into [dir] (map #(commit! dir %)) ["One" "Two" "Three"])))

(defn- clone! [root from to & args]
  (apply git! root "clone" "-q" (concat args [(str "file://" from) to]))
  (path/join root to))

(defn- links [rel {:keys [edges]}] (set (keep (fn [[r to]] (when (= r rel) to)) edges)))
(defn- subjects [snapshots] (set (keep #(get-in % [:attrs :git/subject]) snapshots)))
(defn- distance [{:keys [attrs]}] (select-keys attrs [:git/ahead :git/behind :git/behind-default :git/shallow?]))

(defn- finish [promise root done]
  (-> promise
      (.catch #(is (nil? %)))
      (.finally (fn [] (store/open! (path/join root "empty.edn")) (rm root) (done)))))

(deftest the-head-of-git-status
  (is (= {:head "topic" :sha "abc" :upstream "origin/topic" :ahead 2 :behind 13 :changes []}
         (git/parse-status (str/join "\u0000" ["# branch.oid abc" "# branch.head topic" "# branch.upstream origin/topic" "# branch.ab +2 -13" ""]))))
  (is (= {:head "main" :changes []} (git/parse-status "# branch.oid (initial)\u0000# branch.head main\u0000")) "no commit yet"))

(deftest what-is-checked-out
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from one two three] (source! root)
          dir  (clone! root from "clone")]
      (-> (git/scan dir)
          (.then (fn [[repo]]
                   (is (= #{(str "commit:" dir "#" three)} (links "has checked out" repo)))
                   (is (= ["main" "origin/main" "origin/main" nil]
                          (map (:attrs repo) [:git/head :git/upstream :git/default-branch :git/detached?])))
                   (is (= {:git/ahead 0 :git/behind 0 :git/behind-default 0} (distance repo)))
                   (is (not (contains? (:attrs repo) :git/out-of-date?)) "nobody asked GitHub")
                   (git! dir "checkout" "-q" "--detach" one)
                   (git/scan dir)))
          (.then (fn [[repo]]
                   (is (= [(subs one 0 7) true] (map (:attrs repo) [:git/head :git/detached?])))
                   (is (= {:git/behind-default 2} (distance repo)) "it has no upstream")
                   (commit! dir "Loose") (commit! dir "Looser")
                   (git/scan dir)))
          (.then (fn [[repo :as all]]
                   (is (= #{"One" "Two" "Three" "Loose" "Looser"} (subjects all)) "also those on no branch")
                   (is (= {:git/behind-default 2} (distance repo)))
                   (testing "a branch that is on its own, with another upstream"
                     (git! dir "checkout" "-q" "-b" "topic" two)
                     (git! dir "push" "-q" "-u" "origin" "topic")
                     (commit! dir "Mine"))
                   (git/scan dir)))
          (.then (fn [[repo :as all]]
                   (is (= ["topic" "origin/topic"] (map (:attrs repo) [:git/head :git/upstream])))
                   (is (= {:git/ahead 1 :git/behind 0 :git/behind-default 1} (distance repo)))
                   (is (= #{"One" "Two" "Three" "Mine"} (subjects all)))
                   (testing "a clone that wasn't told what the default branch is"
                     (git! dir "remote" "set-head" "origin" "--delete"))
                   (git/scan dir)))
          (.then (fn [[repo]]
                   (is (= ["origin/main" 1] (map (:attrs repo) [:git/default-branch :git/behind-default])))))
          (finish root done)))))

(deftest nothing-to-compare-to
  (async done
    (let [root (tmp) dir (path/join root "own")]
      (store/open! (path/join root "events.edn"))
      (fs/mkdirSync dir)
      (git! dir "init" "-q" "-b" "main")
      (-> (git/scan dir)
          (.then (fn [[repo & others]]
                   (is (= {:git/repo dir :git/head "main" :git/changes 0} (:attrs repo)) "no commit yet")
                   (is (= #{} (links "has checked out" repo)))
                   (is (empty? others))
                   (commit! dir "First")
                   (git! dir "checkout" "-q" "--detach")
                   (git! dir "branch" "-D" "main")
                   (git/scan dir)))
          (.then (fn [[repo :as all]]
                   (is (= #{"First"} (subjects all)) "without any branch")
                   (is (= {} (distance repo)))))
          (finish root done)))))

(deftest a-shallow-clone-cannot-be-counted
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from _ _ three] (source! root)
          dir  (clone! root from "clone" "--depth" "1")]
      (commit! dir "Mine")
      (-> (git/scan dir)
          (.then (fn [[repo]]
                   (is (= {:git/shallow? true} (distance repo)))
                   (is (= ["origin/main" "origin/main"] (map (:attrs repo) [:git/upstream :git/default-branch])))
                   (git! dir "worktree" "add" "-q" "--detach" (path/join root "tree"))
                   (git/scan (path/join root "tree"))))
          (.then (fn [[repo]]
                   (is (= {:git/shallow? true} (distance repo)) "a worktree shares the history")
                   (git! dir "fetch" "-q" "--unshallow")
                   (git/scan dir)))
          (.then (fn [[repo]]
                   (is (= {:git/ahead 1 :git/behind 0 :git/behind-default 0} (distance repo)) "no branch moved, yet now it can")
                   (git! dir "checkout" "-q" "--detach" three)))
          (finish root done)))))

(deftest what-a-repository-pins
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from one _ three] (source! root)
          whole (path/join root "whole")
          part  (path/join whole "parts/a b")
          pin   (str "commit:" part "#" one)
          look  (fn [] (store/reconcile! :files (for [dir [whole part]] (store/snapshot (str "file:" dir) :directory "x" {:file/path dir} [])))
                  (git/poll!))]
      (fs/mkdirSync whole)
      (git! whole "init" "-q" "-b" "main")
      (git! whole "submodule" "add" "-q" (str "file://" from) "parts/a b")
      (git! part "checkout" "-q" "--detach" one)
      (git! whole "add" "-A")
      ;; one that isn't cloned leaves an empty folder
      (git! whole "update-index" "--add" "--cacheinfo" (str "160000," three ",absent"))
      (fs/mkdirSync (path/join whole "absent"))
      (commit! whole "Pin")
      (-> (git/scan whole)
          (.then (fn [[repo]]
                   (is (= #{pin (str "commit:" whole "/absent#" three)} (links "pins" repo)))
                   (is (= {"parts/a b" 2 "absent" nil} (get-in repo [:attrs :git/pins])))
                   (look)))
          (.then look)
          (.then (fn []
                   (is (= 2 (get-in (store/resource pin) [:attrs :git/behind-default])) "the commit itself says so too")
                   (is (nil? (get-in (store/resource (str "commit:" part "#" three)) [:attrs :git/behind-default])))
                   (let [before (count (store/events))]
                     (.then (look) #(is (= before (count (store/events))) "nothing changed")))))
          (.then (fn []
                   (git! part "checkout" "-q" "main")
                   (.then (look) look)))
          (.then (fn []
                   (is (= 2 (get-in (store/resource (str "repo:" whole)) [:attrs :git/pins "parts/a b"])) "what is pinned, not what is checked out")
                   (is (= 0 (get-in (store/resource (str "repo:" part)) [:attrs :git/behind-default])))
                   (git! whole "add" "-A") (commit! whole "Bump")
                   (.then (look) look)))
          (.then (fn []
                   (is (= 0 (get-in (store/resource (str "repo:" whole)) [:attrs :git/pins "parts/a b"])))
                   (is (nil? (get-in (store/resource pin) [:attrs :git/behind-default])) "no longer pinned")))
          (finish root done)))))

(deftest a-clone-that-github-is-ahead-of
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from _ _ three] (source! root)
          dir  (clone! root from "clone")
          says (fn [slug sha] (store/update! :github [(first (github/describe slug [dir] {:nameWithOwner slug :defaultBranchRef {:name "main" :target {:oid sha}}} {} {}))] []))
          old? (fn [[repo]] (get-in repo [:attrs :git/out-of-date?]))
          look (fn [] (.then (git/scan dir) (fn [found] (store/update! :git found []) (old? found))))]
      (git! dir "remote" "set-url" "origin" "git@github.com:Some/One.git")
      (git! dir "remote" "add" "fork" "git@github.com:me/one.git")
      (says "me/one" "0000000000000000000000000000000000000001")
      (-> (look)
          (.then (fn [old] (is (nil? old) "only origin counts, and of that nothing is known")
                   (says "some/one" three)
                   (look)))
          (.then (fn [old] (is (false? old))
                   (says "some/one" (commit! from "Four"))
                   (look)))
          (.then (fn [old] (is (true? old))
                   (is (= 0 (get-in (store/resource (str "repo:" dir)) [:attrs :git/behind-default])) "as last fetched")
                   (testing "each adapter says its own, so neither takes anything from the other"
                     (is (= [:git :github] (map (comp :source store/resource) [(str "repo:" dir) "github:some/one"]))))
                   (let [before (count (store/events))]
                     (.then (look) #(is (= before (count (store/events))))))))
          (.then (fn [] (git! dir "fetch" "-q" (str "file://" from) "main:refs/remotes/origin/main") (look)))
          (.then (fn [old] (is (false? old))
                   (is (= 1 (get-in (store/resource (str "repo:" dir)) [:attrs :git/behind-default])))))
          (finish root done)))))

(deftest git-is-asked-again-only-when-something-changed
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from one] (source! root)
          dir  (clone! root from "clone")
          exec util/exec asked (atom [])]
      (git! dir "checkout" "-q" "--detach" one)
      (-> (git/scan dir)
          (.then (fn [found]
                   (set! util/exec (fn ([program args] (exec program args))
                                     ([program args options] (swap! asked conj (nth args 5)) (exec program args options))))
                   (.then (git/scan dir) #(is (= (set found) (set %)) "the same, or it would be recorded again"))))
          (.then #(is (= ["for-each-ref" "status"] (sort @asked))))
          (.finally #(set! util/exec exec))
          (finish root done)))))

(deftest one-failing-question-leaves-the-rest
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from _ _ three] (source! root)
          dir  (clone! root from "clone")
          exec util/exec error js/console.error]
      (git! dir "checkout" "-q" "--detach" three)
      (commit! dir "Loose")
      (set! js/console.error (fn []))
      (set! util/exec (fn ([program args] (exec program args))
                        ([program args options]
                         (if (or (= "ls-tree" (nth args 5)) (some #{"--not" "--count"} args))
                           (js/Promise.reject (js/Error. "no"))
                           (exec program args options)))))
      (-> (git/scan dir)
          (.then (fn [[repo :as all]]
                   (is (= #{"One" "Two" "Three" "Loose"} (subjects all)))
                   (is (= {} (distance repo)) "unknown, and not 0")
                   (is (true? (get-in repo [:attrs :git/detached?])))))
          (.finally (fn [] (set! util/exec exec) (set! js/console.error error)))
          (finish root done)))))

(deftest what-is-fetched-without-a-branch
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from] (source! root)
          dir  (clone! root from "clone")
          _    (git! from "checkout" "-q" "-b" "theirs")
          sha  (commit! from "From a pull request")
          seen #(contains? (subjects %) "From a pull request")]
      (git! from "update-ref" "refs/pull/1/head" sha)
      (store/reconcile! :github [(store/snapshot "pr:x#1" :pull-request "x" {} [["ends at" (str "commit:" dir "#" sha)]])])
      (-> (git/scan dir)
          (.then #(is (not (seen %)) "not here yet"))
          (.then (fn [] (git! dir "fetch" "-q" "origin" "refs/pull/1/head") (git/scan dir)))
          (.then #(is (seen %) "though no branch changed"))
          (finish root done)))))

(deftest one-that-cannot-be-read-leaves-the-others
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "events.edn"))
          [from] (source! root)
          dir  (clone! root from "clone")
          lock (path/join dir ".git")
          error js/console.error]
      (store/reconcile! :files (for [d [dir from]] (store/snapshot (str "file:" d) :directory d {:file/path d} [])))
      (fs/chmodSync lock 0)
      (set! js/console.error (fn []))
      (-> (js/Promise.resolve)
          (.then git/poll!)
          (.then #(is (= #{"One" "Two" "Three"} (subjects (store/resources-from :git)))))
          (.finally (fn [] (set! js/console.error error) (fs/chmodSync lock 0700)))
          (finish root done)))))
