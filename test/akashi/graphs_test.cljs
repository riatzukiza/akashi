(ns akashi.graphs-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.graphs :as graphs]
            [akashi.main.graphs :as store]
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

(deftest views-are-saved
  (let [dir  (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
        file (path/join dir "graphs.edn")
        all  (-> [(graphs/blank 1)] (graphs/change 1 graphs/add-rule {:does :hide :query "a \"b\""}) (graphs/add 1))]
    (is (nil? (store/load! file graphs/valid?)))
    (store/save! file all)
    (is (= all (store/load! file graphs/valid?)))
    (is (= [1 2] (map :id all)))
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
