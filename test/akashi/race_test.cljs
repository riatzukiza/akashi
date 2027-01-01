(ns akashi.race-test
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.health :as health]
            [akashi.main.git :as git]
            [akashi.main.plans :as plans]
            [akashi.main.race :as race]
            [akashi.main.store :as store]
            [akashi.race :as standings]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(defn- meta-json [c submission cost parent]
  (js/JSON.stringify
   (clj->js {:schema_version "rtz-submission-metadata-v1" :race_id (first (str/split c #"-"))
             :spec_version 1 :submission_id submission :case_id c :claimed_cost cost :parent_id parent})
   nil 2))

(defn- tmp [] (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))))

(defn- write! [file text]
  (fs/mkdirSync (path/dirname file) #js {:recursive true})
  (fs/writeFileSync file text))

(def ^:private engine
  {:clone "/c/engine"
   :races [{:race_id "O02" :spec_version 1 :title "Sorting" :work_unit "Swaps"
            :cases [{:case_id "O02-1" :baseline_cost 42 :reference_cost 40 :lifecycle_state "open"}
                    {:case_id "O02-2" :baseline_cost 9 :reference_cost 9 :lifecycle_state "optimal"}]}]
   :issues [{:issue_number 4 :case_id "O02-1" :spec_version 1 :title "[O02-1 v1]" :status "open"}]})

(defn- solution [submission cost & {:as more}]
  (merge {:id (str "solution:O02/v1/" submission) :race "O02" :version 1 :case "O02-1"
          :submission submission :cost cost :parent "baseline"} more))

(deftest logins
  (is (= "Ann-b" (race/login-of "123+Ann-b@users.noreply.github.com")))
  (is (= "ann" (race/login-of "ann@users.noreply.github.com")))
  (is (nil? (race/login-of "ann@example.com"))))

(deftest solutions-in-the-history
  (async done
    (let [dir (tmp)
          additions @#'race/additions
          read #(additions dir "ann@example.com" "--branches")
          git! (fn [& args] (cp/execFileSync "git" (clj->js (into ["-C" dir "-c" "user.name=Ann" "-c" "user.email=ann@example.com"
                                                                  "-c" "commit.gpgsign=false"] args))
                                             #js {:stdio "ignore"}))
          add! (fn [submission cost subject]
                 (write! (path/join dir "submissions" "O02" "v1" submission "metadata.json")
                         (meta-json "O02-1" submission cost "baseline"))
                 (write! (path/join dir "submissions" "O02" "v1" submission "candidate.sbean")
                         "alg a {\n tiles t(rows: 2) {\n tile(0, 1);\n }\n}\n")
                 (write! (path/join dir "submissions" "O02" "v1" submission "notes.md")
                         "# a\n\nSubmitted by WREN (`@ann`)\n\n- **Method:** beam search, then annealing\n- **Start:** a solver\n")
                 (git! "add" "-A")
                 (git! "commit" "-m" subject))]
      (git! "init" "-q")
      (write! (path/join dir "submissions" "O02" "v1" "junk" "metadata.json") "{not json")
      (add! "a-31" 31 "[O02] a-31 (#74)")
      (add! "b-30" 30 "two (#1) of them")
      (-> (read)
          (.then (fn [found]
                   (let [[b a] found]
                     (is (= 2 (count found)) "what isn't metadata is left out")
                     (is (= [74 31 "[O02] a-31" "submissions/O02/v1/a-31" true]
                            ((juxt :pr :cost :title :folder :yours?) a)))
                     (is (= [["annealing" "beam search"] "WREN" 3] ((juxt :methods :agent (comp count :parts)) a)))
                     (is (string? (:branch a)) "where it can be found")
                     (is (= {:form "tiles" :parts #{"tile(0, 1)"}} (:plan a)))
                     (is (nil? (:pr b)) "only at the end of the subject"))
                   (write! (path/join dir "submissions" "O02" "v1" "a-31" "metadata.json") (meta-json "O02-1" "a-31" 29 "baseline"))
                   (git! "commit" "-am" "Better")
                   (.then (read)
                          (fn [[_ a :as again]]
                            (is (= 2 (count again)))
                            (is (= 29 (:cost a)) "as it was changed since")
                            (is (= (dissoc (second found) :cost) (dissoc a :cost)) "and still from when it was added")))))
          (.catch #(is (nil? %)))
          (.then (fn [] (do (store/close!) (fs/rmSync dir #js {:recursive true})) (done)))))))

(deftest cases-in-titles
  (is (= "ML018-2" (race/case-in "ML018-2 (v1): improve cost 140 -> 138 [WREN]")))
  (is (= "ML072-1" (race/case-in "[ML072 v1 (ML072-1)] ml072-v1-case1-opt-8")))
  (is (= "ML111-v2-1" (race/case-in "[ML111 v2 (ML111-v2-1)] ml111-v2-case1-93")))
  (is (nil? (race/case-in "[OPT-04 v1] opt04-mapelites-greedy-r12-v1"))))

(deftest how-far-a-solution-got
  (let [by (into {} (map (juxt :submission identity))
                 (race/solutions {:me "me"
                                  :merged   [(solution "a" 31 :pr 1 :yours? true)]
                                  :branches [(solution "a" 31 :yours? true) (solution "b" 30 :yours? true)
                                             (solution "c" 29 :yours? true)]
                                  :staged   [(solution "c" 28 :yours? true) (solution "d" 27 :yours? true)]
                                  :pulls    {"solution:O02/v1/b" (solution "b" 99 :pr 2 :state "open" :login "me")
                                             "solution:O02/v1/e" (solution "e" 26 :pr 3 :state "open" :login "you")}}))]
    (is (= {"a" "merged" "b" "open" "c" "not merged" "d" "staged" "e" "open"} (update-vals by :state)))
    (is (= [30 2] ((juxt :cost :pr) (by "b"))) "the metadata counts, not the name")
    (is (= "me" (:login (by "d"))))
    (is (= "you" (:login (by "e"))))))

(deftest standings
  (let [{:keys [ours others files]}
        (race/describe engine
                       {:clone "/c/agents" :me "me"
                        :merged   [(solution "a" 35 :pr 1 :sha "s1" :title "t" :login "me" :yours? true)
                                   (solution "b" 31 :pr 2 :sha "s2" :title "t" :login "you" :parent "E-O02-v1-PR1")]
                        :branches [(solution "c" 31 :yours? true)]
                        :pulls    {"solution:O02/v1/c" (solution "c" 31 :pr 3 :state "open" :login "me" :yours? true)}}
                       ["/c/work/O02-1.sbean" "/c/work/solve_o02_fast.py" "/c/work/other.py"])
        by    (into {} (map (juxt :resource/id identity)) (concat ours others))
        attrs #(:attrs (by %))
        c     "case:O02-1/v1"]
    (is (= [31 "you" true nil] ((juxt :race/record :race/holder :race/beaten? :race/yours?) (attrs c))))
    (is (every? (:edges (by c)) [["record" "solution:O02/v1/b"] ["in" "race:O02/v1"]
                                 ["discussed in" (str "issue:" standings/agents "#4")]
                                 ["worked on in" "file:/c/work/O02-1.sbean"]]))
    (is (contains? (:edges (by "race:O02/v1")) ["worked on in" "file:/c/work/solve_o02_fast.py"]))
    (is (= "proven optimal" (:race/state (attrs "case:O02-2/v1"))))
    (is (contains? (:edges (by "solution:O02/v1/b")) ["improves on" "solution:O02/v1/a"]))
    (is (true? (:race/superseded? (attrs "solution:O02/v1/a"))))
    (is (= "https://racetozero.dev/entries/E-O02-v1-PR2/" (:race/url (attrs "solution:O02/v1/b"))))
    (testing "an open one that only equals the record needs a look"
      (is (= :stopped (:severity (health/problem (attrs "solution:O02/v1/c")))))
      (is (nil? (health/problem (attrs "solution:O02/v1/a")))))
    (is (contains? by (str "pr:" standings/agents "#2")))
    (is (not (contains? by (str "pr:" standings/agents "#3"))) "GitHub told of that one itself")
    (is (some #{"/c/agents/submissions/O02/v1/a/candidate.sbean"} files))
    (is (not-any? #(str/includes? % "other.py") files))))

(deftest files-commits-and-classes
  (let [plan   (fn [& tiles] (str "alg x {\n tiles t(rows: 9) {\n " (str/join "\n " (map #(str "tile(" % ");") tiles)) "\n }\n}\n"))
        done   (fn [submission cost pr at text & {:as more}]
                 (merge (solution submission cost :pr pr :sha (str "s" pr) :at at :title "t" :login "me" :parts ["candidate.sbean" "metadata.json"])
                        (@#'race/written submission nil {"candidate.sbean" text}) more))
        {:keys [ours others files]}
        (race/describe (assoc-in engine [:races 0 :checker_family] "ExactTilingSchedule")
                       {:clone "/c/agents" :me "me"
                        :merged   [(done "a-36" 36 1 10 (plan 1 2 3 4 5 6))
                                   (done "b-27" 27 2 20 (plan 1 2 3 4 7 8) :methods ["beam search"] :parts ["candidate.sbean" "notes.md"])
                                   (done "c-26" 26 3 30 (plan 1 9 10 11 12 13))]
                        :branches [(solution "b-27" 27 :branch "submit/b" :sha "s9") (solution "d-25" 25 :branch "submit/d" :sha "s8" :yours? true)]
                        :drafts   [{:path "/c/work/x.sbean" :fingerprint (plans/fingerprint (str "#@case O02-1\n" (str/replace (plan 1 2 3 4 7 8) "alg x" "alg draft")))}
                                   {:path "/c/work/y.sbean" :fingerprint "other"}]}
                       [])
        by     (into {} (map (juxt :resource/id identity)) (concat ours others))
        attrs  #(:attrs (by (str "solution:O02/v1/" %)))
        edges  #(:edges (by (str "solution:O02/v1/" %)))
        file   #(str "file:/c/agents/submissions/O02/v1/" %)]
    (is (= ["first" "reworked" "new plan"] (map (comp :race/step attrs) ["a-36" "b-27" "c-26"])))
    (is (= [10 25 3.7] (map (comp :race/lowered attrs) ["a-36" "b-27" "c-26"])) "the first by the reference")
    (is (every? (edges "b-27") [["found by" "category:method/beam-search"] ["took the record from" "solution:O02/v1/a-36"]
                                ["drafted in" "file:/c/work/x.sbean"] ["merged as" "commit:/c/agents#s2"]
                                ["on branch" "branch:/c/agents#submit/b"] ["explained in" (file "b-27/notes.md")]]))
    (is (not-any? #{"explained in"} (map first (edges "a-36"))) "it has no notes")
    (is (= #{"committed as" "on branch"} (set (filter #{"committed as" "merged as" "on branch"} (map first (edges "d-25"))))))
    (is (every? (:edges (by (str "pr:" standings/agents "#2")))
                [["merged as" "commit:/c/agents#s2"] ["comes from" "branch:/c/agents#submit/b"] ["changes" (file "b-27/notes.md")]]))
    (is (contains? (:edges (by "race:O02/v1")) ["is a" "category:kind/tilings"]))
    (is (= [["one of" "category:kind/orders-and-covers"]] (vec (:edges (by "category:kind/tilings")))))
    (is (= "Tilings" (:race/kind (:attrs (by "case:O02-1/v1"))) (:race/kind (attrs "a-36"))))
    (is (every? (set files) ["/c/work/x.sbean" "/c/agents/submissions/O02/v1/a-36/metadata.json"]))
    (is (not-any? #{"/c/work/y.sbean"} files))))

(deftest a-plan-for-several-cases
  (let [s (fn [id c at] {:id id :case c :at at :fingerprint "f"})]
    (is (= {"b" ["/1"] "a" ["/2" "/3"]}
           (race/drafted [(s "b" "X-2" 2) (s "a" "X-1" 1)]
                         [{:path "/1" :fingerprint "f" :case "X-2"} {:path "/2" :fingerprint "f"}
                          {:path "/3" :fingerprint "f" :case "Y-1"} {:path "/4" :fingerprint "g"}])))))

(deftest commits-that-something-leads-to
  (async done
    (let [dir  (tmp)
          git! (fn [& args] (str/trim (str (cp/execFileSync "git" (clj->js (into ["-C" dir "-c" "user.name=Ann" "-c" "user.email=ann@example.com"
                                                                                  "-c" "commit.gpgsign=false"] args))))))]
      (git! "init" "-q" "-b" "main")
      (doseq [n (range 33)]
        (set! js/process.env.GIT_COMMITTER_DATE (str (+ 1700000000 n) " +0000"))
        (write! (path/join dir (str n ".txt")) "x") (git! "add" "-A") (git! "commit" "-q" "-m" (str n)))
      (js-delete js/process.env "GIT_COMMITTER_DATE")
      (git! "branch" "old" "HEAD~31")
      (store/open! (path/join (tmp) "journal"))
      (store/reconcile! :race [(store/snapshot "solution:a" :solution "a" {} [["merged as" (str "commit:" dir "#" (git! "commit-tree" "-p" "main~32" "-m" "loose" "main~31^{tree}"))]
                                                                              ["merged as" (str "commit:" dir "#" (str/join (repeat 40 "0")))]])])
      (-> (git/scan dir)
          (.then (fn [found]
                   (let [commits (filter #(= :commit (:resource/kind %)) found)
                         by      (into {} (map (juxt (comp :git/subject :attrs) :edges)) commits)]
                     (is (= 34 (count commits)) "all, and the one on no branch that a solution leads to. Not one that isn't here")
                     (is (contains? (by "loose") ["changed" (str "file:" dir "/1.txt")]))
                     (is (contains? (by "0") ["changed" (str "file:" dir "/0.txt")]))
                     (is (by "1") "what the old branch points to")
                     (is (= #{"main" "old"} (set (map :resource/label (filter #(= :branch (:resource/kind %)) found))))))
                   (store/reconcile! :race [])))
          (.catch #(is (nil? %)))
          (.then (fn [] (do (store/close!) (fs/rmSync dir #js {:recursive true})) (done)))))))

(deftest who-is-at-it
  (let [minute 60000 now (* 1000 minute)
        at     (fn [& files] (for [[p ago] (partition 2 files)] [p (- now (* ago minute))]))]
    (is (= {} (race/worked now [] nil)))
    (is (= {:race/worked-at (* 990 minute) :race/worked-in "w/new" :race/busy? true}
           (race/worked now (at "/w/old/A-1.txt" 300 "/w/new/A-1.txt" 5) nil)) "to the ten minutes, or it would change all the time")
    (is (= {:race/worked-at (* 700 minute) :race/worked-in "w/old"} (race/worked now (at "/w/old/A-1.txt" 300) nil)))
    (is (= {:race/busy? true} (race/worked now [] (- now minute))) "a search says so itself")))

(deftest github-has-the-last-word
  (let [dir (tmp) id "issue:x#1"
        s   #(store/snapshot id :issue % {} [])]
    (store/open! (path/join dir "journal"))
    (store/reconcile! :race (store/unclaimed :race [(s "old")]))
    (store/reconcile! :github [(s "new")])
    (is (empty? (store/unclaimed :race [(s "old")])))
    (store/reconcile! :race [])
    (is (= "new" (:resource/label (store/resource id))))
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))

(deftest what-was-merged-costs-what-it-says
  (let [dir  (tmp)
        pull (fn [n state] (store/snapshot (str "pr:x#" n) :pull-request "x"
                                           {:github/repo standings/agents :github/branch "b" :github/state state :github/number n}
                                           [["changes" (str "file:/c/submissions/O02/v1/a" n "-35/candidate.sbean")]]))]
    (store/open! (path/join dir "journal"))
    (store/reconcile! :github [(pull 1 "open") (pull 2 "merged") (pull 3 "closed")])
    (is (= {"solution:O02/v1/a1-35" 35 "solution:O02/v1/a2-35" nil} (update-vals (@#'race/pulls) :cost))
        "a name will do for a claim, not for a record")
    (store/open! (path/join dir "empty"))
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))

(deftest the-same-record-everywhere
  (let [all (for [id ["b" "a"]] (solution id 31 :state "merged" :at 1))]
    (is (= "a" (:submission (get (race/records all) ["O02-1" 1]))))
    (is (= :first (get (race/took all) "solution:O02/v1/a")))))

(deftest notes-alone-are-read-again
  (let [dir  (tmp) at #(path/join dir %)
        read #(first (@#'race/staged [(at "metadata.json")]))]
    (write! (at "metadata.json") (meta-json "O02-1" "a" 31 "baseline"))
    (is (= [nil ["metadata.json"]] ((juxt :methods :parts) (read))))
    (write! (at "notes.md") "- **Method:** beam search\n")
    (is (= [["beam search"] ["metadata.json" "notes.md"]] ((juxt :methods :parts) (read))))
    (@#'race/staged [])
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))

(deftest only-its-own-site-is-opened
  (is (race/url {:attrs {:race/url "https://racetozero.dev/races/O02/"}}))
  (doseq [u [nil "https://racetozero.dev.evil.com/" "file:///etc/passwd"]]
    (is (thrown? js/Error (race/url {:attrs {:race/url u}})))))
