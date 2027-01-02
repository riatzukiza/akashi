(ns akashi.force-test
  (:require [akashi.renderer.force :as force]
            [akashi.renderer.layout :as layout]
            [cljs.test :refer [deftest is testing]]))

(def ^:private size {:file 4 :person 6})

(defn- scene [ids links]
  {:nodes (into {} (for [id ids] [id {:id id :kind :file}]))
   :edges (into {} (for [[from to rel] links] [(str from ">" to) {:from from :to to :rel (or rel "links to")}]))})

(defn- settle [scene & [before alpha]]
  (let [run (force/start scene (:places (layout/arrange scene size)) before #{"written by"} (or alpha 1))]
    (while (not (force/done? run)) (force/step! run 50))
    (force/places run)))

(defn- apart [places a b]
  (let [p (places a) q (places b)] (js/Math.hypot (- (:x p) (:x q)) (- (:y p) (:y q)))))

(def ^:private two-rings
  (let [ring (fn [k] (for [i (range 8)] [(str k i) (str k (mod (inc i) 8))]))]
    (scene (for [k ["a" "b"], i (range 8)] (str k i)) (concat (ring "a") (ring "b") [["a0" "b0"]]))))

(deftest links-pull
  (let [places (settle two-rings)
        ids    (vec (sort (keys places)))
        mean   (fn [xs] (/ (reduce + xs) (count xs)))
        pairs  (for [i (range 16), j (range i)] [(ids i) (ids j)])
        same?  (fn [[a b]] (= (first a) (first b)))]
    (is (= (set ids) (set (keys (:nodes two-rings)))))
    (is (every? #(and (js/isFinite (:x %)) (js/isFinite (:y %)) (= 4 (:size %))) (vals places)))
    (is (< (* 1.5 (mean (map #(apply apart places %) (filter same? pairs))))
           (mean (map #(apply apart places %) (remove same? pairs))))
        "what is linked ends up together")
    (is (every? #(< 7 (apply apart places %)) pairs) "and hardly anything overlaps")
    (is (= places (settle two-rings)) "the same each time")
    (is (= places (settle (update two-rings :nodes #(into {} (reverse %))))) "in whatever order it came")))

(deftest links-that-are-not-drawn-hardly-pull
  (let [far (fn [rel] (apart (settle (scene ["a" "b" "c" "d"] [["a" "b" rel]])) "a" "b"))]
    (is (< (far "links to") (far "written by")))))

(deftest what-you-know-stays-about-where-it-was
  (let [before (settle two-rings)
        more   (-> two-rings
                   (assoc-in [:nodes "new"] {:id "new" :kind :file})
                   (assoc-in [:edges "a3>new"] {:from "a3" :to "new" :rel "links to"}))
        after  (settle more before 0.2)
        moved  (fn [id] (js/Math.hypot (- (:x (before id)) (:x (after id))) (- (:y (before id)) (:y (after id)))))]
    (is (< (reduce max (map moved (keys before))) 30))
    (is (< (apart after "a3" "new") 50))))

(deftest what-makes-a-difference
  (is (force/same-pull? two-rings (assoc-in two-rings [:nodes "a0" :label] "Renamed")))
  (is (not (force/same-pull? two-rings (update two-rings :nodes dissoc "a0"))))
  (is (not (force/same-pull? two-rings (update two-rings :edges dissoc "a0>b0"))))
  (is (not (force/same-pull? two-rings (assoc-in two-rings [:edges "a0>b0" :to] "b1")))))

(deftest there-is-a-limit
  (is (not (force/too-much? {:nodes (zipmap (range force/most) (range))})))
  (is (force/too-much? {:nodes (zipmap (range (inc force/most)) (range))})))

(deftest nothing-and-one
  (is (= {} (settle (scene [] []))))
  (is (= ["a"] (keys (settle (scene ["a"] [["a" "a"]]))))))
