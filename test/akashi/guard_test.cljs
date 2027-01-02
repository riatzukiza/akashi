(ns akashi.guard-test
  "That looking at a repository runs nothing that it names, with a real git."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.git :as git]
            [akashi.main.guard :as guard]
            [akashi.main.ignore :as ignore]
            [akashi.main.store :as store]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(defn- git! [dir & args]
  (str/trim (str (cp/execFileSync "git" (clj->js (into ["-C" dir "-c" "user.name=T" "-c" "user.email=t@example.com"
                                                        "-c" "commit.gpgsign=false" "-c" "protocol.file.allow=always"] args))
                                  #js {:stdio #js ["ignore" "pipe" "ignore"]}))))

(defn- repo! [dir]
  (fs/mkdirSync dir)
  (git! dir "init" "-q" "-b" "main")
  (fs/writeFileSync (path/join dir "a.txt") "one")
  (fs/writeFileSync (path/join dir ".gitattributes") "*.txt filter=x=y diff=d\n")
  (git! dir "add" ".")
  (git! dir "commit" "-q" "-m" "One")
  dir)

(defn- program!
  "One that leaves a file called `n` when it runs. It reads nothing, as git may be waiting for it meanwhile."
  [marks n]
  (let [file (path/join marks (str n ".sh"))]
    (fs/writeFileSync file (str "#!/bin/sh\ntouch '" (path/join marks n) "'\n") #js {:mode 0755})
    file))

(defn- name-programs!
  "Wherever settings of a repository can name one."
  [dir marks who]
  (doseq [[k n] [["filter.x=y.clean" "clean"] ["filter.x=y.smudge" "smudge"] ["core.fsmonitor" "fsmonitor"]
                 ["diff.external" "external"] ["diff.d.textconv" "textconv"] ["diff.d.command" "diff"]
                 ["gpg.program" "gpg"] ["core.sshCommand" "ssh"] ["core.pager" "pager"]
                 ["remote.origin.uploadpack" "uploadpack"]]]
    (git! dir "config" k (program! marks (str who "-" n))))
  (git! dir "config" "log.showSignature" "true")
  (git! dir "config" "filter.x=y.required" "true"))

(defn- signed!
  "A commit with what looks like a signature, checked out."
  [dir]
  (let [text (str/replace (str (git! dir "cat-file" "commit" "HEAD") "\n") #"(committer .*\n)"
                          "$1gpgsig -----BEGIN PGP SIGNATURE-----\n \n abc\n -----END PGP SIGNATURE-----\n")
        sha  (str/trim (str (cp/execFileSync "git" #js ["-C" dir "hash-object" "-t" "commit" "-w" "--stdin"] #js {:input text})))]
    (git! dir "update-ref" "refs/heads/main" sha)
    sha))

(defn- older! "As if it was changed long after git looked." [file]
  (fs/utimesSync file 1000000000 1000000000))

(defn- ran [marks] (into (sorted-set) (remove #(str/ends-with? % ".sh")) (fs/readdirSync marks)))

(deftest looking-runs-nothing
  (async done
    (let [root  (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-")))
          marks (path/join root "marks")
          _     (fs/mkdirSync marks)
          inner (repo! (path/join root "inner"))
          dir   (repo! (path/join root "outer"))
          _     (git! dir "submodule" "--quiet" "add" (str "file://" inner) "sub")
          _     (git! dir "commit" "-q" "-m" "Two")
          sha   (signed! dir)
          sub   (path/join dir "sub")]
      (store/open! (path/join root "journal"))
      (name-programs! dir marks "outer")
      (name-programs! sub marks "sub")
      (doseq [d [dir sub]]
        (fs/writeFileSync (path/join d "a.txt") "two")
        (older! (path/join d "a.txt")))
      (-> (git/scan dir)
          (.then (fn [[repo]]
                   (is (= 1 (get-in repo [:attrs :git/changes])) "and still sees what changed")
                   (js/Promise.all
                    (into-array (for [r [{:resource/kind :repo :attrs {:git/repo dir}}
                                         {:resource/kind :branch :attrs {:git/repo dir :git/branch "main"}}
                                         {:resource/kind :commit :attrs {:git/repo dir :git/sha sha}}]]
                                  (git/inspect r))))))
          (.then (fn [texts]
                   (is (every? seq texts))
                   (ignore/existing dir)
                   (ignore/ignored? sub)
                   (js/Promise.all #js [(ignore/look-up dir) (ignore/check [dir] [(path/join dir "a.txt")])])))
          (.then (fn []
                   (is (= #{} (ran marks)))
                   (testing "the programs work, or this would say nothing"
                     (cp/spawnSync "git" #js ["-C" dir "status"])
                     (cp/spawnSync "git" #js ["-C" dir "show" "--ext-diff" sha])
                     (is (every? (ran marks) ["outer-clean" "sub-clean" "outer-fsmonitor" "outer-gpg"])))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (store/close!) (fs/rmSync root #js {:recursive true :force true}) (done)))))))

(deftest what-is-missing-is-not-fetched
  (async done
    (let [root  (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-")))
          marks (path/join root "marks")
          _     (fs/mkdirSync marks)
          dir   (repo! (path/join root "partial"))
          blob  (git! dir "rev-parse" "HEAD:a.txt")]
      (doseq [[k v] {"core.repositoryformatversion" "1" "extensions.partialClone" "origin" "remote.origin.promisor" "true"
                     "remote.origin.url" "ssh://nowhere.invalid/x" "core.sshCommand" (program! marks "ssh")}]
        (git! dir "config" k v))
      (fs/rmSync (path/join dir ".git/objects" (subs blob 0 2) (subs blob 2)))
      (-> (git/git dir "show" "HEAD:a.txt")
          (.then #(is false "it can't be there") (fn [_] (is (= #{} (ran marks)))))
          (.then (fn []
                   (cp/spawnSync "git" #js ["-C" dir "show" "HEAD:a.txt"])
                   (is (= #{"ssh"} (ran marks)) "the program works")))
          (.finally (fn [] (fs/rmSync root #js {:recursive true :force true}) (done)))))))

(defn- listed [& entries] (str (str/join "\u0000" (mapcat (fn [[scope k v]] [scope (if v (str k "\n" v) k)]) entries)) "\u0000"))

(deftest which-filters-are-left
  (let [lfs ["system" "filter.lfs.process" "git-lfs filter-process"]]
    (is (= [] (guard/filters-off (listed lfs ["local" "core.bare" "false"]))) "yours, as they are")
    (testing "one that a repository changes is as you have it"
      (is (= {"filter.lfs.clean" "" "filter.lfs.smudge" "" "filter.lfs.process" "git-lfs filter-process" "filter.lfs.required" "false"}
             (into {} (guard/filters-off (listed lfs ["local" "filter.lfs.clean" "evil"]))))))
    (testing "a setting without a value, names with dots, and those of a worktree"
      (is (= ["filter.a.b.clean" "filter.c.clean"]
             (filter #(str/ends-with? % ".clean")
                     (map first (guard/filters-off (listed ["worktree" "filter.a.b.required"] ["local" "filter.c.smudge" "x\ny"])))))))
    (testing "LFS would run what these name"
      (is (= "" (get (into {} (guard/filters-off (listed lfs ["local" "lfs.extension.foo.clean" "evil"]))) "filter.lfs.process"))))))
