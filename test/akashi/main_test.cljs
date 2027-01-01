(ns akashi.main-test
  "Main-process code against real temporary directories and a real git."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.command :as command]
            [akashi.main.commands :as commands]
            [akashi.main.deps :as deps]
            [akashi.main.docker :as docker]
            [akashi.main.emacs :as emacs]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.log :as log]
            [akashi.main.markdown :as markdown]
            [akashi.main.mounts :as mounts]
            [akashi.main.processes :as processes]
            [akashi.main.store :as store]
            [akashi.markdown :as reading]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(defn- tmp [] (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))))
(defn- rm [d] (fs/rmSync d #js {:recursive true :force true}))

(defn- file-snapshot [p]
  (store/snapshot (files/file-id p) :file (path/basename p) {:file/path p} []))

(defn- with-store
  "Opens a fresh store with a workspace root; returns the root."
  [dir]
  (let [root (path/join dir "work")]
    (fs/mkdirSync root)
    (store/open! (path/join dir "events.edn"))
    (store/emit! :user [[:workspace/root-added {:path root}]])
    root))

(deftest log-survives-a-torn-write
  (let [dir (tmp) file (path/join dir "events.edn")]
    (store/open! file)
    (store/emit! :user [[:workspace/root-added {:path "/é"}] [:workspace/root-added {:path "/b"}]])
    (fs/appendFileSync file "{:event/seq 3, :event/a")
    (is (= [1 2] (map :event/seq (log/open! file))))
    (store/open! file)
    (store/emit! :user [[:workspace/root-removed {:path "/b"}]])
    (is (= [1 2 3] (map :event/seq (log/open! file))))
    (is (= #{"/é"} (store/roots)))
    (testing "damage in the middle is reported"
      (fs/writeFileSync file "{:broken\n{:event/seq 2}\n")
      (is (thrown-with-msg? js/Error #"line 1" (log/open! file))))
    (rm dir)))

(deftest a-few-at-a-time
  (async done
    (let [busy (atom 0) most (atom 0)
          slow (fn [n] (swap! most max (swap! busy inc))
                 (js/Promise. (fn [resolve] (js/setTimeout #(do (swap! busy dec) (resolve (* 10 n))) (- 12 n)))))]
      (-> (js/Promise.all #js [(util/in-turns 3 slow (range 8)) (util/in-turns 3 slow [])])
          (.then (fn [[found none]]
                   (is (= (map #(* 10 %) (range 8)) found))
                   (is (= [] none))
                   (is (= 3 @most))))
          (.then #(util/in-turns 2 (fn [_] (js/Promise.reject (js/Error. "no"))) [1 2 3]))
          (.then #(is false "a failure gets out") #(is (= "no" (.-message %))))
          (.finally done)))))

(deftest reconcile-records-only-changes
  (let [dir (tmp) root (with-store dir)
        a (file-snapshot (path/join root "a")) b (file-snapshot (path/join root "b"))]
    (store/reconcile! :files [a b])
    (is (nil? (store/reconcile! :files [a b])))
    (is (= [:resource/removed] (map :event/type (store/reconcile! :files [a]))))
    (is (= [(:resource/id a)] (map :resource/id (store/resources-from :files))) "gone from what this source has too")
    (store/update! :deps [a] [])
    (is (= [0 1] (map (comp count store/resources-from) [:files :deps])) "another source took it over")
    (rm dir)))

(deftest parsing
  (is (= {:pid 42 :name "a) (b" :state "S" :ppid 7 :start "999"}
         (processes/parse-stat
          (str "42 (a) (b) S 7 " (str/join " " (repeat 17 "0")) " 999 0 0\n"))))
  (let [[p] (processes/parse-ps "  1  0 Ss+ Mon Jan  5 10:00:00 2026 /x/My App\n")]
    (is (= {:pid 1 :ppid 0 :state "S" :start "Mon-Jan-5-10:00:00-2026" :name "My App" :exe "/x/My App"}
           (dissoc p :age)))
    (is (pos? (:age p))))
  (is (= {:head "main" :changes ["a b.txt" "new" "dir"]}
         (git/parse-status
          (str/join "\u0000" ["# branch.head main"
                              "1 .M N... 100644 100644 100644 aa bb a b.txt"
                              "2 R. N... 100644 100644 100644 aa bb R100 new" "old"
                              "? dir/" ""])))))

(deftest short-lived-processes-are-skipped
  (let [young {:pid 1 :start "s" :age 5} old {:pid 2 :start "s" :age 31}]
    (is (= [old] (processes/settled (constantly nil) [young old])))
    (is (= [young old] (processes/settled #{"process:1@s"} [young old])))))

(deftest process-age-is-real
  (async done
    ;; the test runner itself: older than nothing, younger than an hour
    (-> (processes/list-all)
        (.then (fn [ps]
                 (let [me (first (filter #(= js/process.pid (:pid %)) ps))]
                   (is (< (js/Math.abs (- (:age me) (.uptime js/process))) 2)))))
        (.catch #(is (nil? %)))
        (.finally done))))

(deftest old-history-is-trimmed-on-open
  (let [dir (tmp) file (path/join dir "events.edn")
        day (* 24 60 60 1000) now (js/Date.now)
        event (fn [n days-ago source type data]
                {:event/seq n :event/at (- now (* days-ago day)) :event/source source
                 :event/type type :event/data data})
        seen  (fn [n days-ago]
                (event n days-ago :files :resource/observed
                       (store/snapshot "file:/a" :file "a" {:file/size n} [])))
        old   (mapv #(seen % 40) (range 1 1200))
        note  (event 1200 35 :user :knowledge/note-added {:resource/id "note:1" :text "keep"})
        fresh [(seen 1201 2) (seen 1202 1)]]
    (log/open! file)
    (log/append! file (concat old [note] fresh))
    (store/open! file)
    (let [on-disk (log/open! file)]
      (is (= [0 1199 1200 1201 1202] (map :event/seq on-disk) (map :event/seq (store/events))))
      (is (= {:through 1200 :dropped 1198} (:event/data (first on-disk))))
      (is (= 0600 (bit-and 0777 (.-mode (fs/statSync file)))))
      (is (= ["events.edn"] (vec (fs/readdirSync dir)))))
    (store/emit! :user [[:knowledge/tagged {:resource/id "file:/a" :tag "t"}]])
    (is (= 1203 (:event/seq (peek (log/open! file)))) "numbering continues")
    (testing "too little to be worth a rewrite"
      (let [before (fs/readFileSync file "utf8")]
        (store/open! file)
        (is (= before (fs/readFileSync file "utf8")))))
    (rm dir)))

(deftest container-environment-is-not-recorded
  (let [s (docker/describe-container
           {:Id "abc" :Name "/web" :Image "sha256:1" :State {:Status "running"}
            :Config {:Image "web:1" :Env ["TOKEN=hunter2"]} :Mounts []}
           0 nil)]
    (is (= "web" (:resource/label s)))
    (is (not (str/includes? (pr-str s) "hunter2")))))

(deftest container-state-is-steady-and-current
  (let [now   1000000000
        attrs (fn [state restarts]
                (-> {:Id "abc" :Name "/web" :Image "i" :Config {} :Mounts []
                     :State (merge {:StartedAt (.toISOString (js/Date. (- now 1000)))} state)
                     :RestartCount restarts}
                    (docker/describe-container now nil)
                    :attrs
                    (dissoc :docker/id)))
        dir   (tmp)]
    (with-store dir)
    (is (= {:docker/status "restarting" :docker/exit-code 127}
           (attrs {:Status "restarting" :ExitCode 127} 9)))
    (store/reconcile! :docker [(store/snapshot "container:abc" :container "web"
                                               {:docker/exit-code 127} [])])
    (is (= {:docker/status "restarting" :docker/exit-code 127}
           (attrs {:Status "running" :ExitCode 0} 9)) "between two crashes")
    (is (= {:docker/status "running"}
           (attrs {:Status "running" :ExitCode 0
                   :StartedAt (.toISOString (js/Date. (- now 100000)))} 9)) "recovered")
    (is (= {:docker/status "running"} (attrs {:Status "running" :ExitCode 0} 0)))
    (is (= {:docker/status "running" :docker/unhealthy? true}
           (attrs {:Status "running" :Health {:Status "unhealthy"}} 0)))
    (is (= {:docker/status "exited" :docker/exit-code 0}
           (attrs {:Status "exited" :ExitCode 0 :Health {:Status "unhealthy"}} 0)))
    (rm dir)))

(deftest vanished-mounts-are-traced-to-their-root
  (let [minute 60000
        docker-made {:dir? true :uid 0 :born (* 100 minute)}
        fake   {"/"               {:dir? true :uid 0 :born 0}
                "/home"           {:dir? true :uid 0 :born 0}
                "/home/u"         {:dir? true :uid 1000 :born 0}
                "/home/u/keep"    {:dir? true :uid 1000 :born (* 200 minute)}
                "/home/u/data"    {:dir? true :uid 0 :born (* 10.5 minute)}
                "/home/u/dev"     docker-made
                "/home/u/dev/a"   docker-made
                "/home/u/dev/a/nginx.conf" docker-made
                "/home/u/used"    docker-made}
        root   #(mounts/lost-root {:stat   (fn [p] (if (= "/home/u/secret" p)
                                                     (throw (js/Error. "EACCES"))
                                                     (fake p)))
                                   :empty? (fn [p] (not= "/home/u/used" p))}
                                  % (* 10 minute))]
    (is (= "/home/u/dev" (root "/home/u/dev/a/nginx.conf")) "replaced by an empty folder")
    (is (= "/home/u/dev" (root "/home/u/dev/b/c")) "missing below a replaced folder")
    (is (= "/home/u/gone" (root "/home/u/gone/x/y")) "simply missing")
    (is (nil? (root "/home/u/keep")) "the user's own, even if newer")
    (is (nil? (root "/home/u/data")) "created with the container")
    (is (nil? (root "/home/u/used")) "has something in it")
    (is (nil? (root "/home/u/secret")) "cannot tell")
    (is (= "/gone" (mounts/lost-root {:stat {"/" docker-made} :empty? (constantly false)}
                                     "/gone/x" (* 10 minute)))
        "a disk newer than the container is not itself missing")))

(deftest lost-mounts-of-a-container
  (let [c {:Created "2026-01-01T00:00:00Z" :State {:Status "exited"}
           :Mounts [{:Type "bind" :Source "/nonexistent-akashi/a/b"}
                    {:Type "bind" :Source "/tmp/nonexistent-akashi"}
                    {:Type "volume" :Source "/nonexistent-akashi/v"}
                    {:Type "bind" :Source js/__dirname}]}]
    (is (= [{:source "/nonexistent-akashi/a/b" :root "/nonexistent-akashi"}] (mounts/lost c)))
    (is (= "/x" (mounts/label "/x")))
    (is (= "~/x" (mounts/label (str (os/homedir) "/x"))))))

(deftest docker-errors-lead-with-the-cause
  (let [first-line #(first (str/split-lines (docker/readable-error %)))]
    (is (= "failed to bind host port 127.0.0.1:80/tcp: address already in use"
           (first-line (str "Error response from daemon: failed to set up container networking: "
                            "driver failed programming external connectivity on endpoint web (ab12): "
                            "failed to bind host port 127.0.0.1:80/tcp: address already in use\n"
                            "failed to start containers: 9042"))))
    (is (= "\"foo\": executable file not found in $PATH"
           (first-line (str "Error response from daemon: failed to create task for container: "
                            "OCI runtime create failed: runc create failed: exec: \"foo\": "
                            "executable file not found in $PATH: unknown"))))
    (is (= "No such container: x"
           (docker/readable-error "Error response from daemon: No such container: x")))
    (is (= "timed out" (docker/readable-error "timed out")))))

(deftest command-validation
  (is (nil? (command/problems {:command/type :file/rename :resource/id "file:/a" :name "b.txt"})))
  (doseq [bad [{:command/type :file/rename :resource/id "file:/a" :name "../b"}
               {:command/type :file/rename :resource/id "file:/a" :name ".."}
               {:command/type :git/commit :resource/id "repo:/a" :message "  "}
               {:command/type :process/signal :resource/id "process:1" :signal "SIGSEGV"}
               {:command/type :file/open :resource/id "file:/a" :path "/etc/passwd"}
               {:command/type :nope}
               nil]]
    (is (some? (command/problems bad)) (pr-str bad))))

(deftest paths-cannot-leave-the-workspace
  (let [dir (tmp) root (with-store dir)
        outside (path/join dir "outside") link (path/join root "link")]
    (fs/mkdirSync outside)
    (fs/writeFileSync (path/join outside "secret") "s")
    (fs/writeFileSync (path/join root "ok") "hello")
    (fs/symlinkSync outside link)
    (is (= "hello" (:text (files/preview (file-snapshot (path/join root "ok"))))))
    (is (thrown? js/Error (files/preview (file-snapshot (path/join outside "secret")))))
    (is (thrown? js/Error (files/preview (file-snapshot (path/join link "secret")))))
    (rm dir)))

(deftest files-are-only-written-over-what-was-read
  (async done
    (let [dir (tmp) root (with-store dir) p (path/join root "a")
          r    (file-snapshot p)
          save (fn [version text]
                 (commands/execute! {} {:command/type :file/write :resource/id (files/file-id p)
                                        :version version :text text}))
          disk #(fs/readFileSync p "utf8")]
      (fs/writeFileSync p "one\r\ntwo\r\n" #js {:mode 0755})
      (store/reconcile! :files [r])
      (let [{:keys [text version]} (files/preview r)]
        (is (= "one\ntwo\n" text))
        (-> (save version "secret\nthree\n")
            (.then (fn [result]
                     (is (= {:ok true} result))
                     (is (= "secret\r\nthree\r\n" (disk)) "line ends stay as they were")
                     (is (= 0755 (bit-and 0777 (.-mode (fs/statSync p)))))
                     (save version "mine")))
            (.then (fn [{:keys [error]}]
                     (is (re-find #"changed on disk" error))
                     (is (= "secret\r\nthree\r\n" (disk)))
                     (is (not (re-find #"secret|mine" (fs/readFileSync (path/join dir "events.edn") "utf8")))
                         "contents are never recorded")))
            (.catch #(is (nil? %)))
            (.finally (fn [] (rm dir) (done))))))))

(deftest what-an-editor-would-damage-is-read-only
  (let [dir (tmp) root (with-store dir) p (path/join root "a")
        look (fn [content] (fs/writeFileSync p content) (files/preview (file-snapshot p)))]
    (is (nil? (:read-only (look ""))))
    (is (nil? (:read-only (look "\uFEFFé\n"))))
    (doseq [content ["a\r\nb\n" "a\rb" (js/Buffer.from #js [0xff 0x41]) (js/Buffer.from #js [0 1])
                     (.repeat "x" 300000)]]
      (let [{:keys [read-only version]} (look content)]
        (is (some? read-only))
        (is (nil? version))))
    (rm dir)))

(deftest commands-are-confirmed-and-audited
  (async done
    (let [dir (tmp) root (with-store dir) p (path/join root "a")
          asked (atom []) trashed (atom [])
          ui  (fn [answer] {:confirm (fn [q] (swap! asked conj q) (js/Promise.resolve answer))
                            :trash   (fn [p] (swap! trashed conj p) (js/Promise.resolve))})
          cmd {:command/type :file/trash :resource/id (files/file-id p)}
          last-type #(:event/type (peek (store/events)))]
      (fs/writeFileSync p "x")
      (store/reconcile! :files [(file-snapshot p)])
      (-> (commands/execute! (ui false) cmd)
          (.then (fn [r]
                   (is (= {:cancelled true} r))
                   (is (= [] @trashed))
                   (is (= :resource/observed (last-type)))
                   (commands/execute! (ui true) cmd)))
          (.then (fn [r]
                   (is (= {:ok true} r))
                   (is (= [p] @trashed))
                   (is (= 2 (count @asked)))
                   (is (= :command/succeeded (last-type)))
                   (commands/execute! (ui true) (assoc cmd :resource/id "file:/nope"))))
          (.then (fn [r]
                   (is (:error r))
                   (is (= :command/failed (last-type)))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (rm dir) (done)))))))

(deftest interrupting-actions-ask-first
  (async done
    (let [dir   (tmp) _ (with-store dir)
          asked (atom [])
          ui    {:confirm (fn [q] (swap! asked conj q) (js/Promise.resolve false))}
          c     (store/snapshot "container:x" :container "web" {:docker/id "x"} [])
          proc  (store/snapshot "process:1@s" :process "vim" {:process/pid 1} [])
          run   #(commands/execute! ui %)
          repo  (store/snapshot "repo:/r" :repo "vim-config" {:git/repo "/r" :git/conflicts ["a"]} [])]
      (store/reconcile! :git [repo])
      (store/reconcile! :docker [c])
      (store/reconcile! :processes [proc])
      (-> (js/Promise.all
           (into-array
            (concat (for [t [:docker/stop :docker/restart :docker/remove]]
                      (run {:command/type t :resource/id "container:x"}))
                    [(run {:command/type :git/stage-all :resource/id "repo:/r"})
                     (run {:command/type :process/signal :resource/id "process:1@s"
                           :signal "SIGTERM"})])))
          (.then (fn [results]
                   (is (every? #{{:cancelled true}} results))
                   (is (= 5 (count @asked)))
                   (is (every? #(re-find #"web|vim|resolved in a\?" %) @asked))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (rm dir) (done)))))))

(deftest git-scan
  (async done
    (let [dir  (tmp) repo (path/join dir "r")
          run  (fn [& args] (cp/execFileSync "git" (into-array (concat ["-C" repo] args))))
          kinds #(frequencies (map :resource/kind %))]
      (fs/mkdirSync repo)
      (run "init" "-q" "-b" "main")
      (-> (git/scan repo)
          (.then (fn [snapshots]
                   (is (= {:repo 1} (kinds snapshots)) "no commits yet")
                   (fs/writeFileSync (path/join repo "a b") "1")
                   (fs/mkdirSync (path/join repo "d"))
                   (fs/writeFileSync (path/join repo "d" "é") "1")
                   (run "add" ".")
                   (run "-c" "user.name=T" "-c" "user.email=t@example.com"
                        "-c" "commit.gpgsign=false" "commit" "-qm" "First")
                   (fs/writeFileSync (path/join repo "a b") "2")
                   (run "remote" "add" "origin" "git@github.com:some-org/my-repo.git")
                   (run "remote" "add" "backup" "/srv/backup.git")
                   (git/scan repo)))
          (.then (fn [snapshots]
                   (is (= {:repo 1 :branch 1 :commit 1} (kinds snapshots)))
                   (is (contains? (:edges (first snapshots))
                                  ["has changes in" (files/file-id (path/join repo "a b"))]))
                   (is (nil? (:git/conflicts (:attrs (first snapshots)))))
                   (is (= [["hosted at" "github:some-org/my-repo"]]
                          (filter #(= "hosted at" (first %)) (:edges (first snapshots)))))
                   (let [commit (first (filter #(= :commit (:resource/kind %)) snapshots))]
                     (is (= #{["changed" (files/file-id (path/join repo "a b"))]
                              ["changed" (files/file-id (path/join repo "d" "é"))]}
                            (:edges commit)))
                     (is (= "First" (:git/subject (:attrs commit)))))
                   ;; two branches that change the same line
                   (let [commit #(run "-c" "user.name=T" "-c" "user.email=t@example.com"
                                      "-c" "commit.gpgsign=false" "commit" "-qam" %)]
                     (commit "Ours")
                     (run "switch" "-qc" "other" "HEAD~1")
                     (fs/writeFileSync (path/join repo "a b") "3")
                     (commit "Theirs")
                     (try (cp/execFileSync "git" #js ["-C" repo "-c" "user.name=T"
                                                      "-c" "user.email=t@example.com"
                                                      "merge" "-q" "main"]
                                           #js {:stdio "ignore"})
                          (catch :default _ "exits with 1 on conflicts"))
                     ;; on no branch here, only on one of a remote, and under a tag
                     (doseq [[ref text] [["refs/remotes/origin/far" "Far"] ["refs/tags/v1" "Tagged"]]]
                       (run "update-ref" ref
                            (str/trim (str (run "-c" "user.name=T" "-c" "user.email=t@example.com"
                                                "commit-tree" "-p" "main" "-m" text "main^{tree}"))))))
                   (git/scan repo)))
          (.then (fn [[snapshot :as all]]
                   (is (= {"First" 2 "Ours" 1 "Theirs" 1 "Far" 0 "Tagged" 0}
                          (into {} (map (comp (juxt :git/subject :git/files-changed) :attrs))
                                (filter #(= :commit (:resource/kind %)) all))))
                   (is (= ["a b"] (:git/conflicts (:attrs snapshot))))
                   (is (contains? (:edges snapshot)
                                  ["has conflicts in" (files/file-id (path/join repo "a b"))]))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (rm dir) (done)))))))

(defn- until
  "Resolves once `f` is truthy, or after `ms`, to the last value of `f`."
  [ms f]
  (let [deadline (+ (js/Date.now) ms)]
    (js/Promise.
     (fn [resolve _]
       ((fn poll []
          (let [v (f)]
            (if (or v (> (js/Date.now) deadline))
              (resolve v)
              (js/setTimeout poll 50)))))))))

(deftest git-ignored-files-are-left-out
  (async done
    (let [dir    (tmp) root (with-store dir)
          write! (fn [p text]
                   (let [p (path/join root p)]
                     (fs/mkdirSync (path/dirname p) #js {:recursive true})
                     (fs/writeFileSync p text)))
          init!  (fn [p] (cp/execFileSync "git" #js ["init" "-q" (path/join root p)]))
          shown  (fn [] (into #{} (map #(path/relative root (get-in % [:attrs :file/path])))
                              (store/resources-from :files)))
          shows  (fn [expected]
                   (.then (until 5000 #(= expected (shown)))
                          (fn [_] (is (= expected (shown))))))]
      ;; the root is no repo itself; the two repos have opposite rules
      (init! "a") (init! "b")
      (write! "a/.gitignore" "*.log\nbuild/\n")
      (write! "a/x.log" "") (write! "a/build/out.js" "") (write! "a/keep.log" "")
      (cp/execFileSync "git" #js ["-C" (path/join root "a") "add" "-f" "keep.log"])
      (write! "b/x.log" "")
      (write! "loose.log" "")
      (files/sync-roots! (path/join dir "private") (fn [_ _]))
      (let [base #{"" "a" "a/.gitignore" "a/keep.log" "b" "b/x.log" "loose.log"}]
        (-> (shows base)
            (.then (fn []
                     (write! "a/later.log" "") (write! "a/later.txt" "")
                     (shows (conj base "a/later.txt"))))
            (.then (fn []
                     (write! "a/.gitignore" "*.txt\nbuild/\n")
                     (shows (conj base "a/x.log" "a/later.log"))))
            (.catch #(is (nil? %)))
            (.finally (fn [] (files/stop!) (rm dir) (done))))))))

(deftest an-ignored-folder-you-add-is-shown
  (async done
    (let [dir  (tmp) root (with-store dir)
          git! (fn [& args] (cp/execFileSync "git" (clj->js (into ["-C" dir] args)) #js {:stdio "ignore"}))
          seen (fn [] (into #{} (map :resource/label) (store/resources-from :files)))]
      ;; as when your home folder is a repository. One tracked file must not hide the others
      (git! "init" "-q")
      (fs/writeFileSync (path/join dir ".gitignore") "work\n")
      (fs/mkdirSync (path/join root "inbox"))
      (fs/writeFileSync (path/join root "tracked.md") "")
      (git! "add" "-f" "work/tracked.md")
      (fs/writeFileSync (path/join root "inbox" "today.md") "")
      (files/sync-roots! (path/join dir "private") (fn [_ _]))
      (-> (until 5000 #(= 4 (count (seen))))
          (.then (fn [_] (is (= #{"work" "tracked.md" "inbox" "today.md"} (seen)))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (files/stop!) (rm dir) (done)))))))

(deftest what-is-open-is-shown-though-it-is-left-out
  (let [dir (tmp) root (with-store dir) p #(apply path/join root %&)]
    (fs/mkdirSync (p "out" "deep") #js {:recursive true})
    (fs/writeFileSync (p "out" "deep" "a.txt") "x")
    (store/reconcile! :files [(store/snapshot (files/file-id root) :directory "work" {:file/path root} [])])
    (let [found (files/lineage (p "out" "deep" "a.txt"))]
      (is (= ["a.txt" "deep" "out"] (map :resource/label found)) "up to what is watched")
      (is (= [:file :directory :directory] (map :resource/kind found)))
      (is (= #{["in" (files/file-id root)]} (:edges (last found))))
      (store/reconcile! :emacs found)
      (is (= 3 (count (files/lineage (p "out" "deep" "a.txt")))) "for as long as it is open")
      (store/update! :files [(assoc-in (first found) [:attrs :file/size] 1)] [])
      (is (empty? (files/lineage (p "out" "deep" "a.txt"))) "until the watcher finds it")
      (store/reconcile! :emacs [])
      (is (store/resource (files/file-id (p "out" "deep" "a.txt"))) "whose it then is"))
    (is (files/reachable? (p "out" "deep" "a.txt")))
    (is (not (files/reachable? (p ".git" "COMMIT_EDITMSG"))))
    (is (not (files/reachable? (path/join dir "elsewhere.txt"))))
    (is (empty? (files/lineage (path/join dir "elsewhere.txt"))))
    (rm dir)))

(deftest who-reports-a-file-can-change
  (let [dir (tmp) root (with-store dir) p #(apply path/join root %&)
        id  files/file-id source #(:source (store/resource (id %)))
        out (p "out") file (p "out" "a.txt")
        folder #(store/snapshot (id %) :directory (path/basename %) {:file/path %} [["in" (id (path/dirname %))]])]
    (fs/mkdirSync out)
    (fs/writeFileSync file "x")
    (store/reconcile! :files [(store/snapshot (id root) :directory "work" {:file/path root} [])])
    (store/reconcile! :emacs (files/lineage file))
    (testing "the watcher only removes what is its own"
      (store/update! :files [] [(id file)])
      (is (= :emacs (source file))))
    (testing "a folder looks the same to both, and is the watcher's once that sees it"
      (store/update! :files [(folder out)] [])
      (is (= :files (source out)))
      (is (nil? (store/update! :files [(folder out)] [])) "which is said once")
      (store/reconcile! :emacs [])
      (is (= :files (source out))))
    (rm dir)))

(deftest what-is-open-stays-within-what-you-added
  (let [dir (tmp) root (with-store dir) p #(apply path/join root %&)
        path-id @#'emacs/path-id]
    (fs/mkdirSync (path/join dir "elsewhere"))
    (fs/symlinkSync (path/join dir "elsewhere") (p "link"))
    (fs/mkdirSync (p "real"))
    (fs/symlinkSync (p "real") (p "alias"))
    (fs/mkdirSync (p "private"))
    (fs/writeFileSync (p "private" "keys.jsonl") "")
    (files/sync-roots! (p "private") (fn [_ _]))
    (files/stop!)
    (is (nil? (path-id (p "link"))) "a link that leads out")
    (is (= (files/file-id (p "real")) (path-id (p "alias"))))
    (is (nil? (path-id (p "private" "keys.jsonl"))) "nor what Akashi keeps itself")
    (testing "in a folder in another one that you added too, the inner one counts"
      (store/emit! :user [[:workspace/root-added {:path (p "node_modules" "lib")}]])
      (is (files/reachable? (p "node_modules" "lib" "x.js")))
      (is (not (files/reachable? (p "node_modules" "other" "x.js")))))
    (testing "the top of the file system ends it"
      (store/emit! :user [[:workspace/root-added {:path "/"}]])
      (is (> 9 (count (take 100 (files/lineage "/etc/hostname"))))))
    (rm dir)))

(deftest what-you-agreed-to-is-what-is-done
  (async done
    (let [dir (tmp) _ (with-store dir) state @#'emacs/state before @state
          show! (fn [folder]
                  (fs/mkdirSync (path/join dir folder) #js {:recursive true})
                  (swap! state assoc :live {:buffers [{:id "buffer:1" :name folder :file (path/join dir folder "a.txt")}]}))
          asked (atom nil)]
      (show! "one")
      (-> (commands/execute! {:confirm (fn [q] (reset! asked q) (show! "two") (js/Promise.resolve true))}
                             {:command/type :workspace/add-folder-of :resource/id "buffer:1"})
          (.then (fn [r]
                   (is (= {:ok true} r))
                   (is (str/includes? @asked (path/join dir "one")))
                   (is (contains? (store/roots) (path/join dir "one")))
                   (is (not (contains? (store/roots) (path/join dir "two"))))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (reset! state before) (rm dir) (done)))))))

(deftest namespaces-are-read-for-both-platforms
  (is (= {:name "a.b" :needs #{[:cljs 'x.y] [:clj 'x.y] [:cljs 'z.core] [:clj 'z.core]
                                [:clj 'only.clj] [:cljs 'only.cljs] [:macros 'm.n]
                                [:cljs "react-dom/client"] [:clj "react-dom/client"]}}
         (deps/parse-ns
          "(ns ^:dev a.b \"doc\"
             (:require [x.y :as y] z.core [alias.only :as-alias o] [\"react-dom/client\" :as c]
                       #?(:clj [only.clj] :cljs [only.cljs]))
             (:require-macros [a.b] [m.n]))
           (def broken #(" [:cljs :clj])))
  (is (nil? (deps/parse-ns "{:not :code}" [:clj]))))

(deftest npm-packages-resolve-like-node
  (let [lock #js {:packages
                  (clj->js {"" {}
                            "node_modules/a" {:version "1.0.0" :dependencies {"b" "^1" "gone" "1"}}
                            "node_modules/a/node_modules/b" {:version "1.5.0" :dependencies {"c" "1"}}
                            "node_modules/b" {:version "2.0.0"}
                            "node_modules/c" {:version "3.0.0" :dependencies {"b" "^2" "a" "1"}}
                            "node_modules/@s/mac" {:version "1.0.0" :optional true}})}
        {:keys [direct packages] :as found}
        (deps/npm #js {:dependencies #js {:a "^1"} :devDependencies #js {:b "^2" :new "^9"}}
                  lock (constantly false))
        id #(str "package:npm:" %)]
    (is (= {(id "a@1.0.0") "depends on" (id "b@2.0.0") "develops with" (id "new@^9") "develops with"}
           direct))
    (is (= #{(id "b@1.5.0")} (:needs (packages (id "a@1.0.0")))) "its own copy wins")
    (is (= #{(id "b@2.0.0") (id "a@1.0.0")} (:needs (packages (id "c@3.0.0")))))
    (is (not (contains? packages (id "@s/mac@1.0.0"))) "for another platform")
    (is (= [(id "b@1.5.0") (id "b@2.0.0")] (deps/duplicates found)))
    (is (= 5 (count (deps/nearest 100 found))) "cycles end")
    (is (= (set (keys direct)) (deps/nearest 3 found)) "closest first")))

(deftest maven-packages-use-the-resolved-version
  (let [{:keys [direct packages]}
        (deps/maven {"re-frame/re-frame" "1.0" "new/new" "2"}
                    '{:dependencies  [[thheller/shadow-cljs "3" :classifier "aot"] [re-frame/re-frame "1.0"]]
                      :deps-resolved {[thheller/shadow-cljs "3" :classifier "aot"] #{[nrepl "0.9"]}
                                      [re-frame "1.0"] nil
                                      [nrepl "1.3"] nil}})
        id #(str "package:maven:" %)]
    (is (= {(id "thheller/shadow-cljs@3") "develops with"
            (id "re-frame/re-frame@1.0") "depends on"
            (id "new/new@2") "depends on"}
           direct))
    (is (= #{(id "nrepl/nrepl@1.3")} (:needs (packages (id "thheller/shadow-cljs@3")))))))

(deftest dependencies-of-a-workspace
  (let [dir    (tmp) root (with-store dir)
        write! (fn [p text]
                 (let [p (path/join root p)]
                   (fs/mkdirSync (path/dirname p) #js {:recursive true})
                   (fs/writeFileSync p text)
                   p))
        ps     [(write! "package.json" "{\"name\":\"demo\",\"dependencies\":{\"react-dom\":\"^19\"}}")
                (write! "src/a.cljs" "(ns a (:require [b] [\"react-dom/client\" :as c] [\"fs\" :as fs]))")
                (write! "src/b.cljc" "(ns b)")]
        poll!  (fn [ps] (store/reconcile! :files (map file-snapshot ps)) (deps/poll!))
        a      (str "namespace:" (path/join root "src/a.cljs"))
        b      (str "namespace:" (path/join root "src/b.cljc"))
        needs  #(into #{} (keep (fn [[rel to]] (when (= "requires" rel) to))) (:edges (store/resource a)))]
    (poll! ps)
    (is (= "demo" (:resource/label (store/resource (str "project:" root)))))
    (is (= #{b "package:npm:react-dom@^19"} (needs)))
    (is (nil? (poll! ps)) "nothing changed, nothing recorded")
    (testing "a half-written file keeps what was known"
      (write! "src/a.cljs" "(ns a (:require [b")
      (is (nil? (deps/poll!))))
    (write! "src/a.cljs" "(ns a (:require [b]))")
    (deps/poll!)
    (is (= #{b} (needs)))
    (poll! [])
    (is (empty? (store/resources-from :deps)))
    (rm dir)))

(deftest requires-stay-on-their-platform
  (let [dir   (tmp) root (with-store dir)
        write (fn [p text] (fs/writeFileSync (path/join root p) text) (path/join root p))
        ps    [(write "a.clj" "(ns a (:require [b]))") (write "a.cljs" "(ns a)")
               (write "b.clj" "(ns b)") (write "b.cljs" "(ns b (:require [a]) (:require-macros [a]))")]
        id    #(str "namespace:" (path/join root %))]
    (store/reconcile! :files (map file-snapshot ps))
    (deps/poll!)
    (is (contains? (:edges (store/resource (id "a.clj"))) ["requires" (id "b.clj")]))
    (is (= #{["requires" (id "a.cljs")] ["uses macros from" (id "a.clj")]}
           (disj (:edges (store/resource (id "b.cljs"))) ["defined in" (files/file-id (path/join root "b.cljs"))]))
        "the macros needing b is no circle")
    (rm dir)))

(deftest headings-in-plain-text
  (doseq [[text wanted] {"# A *b* [c](d) ##  " "A b c" "### " "" "A\n===  " "A" "A\nb\n--" "A\nb" "A = b" "A = b" "## a # b" "a # b"}]
    (is (= wanted (reading/plain text))))
  (let [from (js/Date.now)]
    (reading/plain (str "# a" (str/join (repeat 200000 " ")) "b"))
    (is (> 1000 (- (js/Date.now) from)) "all windows wait for it")))

(deftest links-in-markdown-are-read
  (is (= ["b.md" "x y.png" "s.svg" "c.md" "ref.md#x" "a_(b).md" "d(.md"]
         (:urls (reading/links (str "[a](b.md \"title\") ![i](<x y.png>) [![s](s.svg)](c.md) `[n](no.md)`\n\n"
                             "```\n[n](no.md)\n```\n\n[r]: ref.md#x\n\n[p](a_(b).md) [e](d\\(.md) [again](b.md)\n"))))))

(deftest links-in-markdown-lead-somewhere
  (let [dir   (tmp) repo (path/join dir "repo") p (path/join repo "docs/a.md")
        file  #(files/file-id (path/join repo %))
        links (fn [text] (fs/writeFileSync p text) (:ids (markdown/targets dir p files/file-id)))]
    (fs/mkdirSync (path/join repo "docs") #js {:recursive true})
    (fs/mkdirSync (path/join repo ".git"))
    (is (= #{(file "docs/b.md") (file "src") (file "docs/x y.md")}
           (links "[b](b.md#part) [src](../src/) [x](x%20y.md) [self](a.md) [here](#part)")))
    (is (= #{(file "top.md") (file "docs/b.md")}
           (links (str "[top](/top.md) [whole path](" repo "/docs/b.md)"))))
    (is (= #{"github:o/n" "pr:o/n#8" "issue:o/n#7" "pr:o/n#7" "github-file:o/n@main:a.md"}
           (links (str "[r](https://github.com/O/n) [p](https://github.com/o/n/pull/8/files#x) "
                       "https://github.com/o/n/issues/7. [f](https://github.com/o/n/blob/main/a.md)"))))
    (is (= #{"web:https://example.org/a.md"} (links "[w](https://example.org/a.md) [m](mailto:a@b.org) me@b.org www.b.org [bad](//b.org/x)")))
    (is (nil? (markdown/targets dir (path/join repo "a.txt") files/file-id)))
    (fs/symlinkSync p (path/join repo "link.md"))
    (is (nil? (markdown/targets dir (path/join repo "link.md") files/file-id)))
    (rm dir)))

(deftest wiki-links-are-read
  (is (= {:urls ["u.md"] :names ["One" "two words" "a/b" "pic.png" "cell"]}
         (reading/links (str "[[One]] [[two words#part|shown]] [[a/b]] ![[pic.png]] [[#here]] [[one two]](u.md) `[[x y]]`\n\n"
                              "```clojure\n(let [[a b] c] [[d]])\n```\n\n|a|b|\n|-|-|\n|[[cell\\|text]]|c|\n")))))

(deftest wiki-links-mean-the-closest-file
  (let [index (markdown/by-name ["/w/a/note.md" "/w/b/Note.md" "/w/b/c/x.md" "/w/pic.png" "/w/note.txt"])
        from  (partial markdown/named index)]
    (is (= "/w/a/note.md" (from "/w/a/x.md" "note")))
    (is (= "/w/b/Note.md" (from "/w/b/c/x.md" "NOTE")))
    (is (= "/w/b/Note.md" (from "/w/a/x.md" "b/note")))
    (is (= "/w/a/note.md" (from "/w/a/x.md" "note.md")))
    (is (= "/w/pic.png" (from "/w/a/x.md" "pic.png")))
    (is (nil? (from "/w/a/x.md" "pic")))
    (is (nil? (from "/w/a/x.md" "other/note")))))

(deftest wiki-links-follow-the-files
  (async done
    (let [dir    (tmp) root (with-store dir)
          id     #(files/file-id (path/join root %))
          write! (fn [p text] (fs/writeFileSync (path/join root p) text))
          links  (fn [] (into #{} (keep (fn [[rel to]] (when (= "links to" rel) to)))
                              (:edges (store/resource (id "a.md")))))
          shows  (fn [expected]
                   (.then (until 5000 #(= expected (links))) (fn [_] (is (= expected (links))))))]
      (write! "a.md" "[[b]] [[later]] [c](c.md)")
      (write! "b.md" "")
      (files/sync-roots! (path/join dir "private") (fn [_ _]))
      (-> (shows #{(id "b.md") (id "c.md")})
          (.then (fn [] (write! "later.md" "") (shows #{(id "b.md") (id "c.md") (id "later.md")})))
          (.then (fn [] (fs/unlinkSync (path/join root "b.md")) (shows #{(id "c.md") (id "later.md")})))
          (.then (fn [] (write! "a.md" "[[later]]") (shows #{(id "later.md")})))
          (.then (fn [] (write! "a.md" "") (shows #{})))
          (.catch #(is (nil? %)))
          (.finally (fn [] (files/stop!) (rm dir) (done)))))))
