(ns akashi.zoom-test
  (:require [akashi.renderer.zoom :as zoom]
            [cljs.test :refer [deftest is testing]]))

(defn- win [id & [share]] (cond-> {:id id :title id} share (assoc :share share)))

(def ^:private all
  [{:name "1" :floating [(win "f1") (win "f2")]
    :tiled {:layout "splith"
            :parts [(win "a" 20) {:layout "tabbed" :share 30 :parts [(win "b") (win "c") (win "d")]}
                    {:layout "splitv" :share 50 :parts [(win "e" 70) (win "f" 30)]}]}}
   {:name "2" :floating [] :tiled (win "g")}
   {:name "3" :floating [] :tiled nil}
   {:name "4" :floating [(win "h")] :tiled nil}
   {:name "5" :floating [] :tiled {:layout "stacked" :shares [50 50] :parts [(win "i") (win "j")]}}])

(def ^:private sizes [[320 200] [460 760] [1000 700] [2540 1490] [300 1400] [1600 260]])

(defn- within? [{:keys [x y w h]} width height]
  (and (<= -0.01 x) (<= -0.01 y) (<= 0 w) (<= 0 h) (<= (+ x w) (+ width 0.01)) (<= (+ y h) (+ height 0.01))))

(defn- apart? [a b]
  (or (<= (+ (:x a) (:w a)) (+ 0.01 (:x b))) (<= (+ (:x b) (:w b)) (+ 0.01 (:x a)))
      (<= (+ (:y a) (:h a)) (+ 0.01 (:y b))) (<= (+ (:y b) (:h b)) (+ 0.01 (:y a)))))

(defn- all-apart? [rects]
  (every? true? (for [[i a] (map-indexed vector rects) b (drop (inc i) rects)] (apart? a b))))

(deftest everything-is-in-view-and-nothing-overlaps
  (doseq [[w h] sizes
          focus (concat [nil] (map (comp vector :name) all))
          n     (range 1 6)
          :let [some-of (vec (take n all)) focus (zoom/closest some-of focus)]]
    (testing (str w "x" h " " focus " of " n)
      (let [placed (zoom/arrange some-of focus {:w w :h h})]
        (is (= (map :name some-of) (map :name placed)))
        (is (every? #(within? (:rect %) w h) placed))
        (is (all-apart? (map :rect placed)))
        (doseq [{:keys [rect placed]} placed
                :let [windows (filter :window placed)]]
          (is (every? #(within? (:rect %) (:w rect) (- (:h rect) zoom/head)) placed))
          (is (all-apart? (map :rect windows))))))))

(deftest zooming-in-gives-more-room
  (let [size {:w 1000 :h 700}
        area (fn [focus id]
               (some (fn [p] (when (= id (:id (:window p))) (* (:w (:rect p)) (:h (:rect p)))))
                     (mapcat :placed (zoom/arrange all focus size))))]
    (is (< (area nil "a") (area ["1"] "a") (area ["1" "a"] "a")))
    (is (every? :away? (remove #(#{"a"} (:id (:window %))) (:placed (first (zoom/arrange all ["1" "a"] size))))))
    (is (= 12 (count (keep :window (mapcat :placed (zoom/arrange all nil size))))) "every window has a place")))

(deftest what-is-gone-is-zoomed-out-of
  (is (= ["1" "a"] (zoom/closest all ["1" "a"])))
  (is (= ["1"] (zoom/closest all ["1" "g"])))
  (is (nil? (zoom/closest all ["9" "a"])))
  (is (nil? (zoom/closest all nil))))

(deftest lines-that-fit
  (is (= {:line 32 :rows 7 :cols 1 :processes 4 :links 3 :more 0} (zoom/fit {:w 310 :h 270} 4 3)))
  (is (= {:line 18 :rows 5 :cols 1 :processes 2 :links 2 :more 26} (zoom/fit {:w 160 :h 120} 20 10)))
  (is (= {:line 18 :rows 5 :cols 1 :processes 3 :links 1 :more 17} (zoom/fit {:w 160 :h 120} 20 1)))
  (doseq [w [40 100 170 400 1900] h (range 0 300 13) p (range 0 14 2) l (range 0 14 3)]
    (let [{:keys [line rows cols processes links more]} (zoom/fit {:w w :h h} p l)]
      (is (= (+ p l) (+ processes links more)))
      (is (or (zero? rows) (<= (+ (* rows line) line 8) h)))
      (is (or (zero? rows) (<= (+ processes links (if (pos? more) 1 0)) (* rows cols)))))))

(deftest a-window-up-close-fits
  (doseq [[w h] [[300 150] [900 600] [2400 1300]] p [0 1 5 60] l [0 1 7 40]]
    (let [ids      (map #(str "p" %) (range p))
          contents {:processes (map-indexed (fn [i id] {:id id :depth (min i 12) :parent (when (pos? i) (str "p" (dec i)))}) ids)
                    :links     (map (fn [i] {:id (str "l" i) :from (take 2 (drop i ids))}) (range l))}
          {:keys [nodes edges more]} (zoom/diagram {:w w :h h} contents)]
      (testing (str w "x" h " " p " " l)
        (is (every? #(within? % w h) nodes))
        (is (all-apart? nodes))
        (is (= (+ p l) (+ more (count nodes))))
        (is (every? #(within? {:x (first %) :y (second %) :w 0 :h 0} w h) (mapcat (juxt :from :to) edges)))))))
