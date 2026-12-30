(ns akashi.zoom-test
  (:require [akashi.desktop :as desktop]
            [akashi.renderer.zoom :as zoom]
            [cljs.test :refer [deftest is testing]]))

(defn- win [id & [share]] (cond-> {:id id :title id} share (assoc :share share)))

(def ^:private all
  [{:name "1" :floating [(win "f1") (win "f2")]
    :tiled {:layout "splith"
            :parts [(win "a" 20) {:layout "tabbed" :con 9 :share 30 :parts [(win "b") (win "c") (win "d")]}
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

(defn- below [{:keys [node]}] (map :id (desktop/leaves node)))

(deftest everything-is-in-view-and-nothing-overlaps
  (doseq [[w h] sizes
          focus [nil ["1"] ["2"] ["3"] ["4"] ["5"] ["1" "con:9"] ["1" "a"]]
          n     (range 1 6)
          most  [8 3]
          :let [some-of (vec (take n all)) focus (zoom/closest some-of focus)]]
    (testing (str w "x" h " " focus " of " n)
      (let [placed (zoom/arrange some-of focus {:w w :h h} most)]
        (is (= (map :name some-of) (map :name placed)))
        (is (every? #(within? (:rect %) w h) placed))
        (is (all-apart? (map :rect placed)))
        (is (<= (count (filter :graph? (mapcat :frames placed))) most))
        (doseq [[{:keys [name rect frames]} workspace] (map vector placed some-of)]
          (is (every? #(within? (:rect %) (:w rect) (- (:h rect) zoom/head)) frames))
          (is (all-apart? (map :rect frames)))
          (when-not (and (= name (first focus)) (second focus))
            (is (= (sort (map :id (desktop/windows workspace))) (sort (mapcat below frames)))
                "every window is in exactly one frame")))))))

(deftest what-is-too-small-shares-a-frame
  (let [frames (fn [focus size most] (into {} (map (fn [{:keys [name frames]}] [name (map (comp :id :node) frames)]))
                                           (zoom/arrange all focus size most)))]
    (is (= ["workspace:1"] (get (frames nil {:w 1000 :h 700} 8) "1")) "one for all of it")
    (is (= ["con:1" "f1" "f2"] (get (frames ["1"] {:w 1400 :h 1100} 8) "1")))
    (is (= ["a" "con:9" "e" "f" "f1" "f2"] (get (frames ["1"] {:w 2400 :h 1300} 8) "1"))
        "with room enough one each, but thin tabs still share")
    (is (= ["b" "c" "d"] (get (frames ["1" "con:9"] {:w 2000 :h 1100} 8) "1")) "zoomed in there is room")
    (is (= ["con:9"] (get (frames ["1" "con:9"] {:w 1100 :h 1100} 8) "1")) "but not for three thin strips")
    (is (= ["a"] (get (frames ["1" "a"] {:w 400 :h 300} 8) "1")))
    (is (= 5 (count (mapcat val (frames nil {:w 6000 :h 4000} 5)))) "and when there are too many")
    (is (< 5 (count (mapcat val (frames nil {:w 6000 :h 4000} 8)))))))

(deftest up-and-down-the-tree
  (is (= ["1" "con:9"] (zoom/out all ["1" "b"])))
  (is (= ["1" "con:1"] (zoom/out all ["1" "a"])) "a layout next to floating windows is a step of its own")
  (is (= ["1"] (zoom/out all ["1" "con:1"])))
  (is (nil? (zoom/out all ["1"])))
  (is (nil? (zoom/out all nil)))
  (is (= ["2"] (zoom/in all nil "2" "g")))
  (is (= ["2" "g"] (zoom/in all ["2"] "2" "g")))
  (is (= ["2" "g"] (zoom/in all ["2" "g"] "2" "g")) "no further")
  (is (= ["2"] (zoom/in all ["1" "a"] "2" "g")))
  (is (= ["1" "b"] (zoom/in all ["1" "con:9"] "1" "b")))
  (is (= ["1"] (zoom/in all ["1"] "1" nil)))
  (is (= ["1" "a"] (zoom/in all ["1" "a"] "1" nil)) "not back out when the pointer is on no window"))

(deftest what-is-gone-is-zoomed-out-of
  (is (= ["1" "a"] (zoom/closest all ["1" "a"])))
  (is (= ["1" "con:9"] (zoom/closest all ["1" "con:9"])))
  (is (= ["1"] (zoom/closest all ["1" "g"])))
  (is (= ["1"] (zoom/closest all ["1" "workspace:1"])))
  (is (nil? (zoom/closest all ["9" "a"])))
  (is (nil? (zoom/closest all nil))))

(deftest a-layout-in-small
  (doseq [workspace all, [w h] [[110 66] [260 156] [30 10]]]
    (let [tree  (desktop/tree workspace)
          boxes (zoom/mini tree {:w w :h h})]
      (is (every? #(within? (:rect %) w h) boxes))
      (is (= (rest (map :id (tree-seq :parts :parts tree))) (map (comp :id :node) boxes)) "windows and containers")
      (is (all-apart? (map :rect (remove (comp :parts :node) boxes)))))))

(deftest a-window-as-a-tree
  (let [contents {:processes [{:id "a"} {:id "b" :parent "a"} {:id "c" :parent "b"} {:id "d" :parent "a"}]
                  :links     [{:id "note" :from []} {:id "repo" :from ["b" "c"]} {:id "file" :from ["c"]}]}
        lines    (fn [folded] (map (juxt (comp :id :item) :depth :inside) (zoom/tree contents folded)))]
    (is (= [["note" 0 nil] ["a" 0 5] ["b" 1 3] ["repo" 2 nil] ["c" 2 1] ["file" 3 nil] ["d" 1 0]] (lines #{}))
        "each once, below what it belongs to")
    (is (= ["note" "a" "b" "d"] (map first (lines #{"b"}))))
    (is (= ["note" "a"] (map first (lines #{"a" "b"}))))))

(deftest text-beside-a-graph
  (doseq [w [60 200 400 800 2000] h [40 150 300 1200] close? [true false] folded? [true false] lines [0 5 90]]
    (let [{:keys [text graph] :as both} (zoom/beside {:w w :h h} {:graph? true :close? close? :folded? folded? :lines lines})]
      (is (seq both))
      (is (every? #(within? % w h) (vals both)))
      (when (and text graph) (is (apart? text graph)))))
  (is (= [:graph] (keys (zoom/beside {:w 400 :h 300} {:graph? true :lines 5}))) "a small frame is all graph")
  (is (= [:text] (keys (zoom/beside {:w 2000 :h 1200} {:graph? false :lines 5})))))
