(ns akashi.layout-test
  (:require [akashi.renderer.layout :as layout]
            [cljs.test :refer [deftest is testing]]))

(defn- scene [nodes edges]
  {:nodes (into {} (for [[id kind] nodes] [id {:id id :kind kind}]))
   :edges (into {} (for [[from rel to origin :as e] edges]
                     [(str e) {:from from :rel rel :to to :origin (or origin :observed)}]))})

(deftest what-belongs-to-what
  (testing "a chain of commits shares the branch's area"
    (is (= {"b" "r" "c1" "b" "c2" "b" "c3" "b"}
           (layout/parents (scene {"r" :repo "b" :branch "c1" :commit "c2" :commit "c3" :commit}
                                  [["b" "branch of" "r"] ["b" "points to" "c1"]
                                   ["c1" "child of" "c2"] ["c2" "child of" "c3"]])))))
  (testing "packages needed by packages stay with the project"
    (is (= {"a" "p" "b" "p"}
           (layout/parents (scene {"p" :project "a" :package "b" :package}
                                  [["p" "depends on" "a"] ["a" "depends on" "b"]])))))
  (testing "linked things without a home share one"
    (is (= {"x" [:group "x"] "y" [:group "x"]}
           (layout/parents (scene {"x" :namespace "y" :namespace "z" :namespace}
                                  [["x" "requires" "y"] ["y" "requires" "x"]])))))
  (testing "circles are broken"
    (is (= 1 (count (layout/parents (scene {"a" :process "b" :process}
                                           [["a" "child of" "b"] ["b" "child of" "a"]]))))))
  (testing "your own connections don't move anything"
    (is (= {} (layout/parents (scene {"a" :file "d" :directory} [["a" "in" "d" :user]]))))))

(deftest nothing-overlaps
  (let [dirs  (for [d (range 6)] [(str "d" d) :directory])
        files (for [d (range 6) f (range (* 7 d))] [(str "d" d "/" f) :file])
        s     (scene (into {} (concat dirs files))
                     (concat (for [d (range 1 6)] [(str "d" d) "in" (str "d" (quot d 2))])
                             (for [[id] files] [id "in" (subs id 0 2)])))
        size  {:directory 7 :file 4}
        {:keys [places]} (layout/arrange s size)
        ps    (vec (vals places))]
    (is (= (set (keys (:nodes s))) (set (keys places))))
    (is (every? true?
                (for [i (range (count ps)) j (range i)
                      :let [a (ps i) b (ps j)]]
                  (> (js/Math.hypot (- (:x a) (:x b)) (- (:y a) (:y b)))
                     (+ (:size a) (:size b))))))
    (is (= places (:places (layout/arrange s size))) "the same scene looks the same")
    (let [{:keys [span areas]} (layout/arrange s size)
          more  (-> s
                    (assoc-in [:nodes "new"] {:id "new" :kind :file})
                    (assoc-in [:edges "new"] {:from "new" :rel "in" :to "d3" :origin :observed}))
          after (:places (layout/arrange more size areas))
          moved (for [[id a] places :let [b (after id)]]
                  (js/Math.hypot (- (:x a) (:x b)) (- (:y a) (:y b))))]
      (is (contains? after "new"))
      (is (< (/ (reduce + moved) (count moved)) (* 0.05 span)) "an arrival barely moves the rest"))
    (is (= {} (:places (layout/arrange (scene {} []) size))))))
