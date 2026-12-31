(ns akashi.inspectors-test
  (:require [akashi.graphs :as graphs]
            [akashi.inspectors :as inspectors]
            [cljs.test :refer [deftest is]]))

(deftest panels-have-names-both-ways
  (is (= [:inspector :inspector-2] (map inspectors/panel [1 2])))
  (is (= [1 2 12 nil nil] (map inspectors/panel->id [:inspector :inspector-2 :inspector-12 :graph-1 :sidebar]))))

(deftest any-view-to-any-inspector
  (let [known (map first (inspectors/sources [(graphs/blank 1) (graphs/blank 2)]))
        all   (-> inspectors/initial (inspectors/add :graph-1) (inspectors/add :graph-2))
        to    #(inspectors/receivers %1 %2 %3)]
    (is (inspectors/valid? all))
    (is (= [1 2] (to all #{} :graph-1)) "a view sends to several")
    (is (= [1 3] (to all #{} :graph-2)))
    (is (= [2] (to all #{1} :graph-1)) "but not to one that is held")
    (is (= [1] (to all #{1} :inspector)) "where you follow a link in it all the same")
    (is (= [1 2 3] (to all #{} nil)))
    (let [tied (inspectors/tie all 2 :graph-2 true known)]
      (is (= [1 2 3] (to tied #{} :graph-2)) "an inspector takes from several")
      (is (= [1 3] (to (inspectors/tie tied 2 :graph-2 false known) #{} :graph-2))))
    (let [less (inspectors/tie all 1 :graph-1 false known)]
      (is (= [2] (to less #{} :graph-1)))
      (is (= [1 3] (to less #{} :graph-2)) "the others stay")
      (is (inspectors/valid? less)))
    (is (= [1 2] (to (inspectors/tie-like all :graph-3 :graph-1) #{} :graph-3)))
    (is (= [1] (to (inspectors/untie all :graph-2) #{} :graph-2)))))
