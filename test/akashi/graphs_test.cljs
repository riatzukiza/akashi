(ns akashi.graphs-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.graphs :as graphs]
            [akashi.main.graphs :as store]
            [akashi.patch :as patch]
            [akashi.projection :as projection]
            [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]))

(def ^:private now 100000000)

(defn- seen [id kind attrs & edges]
  {:event/at now :event/type :resource/observed
   :event/data {:resource/id id :resource/kind kind :resource/label id :attrs attrs :edges (set edges)}})

(def ^:private db
  (projection/replay
   projection/empty-db
   [(seen "dir" :directory {})
    (seen "sub" :directory {} ["in" "dir"])
    (seen "a.clj" :file {:file/size 10 :file/modified now} ["in" "sub"])
    (seen "b.txt" :file {:file/size 9000 :file/modified 0} ["in" "dir"])
    (seen "x" :namespace {} ["requires" "y"])
    (seen "y" :namespace {} ["requires" "z"])
    (seen "z" :namespace {} ["requires" "x"])
    (seen "w" :namespace {} ["uses macros from" "x"])
    {:event/type :knowledge/tagged :event/data {:resource/id "b.txt" :tag "Keep"}}]))

(defn- nodes [query & [selected]] (:nodes (graphs/ask db query {:selected selected :now now})))

(deftest asking
  (testing "plain words are not a pattern"
    (is (= #{"a.clj"} (nodes "A.CLJ")))
    (is (= #{} (nodes "a?clj")))
    (is (= #{"b.txt"} (nodes "keep"))))
  (is (= #{"b.txt"} (nodes "[?node :file/size ?s] [(> ?s 100)]")))
  (is (= #{"a.clj"} (nodes "(recent ?node :file/modified 1)")))
  (is (= #{"a.clj"} (nodes "[?node :resource/kind :file] (not (has ?node :resource/label \"txt$\"))")))
  (is (= #{"sub" "a.clj" "b.txt"} (nodes "(inside ?node ?selected)" "dir")))
  (testing "all the way, also in circles"
    (is (= #{"x" "y" "z"} (nodes "(needs ?selected ?node)" "w")))
    (is (= #{"w" "x" "y" "z"} (nodes "(needed-by ?selected ?node)" "x"))))
  (testing "links"
    (let [found (graphs/ask db "(link ?edge ?from \"requires\" ?to)" {})]
      (is (nil? (:nodes found)))
      (is (= #{(projection/edge-id :observed "x" "requires" "y")
               (projection/edge-id :observed "y" "requires" "z")
               (projection/edge-id :observed "z" "requires" "x")}
             (:edges found)))))
  (testing "nothing to ask"
    (is (nil? (graphs/ask db "  " {})))
    (is (nil? (nodes "(near ?selected ?node)")))
    (is (nil? (nodes "(near ?selected ?node)" "never seen")))))

(deftest mistakes-are-explained
  (doseq [[query message] {"[?x :file/size]"               #"\?node"
                           "[?node :file/size"             #"can't be read"
                           "[?node :file/size]] [1]"       #"bracket too many"
                           "[?node :file/size] [(> ?q 1)]" #"\?q"
                           "(nonsense ?node)"              #"nonsense"}]
    (is (thrown-with-msg? js/Error message (graphs/ask db query {})) query)))

(deftest of-one-class
  (let [db    (d/db-with (d/empty-db {:resource/id {:db/unique :db.unique/identity}})
                         [{:resource/id "case:a" :race/kind "Row orders" :race/topic "Graphs"} {:resource/id "case:b" :race/kind "Tilings"}
                          {:resource/id "solution:a" :race/kind "Row orders" :race/methods ["annealing" "beam search"]}])
        found #(:nodes (graphs/ask db (str "(of-class ?node \"" % "\")") {}))]
    (is (= #{"case:a" "solution:a"} (found "Row orders")))
    (is (= #{"case:a"} (found "Graphs")))
    (is (= #{"solution:a"} (found "beam search")))))

(deftest what-a-pull-request-holds-up
  (let [pull  (fn [id repo branch base waits] {:resource/id id :github/repo repo :github/branch branch :github/base base :github/waits-for waits :github/yours? true})
        db    (d/db-with (d/empty-db {:resource/id {:db/unique :db.unique/identity}})
                         [(pull "a" "o/n" "a" "main" "a reviewer") (pull "b" "o/n" "b" "a" "another pull request") (pull "c" "o/n" "c" "b" "another pull request")
                          (pull "d" "o/n" "d" "main" "a required check") (pull "x" "x/y" "x" "b" "another pull request") (pull "e" "o/n" "e" "main" "nobody")])
        query (fn [label] (some (fn [[l _ q]] (when (= label l) q)) graphs/examples))
        found (fn [label & [id]] (:nodes (graphs/ask db (query label) {:selected id})))]
    (is (= #{"b" "c"} (found "Open pull requests that the selected one holds up" "a")) "not the one in another repository")
    (is (= #{"c"} (found "Open pull requests that the selected one holds up" "b")))
    (is (= #{} (found "Open pull requests that the selected one holds up" "d")))
    (is (= #{"d"} (found "Your open pull requests that wait for you")))
    (is (= #{"e"} (found "Open pull requests that can be merged")))))

(defn- asked [events]
  (let [db (projection/replay projection/empty-db events)]
    (fn [query & [selected]] (:nodes (graphs/ask db query {:selected selected :now now})))))

(deftest close-to-something
  (let [found (asked [(seen "me" :person {})
                      (seen "github" :github-repo {})
                      (seen "clone" :repo {})
                      (seen "code" :file {})
                      (seen "pr1" :pull-request {} ["written by" "me"] ["in" "github"] ["changes" "code"] ["changes" "stub"])
                      (seen "pr2" :pull-request {} ["written by" "me"] ["changes" "code"])
                      (seen "pr3" :pull-request {} ["written by" "me"] ["changes" "stub"])
                      (seen "pr4" :pull-request {} ["written by" "me"] ["in" "github"])
                      (seen "old" :commit {} ["changed" "code"])
                      (seen "thread" :thread {} ["on" "pr1"] ["about" "code"])
                      (seen "branch" :branch {} ["branch of" "clone"] ["points to" "old"])
                      (seen "other" :branch {} ["branch of" "clone"])])]
    (is (= #{"pr1" "me" "github" "code" "stub" "thread" "pr2" "pr3"} (found "(close ?selected ?node)" "pr1"))
        "not pr4, by way of who wrote it, nor all that ever changed the code")
    (is (= #{"code" "old" "pr1" "pr2" "thread" "me" "github" "stub" "branch"} (found "(close ?selected ?node)" "code"))
        "a file's own history is")
    (is (= #{"branch" "clone" "old" "code"} (found "(close ?selected ?node)" "branch")))
    (testing "what is linked to everything has only its own links"
      (is (= #{"me" "pr1" "pr2" "pr3" "pr4"} (found "(close ?selected ?node)" "me"))))
    (testing "together with other clauses, whichever comes first"
      (is (= #{"pr1" "pr2" "pr3"}
             (found "(close ?selected ?node) [?node :resource/kind :pull-request]" "pr1")
             (found "[?node :resource/kind :pull-request] (close ?selected ?node)" "pr1")))
      (is (= #{"pr1" "code"} (found "[?x :resource/kind :thread] (near ?x ?node) (close ?x ?node)"))))
    (is (= #{"code" "stub" "thread"} (found "(near ?selected ?node) (plain ?node)" "pr1")))))

(deftest finished-branches
  (let [branch (fn [id tip] (seen id :branch {:git/branch id} ["points to" tip]))
        pull   (fn [id state from end] (seen id :pull-request {:github/state state} ["comes from" from] ["ends at" end]))
        found  (asked [(branch "done" "c1")    (pull "pr1" "merged" "done" "c1")
                       (branch "went on" "c3") (pull "pr2" "merged" "went on" "c2")
                       (branch "open" "c4")    (pull "pr3" "open" "open" "c4")
                       (branch "closed" "c5")  (pull "pr4" "closed" "closed" "c5")
                       (branch "never sent" "c6")
                       ;; its last commit was merged, but by way of another branch
                       (branch "on top" "c1")  (pull "pr5" "merged" "on top" "c0")
                       (branch "again" "c8")   (pull "pr6" "closed" "again" "c7") (pull "pr7" "merged" "again" "c8")
                       (pull "pr8" "merged" "not here" "c9")])]
    (is (= #{"done" "again"} (found "(finished ?node)")))))

(deftest helper-processes
  (let [process (fn [id exe & [parent]] (apply seen id :process (if exe {:process/exe exe} {}) (when parent [["child of" parent]])))
        found   (asked [(process "browser" "/bin/browser" "shell") (process "tab" "/bin/browser" "browser")
                        (process "frame" "/bin/browser" "tab") (process "editor" "/bin/editor" "shell")
                        (process "shell" "/bin/sh") (process "kernel" nil) (process "worker" nil "kernel")])]
    (is (= #{"tab" "frame"} (found "(helper ?node)")))))

(deftest the-same-work-elsewhere
  (let [on    (fn [id kind repo branch] (seen id kind {:github/repo repo :github/branch branch}))
        found (asked [(on "a1" :pull-request "a" "fix/it") (on "b1" :pull-request "b" "fix/it") (on "b2" :pull-request "b" "fix/it")
                      (on "run" :run "c" "fix/it")
                      (on "a3" :pull-request "a" "add/one") (on "a4" :pull-request "a" "add/one")
                      (on "a5" :pull-request "a" "staging") (on "b5" :pull-request "b" "staging")])]
    (is (= #{"b1" "b2"} (found "(same-work ?selected ?node)" "a1")))
    (is (= #{} (found "(same-work ?selected ?node)" "a3") (found "(same-work ?selected ?node)" "a5")))
    (is (= #{"a1" "b1" "b2"} (found "(same-work ?node ?other)")))))

(deftest every-example-works
  (doseq [[label _ query] graphs/examples]
    (is (some? (graphs/ask db query {:selected "x" :now now})) label)))

(deftest rules-together
  (let [rule (fn [does nodes edges & [color]]
               {:does does :color color :found {:nodes nodes :edges edges}})
        node? (graphs/shown? [(rule :only #{1 2 3} nil) (rule :only #{2 3 4} nil) (rule :hide #{3} nil)] :nodes)]
    (is (= [2] (filter node? (range 6))) "each narrows down what is left")
    (is (every? (graphs/shown? [(rule :only #{1} nil)] :edges) (range 3)) "links were not asked about")
    (is (= {:light nil :colors {1 "b" 2 "a" 7 "b"}}
           (graphs/marks [(rule :color #{1 2} nil "a") (rule :color #{1} #{7} "b")])))
    (is (= {:nodes #{1 2} :edges #{5}}
           (:light (graphs/marks [(rule :light #{1} #{5}) (rule :light #{2} nil)]))))))

(deftest only-what-has-to-do-with-the-selection
  (let [found  {:nodes #{"b" "c"} :edges nil}
        answer (fn [does query found] (graphs/answer {:id 1 :does does :query query :on? true} found "a"))
        about  (answer :only "(same-work ?selected ?node)" found)]
    (is (= {:nodes #{"a" "b" "c"} :edges nil} (:found about)) "what you clicked stays")
    (is (= #{"a" "b" "c"} (:nodes (:light (graphs/marks [about])))) "and nothing of it fades")
    (is (= #{"b"} (:nodes (:light (graphs/marks [about (answer :light "b" {:nodes #{"b"}})])))) "unless there is a spotlight")
    (is (= [{:does :only :found found} {:does :light :found found} {:does :hide :found found}]
           [(answer :only "[?node :git/head]" found) (answer :light "(near ?selected ?node)" found)
            (answer :hide "(near ?selected ?node)" found)]))
    (is (nil? (:nodes (:found (answer :only "(link ?edge ?selected ?rel ?to)" {:nodes nil :edges #{1}}))))
        "links only: every node stays")))

(deftest views-are-saved
  (let [dir  (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
        file (path/join dir "graphs.edn")
        all  (-> [(graphs/blank 1)] (graphs/change 1 graphs/add-rule {:does :hide :query "a \"b\""}) (graphs/change 1 assoc :layout :force) (graphs/add 1))]
    (is (nil? (store/load! file graphs/valid?)))
    (store/save! file all)
    (is (= all (store/load! file graphs/valid?)))
    (is (= [1 2] (map :id all)))
    (is (= [:force :force] (map :layout all)))
    (is (= graphs/most (count (nth (iterate #(graphs/add % 1) all) 20))))
    (fs/writeFileSync file "[{:id 1}]")
    (is (nil? (store/load! file graphs/valid?)))
    (is (= "[{:id 1}]" (str (fs/readFileSync (str file ".damaged")))) "set aside")
    (testing "one that can't be read may be fine, so it stays"
      (let [file (path/join dir "other.edn")]
        (fs/mkdirSync file)
        (is (thrown-with-msg? js/Error #"EISDIR" (store/load! file graphs/valid?)))
        (is (fs/existsSync file))))
    (fs/rmSync dir #js {:recursive true})))

(deftest only-the-very-symbol-is-a-mention
  (is (graphs/mentions? "(near ?selected ?node)" '?selected))
  (is (graphs/mentions? "(not [(= ?x ?selected)])" '?selected))
  (is (not (graphs/mentions? "(near ?selected-file ?node)" '?selected)))
  (is (not (graphs/mentions? "(has ?node :file/path \"?selected\")" '?selected)))
  (is (not (graphs/mentions? "what about ?selected" '?selected)) "plain words")
  (is (not (graphs/mentions? "(near ?selected" '?selected)) "unreadable"))

(deftest narrowing-in-steps
  (let [node (fn [id kind] [id {:id id :kind kind}])
        edge (fn [a b] [(str a ">" b) {:from a :to b}])
        was  {:nodes (into {} [(node "a" :file) (node "b" :file) (node "c" :page) (node "d" :file)])
              :edges (into {} [(edge "a" "b") (edge "a" "c") (edge "b" "d")])}
        by   {:hidden #{:page} :found [{:does :hide :found {:nodes #{"d"}}}]}
        left (graphs/narrow was by)]
    (is (= [#{"a" "b"} #{"a>b"}] [(set (keys (:nodes left))) (set (keys (:edges left)))]))
    (doseq [[what now] {"comes"         (-> was (update :nodes conj (node "e" :file)) (update :edges conj (edge "e" "a") (edge "e" "c")))
                        "goes"          (-> was (update :nodes dissoc "b") (update :edges dissoc "a>b" "b>d"))
                        "hidden comes"  (update was :nodes conj (node "e" :page))
                        "another label" (assoc-in was [:nodes "a" :label] "x")
                        "another kind"  (assoc-in was [:nodes "c" :kind] :file)
                        "the same"      was}
            :let [step (graphs/narrow now by was left)]]
      (testing what
        (is (= (graphs/narrow now by) step))
        (doseq [k [:nodes :edges]]
          (is (every? (set (patch/changed-keys (k left) (k step)))
                      (remove #(= (get (k left) %) (get (k step) %)) (into (set (keys (k left))) (keys (k step)))))))))))
