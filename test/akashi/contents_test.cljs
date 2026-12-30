(ns akashi.contents-test
  (:require [akashi.contents :as contents]
            [akashi.projection :as projection]
            [cljs.test :refer [deftest is testing]]))

(defn- graph [& resources]
  (projection/replay
   projection/empty-db
   (map-indexed (fn [n [id kind label edges attrs]]
                  {:event/seq n :event/at 1 :event/source :i3 :event/type :resource/observed
                   :event/data {:resource/id id :resource/kind kind :resource/label label
                                :attrs (or attrs {}) :edges (or edges #{})}})
                resources)))

(def ^:private db
  (graph ["desktop:1" :desktop "1" #{} {:desktop/output "eDP-1" :desktop/visible? true
                                        :desktop/layout {:layout "tabbed" :shares [50 50] :parts ["w1" "w2"]}}]
         ["desktop:10" :desktop "10"]
         ["desktop:2" :desktop "2"]
         ["w1" :window "Terminal" #{["in" "desktop:1"] ["window of" "p1"]}]
         ["w2" :window "Editor" #{["in" "desktop:1"] ["window of" "p4"]}]
         ["w3" :window "Editor 2" #{["in" "desktop:2"] ["window of" "p4"]} {:window/floating? true}]
         ["w4" :window "Loose" #{["in" "desktop:10"]}]
         ["p1" :process "term"]
         ["p2" :process "bash" #{["child of" "p1"] ["working in" "file:/code/app/src"]}]
         ["p3" :process "node" #{["child of" "p2"] ["working in" "file:/code/app/src"]}]
         ["p3b" :process "node" #{["child of" "p3"]}]
         ["p4" :process "editor" #{["child of" "p3"]}]
         ["p5" :process "helper" #{["child of" "p4"] ["child of" "p5"]}]
         ["file:/code/app/src" :directory "src"]
         ["file:/code/app" :directory "app"]
         ["repo:app" :repo "app" #{["located at" "file:/code/app"]} {:git/head "main"}]))

(deftest what-runs-in-a-window
  (let [{:keys [processes links shared]} (contents/of-window db "w1")]
    (is (= [["term" 0 1] ["bash" 1 1] ["node" 2 2]] (map (juxt :label :depth :count) processes))
        "the same name counts, and what has windows of its own is not part of it")
    (is (= [["opened" "Editor"] ["opened" "Editor 2"] ["working in" "app"] ["working in" "src"]]
           (map (juxt :rel :label) links))
        "each once, although two processes work there")
    (is (= [nil "p1" "p2"] (map :parent processes)))
    (is (= [["p3"] ["p3"] ["p2" "p3"] ["p2" "p3"]] (map :from links)))
    (is (= "main" (:note (nth links 2))))
    (is (= 0 shared)))
  (is (= ["editor" "helper"] (map :label (:processes (contents/of-window db "w2")))) "a circle ends")
  (is (= 1 (:shared (contents/of-window db "w2"))))
  (is (= {:processes [] :links [] :shared 0} (contents/of-window db "w4")))
  (is (nil? (contents/of-window db "w9"))))

(deftest workspaces-as-the-graph-has-them
  (let [[one two ten] (contents/workspaces db)]
    (is (= ["1" "2" "10"] (map :name [one two ten])))
    (is (true? (:visible? one)))
    (is (= ["tabbed" ["Terminal" "Editor"]] [(get-in one [:tiled :layout]) (map :title (get-in one [:tiled :parts]))]))
    (is (= [nil ["Editor 2"]] [(:tiled two) (map :title (:floating two))]))
    (is (= "Loose" (get-in ten [:tiled :title])) "from before layouts were recorded")))

(deftest every-window-is-there-once-halfway-through-a-change
  (let [layout {:desktop/layout {:layout "splith" :shares [50 50] :parts ["w1" "w2"]}}
        [one]  (contents/workspaces (graph ["desktop:1" :desktop "1" #{} layout]
                                           ["w1" :window "Tiled again" #{["in" "desktop:1"]} {:window/floating? true}]
                                           ["w2" :window "Tiled" #{["in" "desktop:1"]}]
                                           ["w3" :window "Just let go" #{["in" "desktop:1"]}]))]
    (is (= ["Tiled again" "Tiled"] (map :title (get-in one [:tiled :parts]))))
    (is (= ["Just let go"] (map :title (:floating one))))))

(deftest what-to-light-up-for-a-window
  (let [{:keys [nodes edges]} (contents/around db ["w1"])]
    (is (= #{"w1" "p1" "p2" "p3" "p3b" "w2" "w3" "file:/code/app/src" "repo:app" ; known of it
             "desktop:1" "desktop:2" "p4" "file:/code/app"}                      ; and next to that
           nodes))
    (is (not (nodes "p5")) "two steps away")
    (is (= 13 (count edges))))
  (is (= #{"w4" "desktop:10"} (:nodes (contents/around db ["w4"]))))
  (testing "and how far to look"
    (is (= 9 (count (contents/within db ["w1"] 0))))
    (is (= (:nodes (contents/around db ["w1"])) (contents/within db ["w1"] 1)))
    (is (= #{"p5"} (reduce disj (contents/within db ["w1"] 2) (contents/within db ["w1"] 1))))
    (is (= (contents/within db ["w1"] 2) (contents/within db ["w1"] 9)) "never what is not linked at all")
    (is (nil? (contents/within db ["w9"] 2))))
  (is (nil? (contents/around db ["w9"])))
  (is (= (into (:nodes (contents/around db ["w1"])) (:nodes (contents/around db ["w4"])))
         (:nodes (contents/around db ["w1" "w4" "w9"]))) "or for several at once"))

(deftest what-you-connect-inside-a-window
  (let [db (graph ["w1" :window "Terminal" #{["window of" "p1"] ["about" "p2"]}]
                  ["p1" :process "term" #{["talks to" "p2"]}]
                  ["p2" :process "bash" #{["child of" "p1"]}])
        {:keys [processes links]} (contents/of-window db "w1")]
    (is (= ["term" "bash"] (map :label processes)))
    (is (empty? links) "is not listed a second time")))

(deftest what-is-gone-brings-nothing-together
  (let [db (graph ["w1" :window "Terminal" #{["window of" "p1"]}]
                  ["p1" :process "term" #{["reads" "gone"]}]
                  ["other" :process "other" #{["reads" "gone"]}])]
    (is (= #{"w1" "p1"} (contents/within db ["w1"] 5)))))
