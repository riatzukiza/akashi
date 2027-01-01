(ns akashi.git-test
  "What is checked out in a clone, and how far behind that is, with a real git."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(defn- tmp [] (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))))
(defn- rm [d] (store/close!) (fs/rmSync d #js {:recursive true :force true}))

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
      (.finally (fn [] (store/open! (path/join root "empty")) (rm root) (done)))))

(defn- asked-for "Which command of git this is." [args] (nth (drop-while #(not= "-C" %) args) 2))

(deftest the-head-of-git-status
  (is (= {:head "topic" :sha "abc" :upstream "origin/topic" :ahead 2 :behind 13 :changes []}
         (git/parse-status (str/join "\u0000" ["# branch.oid abc" "# branch.head topic" "# branch.upstream origin/topic" "# branch.ab +2 -13" ""]))))
  (is (= {:head "main" :changes []} (git/parse-status "# branch.oid (initial)\u0000# branch.head main\u0000")) "no commit yet"))

(deftest what-is-checked-out
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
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
      (store/open! (path/join root "journal"))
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
          _    (store/open! (path/join root "journal"))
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
          _    (store/open! (path/join root "journal"))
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
          _    (store/open! (path/join root "journal"))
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

(deftest a-commit-kept-short-is-told-in-full
  (let [parse    @#'git/parse-commit
        describe @#'git/describe-commit
        record   (fn [parents subject names]
                   (str (str/join "\u0000" ["abcdef0123" parents "Zoë" "1700000000" subject]) "\u001f"
                        (when (seq names) (str "\u0000\n" (str/join "\u0000" names) "\u0000"))))
        told     (fn [& args] (describe (parse "/r" (apply record args))))
        changed  (fn [c] (set (keep (fn [[rel to]] (when (= "changed" rel) to)) (:edges c))))]
    (let [c (told "p1 p2" "Añadir 日本語 🎉" ["a b.txt" "dir/ünï\nline.txt"])]
      (is (= "commit:/r#abcdef0123" (:resource/id c)))
      (is (= "abcdef0 Añadir 日本語 🎉" (:resource/label c)))
      (is (= {:git/repo "/r" :git/sha "abcdef0123" :git/subject "Añadir 日本語 🎉" :git/author "Zoë"
              :git/committed 1700000000000 :git/files-changed 2} (:attrs c)))
      (is (= #{"file:/r/a b.txt" "file:/r/dir/ünï\nline.txt"} (changed c)))
      (is (= #{["child of" "commit:/r#p1"] ["child of" "commit:/r#p2"]} (set (filter #(= "child of" (first %)) (:edges c))))))
    (let [c (told "" "" [])]
      (is (= #{} (:edges c)) "the first one, that changed nothing")
      (is (= ["" 0] (map (:attrs c) [:git/subject :git/files-changed]))))
    (let [c (told "p" "Large" (map #(str "f" %) (range 1000)))]
      (is (= 1000 (get-in c [:attrs :git/files-changed])))
      (is (= 200 (count (changed c))) "not all are linked"))))

(deftest git-is-asked-again-only-when-something-changed
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          [from one] (source! root)
          dir  (clone! root from "clone")
          exec util/exec asked (atom [])]
      (git! dir "checkout" "-q" "--detach" one)
      (-> (git/scan dir)
          (.then (fn [found]
                   (set! util/exec (fn ([program args] (exec program args))
                                     ([program args options] (swap! asked conj (asked-for args)) (exec program args options))))
                   (.then (git/scan dir) #(is (= (set found) (set %)) "the same, or it would be recorded again"))))
          (.then #(is (= ["config" "for-each-ref" "status"] (sort @asked))))
          (.finally #(set! util/exec exec))
          (finish root done)))))

(deftest one-failing-question-leaves-the-rest
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          [from _ _ three] (source! root)
          dir  (clone! root from "clone")
          exec util/exec error js/console.error]
      (git! dir "checkout" "-q" "--detach" three)
      (commit! dir "Loose")
      (set! js/console.error (fn []))
      (set! util/exec (fn ([program args] (exec program args))
                        ([program args options]
                         (if (or (= "ls-tree" (asked-for args)) (some #{"--not" "--count"} args))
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
          _    (store/open! (path/join root "journal"))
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
          _    (store/open! (path/join root "journal"))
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

(defn- on-graph! [& dirs]
  (store/reconcile! :files (for [d dirs] (store/snapshot (str "file:" d) :directory "x" {:file/path d} []))))

(defn- steps
  "Does each, one after the other. They may return a promise."
  [& fs]
  (reduce (fn [p f] (.then p (fn [_] (f)))) (js/Promise.resolve) fs))

(defn- poll-and-check!
  "Polls, and then compares everything, which must not find anything that was missed."
  []
  (steps git/poll!
         #(let [before (count (store/events))]
            (reset! @#'git/recorded nil)
            (doseq [state [@#'git/looked @#'git/files-of @#'git/older @#'git/led-to]] (reset! state {}))
            (.then (git/poll!) (fn [] (is (= before (count (store/events))) "nothing was missed"))))))

(deftest commits-made-between-two-times
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          [dir & shas] (source! root)
          at   (js/parseInt (git! dir "log" "-1" "--format=%ct") 10)
          ids  (set (map #(git/commit-id dir %) shas))]
      (is (= [] (git/made-between dir 0 at)) "git wasn't asked about it yet")
      (store/reconcile! :files [(store/snapshot (str "file:" dir) :directory dir {:file/path dir} [])])
      (-> (git/poll!)
          (.then (fn []
                   (is (= ids (set (git/made-between dir (- at 60) at))))
                   (is (= [] (git/made-between dir (inc at) (+ at 60))))
                   (is (= [] (git/made-between dir 0 (- at 60))))))
          (finish root done)))))

(deftest only-what-changed-is-recorded
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          [from] (source! root)
          dir  (clone! root from "clone")
          here (fn [kind] (set (keep #(when (= dir (get-in % [:attrs :git/repo])) (:resource/label %)) (store/resources-from :git [kind]))))
          file (str "file:" (path/join dir "a/b.txt"))]
      (on-graph! root from dir)
      (store/emit! :you [[:workspace/root-added {:path root}]])
      (-> (steps
           poll-and-check!
           #(is (= #{"main"} (here :branch)))
           (fn [] (git! dir "checkout" "-q" "-b" "topic") (commit! dir "Mine"))
           git/poll!
           #(do (is (= #{"main" "topic"} (here :branch)))
                (is (= 4 (count (here :commit)))))
           poll-and-check!
           (fn [] (git! dir "checkout" "-q" "main") (git! dir "branch" "-D" "topic"))
           git/poll!
           #(do (is (= #{"main"} (here :branch)) "what is gone is removed")
                (is (= 3 (count (here :commit))) "with its commits"))
           poll-and-check!
           (fn []
             (fs/mkdirSync (path/join dir "a"))
             (fs/writeFileSync (path/join dir "a/b.txt") "x")
             (git! dir "add" "-A") (commit! dir "With a file"))
           git/poll!
           #(is (= :git (store/source-of file)) "nobody else has it")
           #(store/update! :files [(store/snapshot file :file "b.txt" {:file/path (subs file 5) :file/size 1} [])] [])
           git/poll! git/poll!
           #(is (= :files (store/source-of file)) "and then it is left to who knows more")
           #(store/update! :files [] [file])
           git/poll!
           #(is (= :git (store/source-of file)) "until that one doesn't")
           (fn [] (git! dir "reset" "-q" "--hard" "HEAD~1"))
           git/poll!
           #(is (nil? (store/source-of file)))
           poll-and-check!
           #(on-graph! root from)
           git/poll!
           #(do (is (= #{} (here :repo) (here :branch) (here :commit)) "no longer on the graph")
                (is (= #{"One" "Two" "Three"} (subjects (store/resources-from :git)))))
           poll-and-check!)
          (finish root done)))))

(deftest one-where-nothing-happens-is-left-alone
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          [from] (source! root)
          exec util/exec now js/Date.now later (atom 0) asked (atom 0)
          pass (fn [ms] (swap! later + ms))
          asks (fn [n why] (fn [] (reset! asked 0) (.then (git/poll!) #(is (= n (pos? @asked)) why))))]
      (on-graph! from)
      (set! js/Date.now #(+ (.call now js/Date) @later))
      (set! util/exec (fn ([program args] (exec program args))
                        ([program args options] (swap! asked inc) (exec program args options))))
      (-> (steps
           (asks true "the first time")
           (asks true "for a while it is asked about each time")
           #(pass 130000)
           (asks true "as that was long ago")
           (asks false "nothing happened")
           #(pass 10000)
           (asks false "still")
           (fn [] (commit! from "Four"))
           (asks true "git wrote something")
           #(is (contains? (subjects (store/resources-from :git)) "Four"))
           #(pass 130000)
           (asks true "") (asks false "")
           #(swap! @#'files/touched conj (path/join from "some/where/new.txt"))
           (asks true "a file in it changed")
           #(pass 130000)
           (asks true "") (asks false "")
           #(store/reconcile! :github [(store/snapshot "pr:x#1" :pull-request "x" {} [["ends at" (str "commit:" from "#0000000000000000000000000000000000000001")]])])
           (asks true "something leads to a commit of it")
           #(pass 130000)
           (asks true "") (asks false "")
           (fn [] (fs/writeFileSync (path/join from "unseen.txt") "x") (pass 60000))
           (asks true "now and then in any case")
           #(is (= 1 (get-in (store/resource (str "repo:" from)) [:attrs :git/changes]))))
          (.finally (fn [] (set! util/exec exec) (set! js/Date.now now)))
          (finish root done)))))

(deftest what-stays-broken-is-said-once
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          [from _ _ three] (source! root)
          head (path/join from ".git" "HEAD")
          error js/console.error said (atom [])
          known #(subjects (store/resources-from :git))]
      (on-graph! from)
      (-> (steps
           git/poll!
           (fn []
             (set! js/console.error (fn [& xs] (swap! said conj xs)))
             (fs/writeFileSync head "nonsense"))
           git/poll! git/poll! git/poll!
           #(do (is (= 1 (count @said)))
                (is (= #{"One" "Two" "Three"} (known)) "what was known stays"))
           ;; also when nothing was seen of it since the start
           #(do (reset! @#'git/looked {}) (git/poll!))
           #(do (is (= 1 (count @said))) (is (= #{"One" "Two" "Three"} (known))))
           (fn [] (fs/writeFileSync head "ref: refs/heads/main\n"))
           poll-and-check!
           #(is (= (str "commit:" from "#" three) (first (links "has checked out" (store/resource (str "repo:" from)))))))
          (.finally (fn [] (set! js/console.error error)))
          (finish root done)))))

(deftest the-watcher-tells-where-something-changed
  (async done
    (let [root (tmp)
          _    (store/open! (path/join root "journal"))
          dir  (path/join root "watched")
          file (path/join dir "a.txt")
          wait (fn wait [n ok?] (if (or (zero? n) (ok?)) (js/Promise.resolve (ok?)) (.then (js/Promise. #(js/setTimeout % 50)) #(wait (dec n) ok?))))
          ready (atom false)]
      (fs/mkdirSync dir)
      (fs/writeFileSync file "x")
      (store/emit! :you [[:workspace/root-added {:path dir}]])
      (files/sync-roots! (path/join root "private") #(reset! ready true))
      (-> (wait 100 #(and @ready (some? (store/source-of (str "file:" file)))))
          (.then (fn [_] (files/touched!) (fs/writeFileSync file "longer") (wait 100 #(contains? @@#'files/touched file))))
          (.then #(is (true? %)))
          (.then #(is (= #{dir} (@#'git/around [dir (str dir "-not")] (files/touched!)))))
          (.then #(is (= #{} (files/touched!)) "each is told once"))
          (.finally files/stop!)
          (finish root done)))))
