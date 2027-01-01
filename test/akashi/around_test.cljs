(ns akashi.around-test
  (:require [akashi.renderer.around :as around]
            [cljs.test :refer [deftest is]]))

(defn- some-of [prefix n] (mapv #(hash-map :id (str prefix %)) (range n)))

(deftest each-document-once
  (let [{:keys [left right both elsewhere]}
        (around/gather {:id  "me"
                        :in  [{:id "a"} {:id "b"} {:id "issue:o/n#1"}]
                        :out [{:id "b" :state :file} {:id "c" :state :file} {:id "c" :state :file :part "x"} {:id "me" :state :file}
                              {:state :here} {:id "pr:o/n#1" :state :remote} {:state :web :url "u"} {:state :web :url "u"} {:state :web :url "v"}]})]
    (is (= [["a"] ["b" "pr:o/n#1" "c"] #{"b" "pr:o/n#1"} 2] [(map :id left) (map :id right) both elsewhere]))))

(deftest nothing-is-drawn-over-anything-else
  (doseq [[l r] [[0 0] [1 0] [0 1] [3 5] [11 68] [0 400] [400 90] [40 2]]
          [w h]   [[around/least 200] [1200 600] [2000 1300]]]
    (let [all {:left (some-of "l" l) :right (some-of "r" r)}
          {:keys [height mid centre spots]} (around/place all w h)
          boxes (for [[id {:keys [x y width side]}] spots
                      :let [x0 (case side :left (- x width) :right x)]]
                  [id x0 (- y 11) (+ x0 width) (+ y 11)])
          boxes (conj boxes ["me" (- mid 120) (- centre 14) (+ mid 120) (+ centre 14)])]
      (is (= (+ l r) (count spots)))
      (is (every? (fn [[_ _ top _ bottom]] (<= 0 top bottom height)) boxes) (str [l r w h]))
      (is (every? (fn [[_ x0 _ x1 _]] (<= 0 x0 x1 w)) boxes) (str [l r w h]))
      (is (empty? (for [[a ax0 ay0 ax1 ay1] boxes [c cx0 cy0 cx1 cy1] boxes
                        :when (and (neg? (compare a c)) (< ax0 cx1) (< cx0 ax1) (< ay0 cy1) (< cy0 ay1))]
                    [a c])) (str [l r w h])))))
