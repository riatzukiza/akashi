(ns akashi.shapes-test
  (:require [akashi.main.race :as race]
            [akashi.main.shapes :as shapes]
            [cljs.test :refer [deftest is testing]]))

(defn- same? [a b] (let [c (shapes/classifier)] (= (:shape (shapes/shape c a)) (:shape (shapes/shape c b)))))
(defn- structure [spec] (:structure (shapes/shape (shapes/classifier) spec)))

(defn- steps [& deps] {:nodes (for [[id d] (partition 2 deps)] {:id id :deps d :is_input (empty? d) :is_output (= 9 id)})})

(defn- product
  "Entry i,j of a product, with the inputs numbered by `a` and `b`."
  [l n m a b]
  {:target_polys (for [i (range l), j (range m)] (for [k (range n)] [[(a i k) (b k j)] 1]))})

(def ^:private two-by-two (product 2 2 2 #(+ (* 2 %1) %2) #(+ 4 (* 2 %1) %2)))
;; two products of complex numbers: as many of everything, everywhere, but not a product of matrices
(def ^:private butterfly
  {:target_polys (for [at [0 4], [x y] [[[0 2] [1 3]] [[0 3] [1 2]]]] [[(map #(+ at %) x) 1] [(map #(+ at %) y) 1]])})

(deftest what-depends-on-what
  (is (same? (steps 0 [] 1 [] 2 [0 1] 9 [2]) (steps 5 [] 7 [] 3 [7 5] 9 [3])) "whatever the names")
  (is (not (same? (steps 0 [] 1 [] 2 [0 1] 9 [2]) (steps 0 [] 1 [] 2 [0] 9 [1 2]))))
  (is (not (same? {:rows [[0 1] [1 2]]} {:matrix_W [[1 1 0] [0 1 1]]})) "another kind of problem")
  (is (same? {:matrix_W [[1 -2 0] [0 1 1]]} {:target_rows [[[2 1] [0 1]] [[1 1] [2 2]]]}) "signs are left out")
  (is (not (same? {:matrix_W [[1 2]]} {:matrix_W [[1 3]]})))
  (is (same? {:target_truth_tables [[0 0 0 1]]} {:target_truth_tables [[0 0 0 1]]}))
  (is (nil? (shapes/shape (shapes/classifier) {:width 8 :max_comparators 64}))))

(deftest all-look-alike-from-anywhere
  (testing "one ring of six isn't two of three"
    (let [ring (fn [& sizes] {:rows (mapcat (fn [at n] (for [i (range n)] [(+ at i) (+ at (mod (inc i) n))])) (reductions + 0 sizes) sizes)})]
      (is (same? (ring 6) (ring 6)))
      (is (same? (ring 3 4) (ring 4 3)))
      (is (not (same? (ring 6) (ring 3 3))))))
  (is (not (same? two-by-two butterfly))))

(deftest products-in-disguise
  (is (= "matrix product 2×2×2" (structure two-by-two)))
  (is (= "matrix product 2×3×4" (structure (product 2 3 4 #(+ 40 %1 (* 7 %2)) #(+ %2 (* 5 %1))))))
  (is (= "matrix product 2×3×4" (structure (product 4 3 2 #(+ 40 %1 (* 7 %2)) #(+ %2 (* 5 %1))))) "or turned around")
  (is (= "2 × matrix product 2×2×2"
         (structure (update two-by-two :target_polys into (:target_polys (product 2 2 2 #(+ 20 (* 2 %1) %2) #(+ 24 (* 2 %1) %2)))))))
  (is (nil? (structure butterfly)))
  (is (nil? (structure (assoc-in (update two-by-two :target_polys #(mapv vec %)) [:target_polys 0 0 1] -1))))
  (testing "as a tensor, where the sides are numbered apart"
    (let [tensor {:entries (for [i [0 1] j [0 1] k [0 1]] [(+ (* 2 i) k) (+ (* 2 k) j) (+ (* 2 i) j) 1])}]
      (is (= "matrix product 2×2×2" (structure tensor)))
      (is (same? tensor two-by-two)))))

(deftest tasks-count
  (let [spec (fn [needs] {:edges [[0 1 1 1] [1 0 1 1]] :num_ranks 2 :init_chunks [[0 0] [1 1]] :target_chunks [] :target_tasks [1]
                          :tasks [{:id 0 :rank 0 :deps_chunks [needs] :deps_tasks [] :out_chunks []}
                                  {:id 1 :rank 1 :deps_chunks [] :deps_tasks [0] :out_chunks []}]})]
    (is (same? (spec 0) (spec 0)))
    (is (not (same? (spec 0) (spec 1))) "it matters where the chunk is")))

(deftest links-to-the-first
  (let [races (for [[c shape] [["A-1" "x"] ["B-1" "x"] ["C-1" "x"] ["D-1" "x"] ["E-1" nil] ["F-1" nil]]]
                {:spec_version 1 :cases [{:case_id c :shape shape}]})
        alike {["C-1" 1] [["variant of" "case:B-1/v1"]]}]
    (is (= {["B-1" 1] [["same shape as" "case:A-1/v1"]]
            ["C-1" 1] [["variant of" "case:B-1/v1"]]
            ["D-1" 1] [["same shape as" "case:A-1/v1"]]}
           (race/same-shapes races alike)))))

(deftest what-is-left-out
  (let [of    #(shapes/shape (shapes/classifier) %)
        both? (fn [a b] (let [c (shapes/classifier) [a b] (map #(shapes/shape c %) [a b])] [(= (:shape a) (:shape b)) (= (:terms a) (:terms b))]))
        w     {:capacity 4 :max_ops 9 :matrix_W [[1 2] [0 1]]}
        ;; a square whose dear links are across, or all on one side
        ring  (fn [prices] {:num_ranks 4 :init_masks [[1] [0] [0] [0]] :target_masks [[0] [0] [0] [1]]
                            :edges (map conj [[0 1] [1 3] [3 2] [2 0]] prices)})]
    (is (= [true true] (both? w (assoc w :max_ops 12))))
    (is (= [true true] (both? w (assoc w :matrix_W [[1 0] [2 1]]))) "rows and columns in another order")
    (is (= [true false] (both? w (assoc w :capacity 5))))
    (is (= [true false] (both? w (assoc w :matrix_W [[1 -2] [0 1]]))))
    (is (= [true true] (both? (ring [1 7 1 7]) (ring [1 7 1 7]))))
    (is (= [true false] (both? (ring [1 7 1 7]) (ring [1 1 7 7]))) "it matters which link is dear")
    (is (= [true true] (both? {:rows [[0 1 2] [2 3]]} {:rows [[3 0] [1 2 3]]})))
    (is (= [true false] (both? {:rows [[0 1 2] [2 3]]} {:rows [[2 1 0] [2 3]]})) "a cache minds what is read first")
    (is (= [false false] (both? w (ring [1 1 1 1]))))
    (is (some? (of w))))
  (testing "sizes that the file calls a shape aren't one"
    (is (= {:case_id "O06-1" :size 11} (first (:cases (@#'race/with-shapes (shapes/classifier)
                                               {:cases [{:case_id "O06-1" :shape {:width 8} :spec_data {:width 8}}]})))))))

(defn- bilinear
  "Rows by middle by columns, as the entries of a bilinear case with its sides in the order `sides`."
  [l n m sides]
  {:entries (for [i (range l), k (range n), j (range m)]
              (let [e [(+ (* i n) k) (+ (* k m) j) (+ (* i m) j)]] (conj (mapv e sides) 1)))})

(deftest all-parts-turn-the-same-way
  (let [c      (shapes/classifier)
        turned #(:turned (shapes/shape c {:entries %}))
        two    [[0 0 0 1] [0 1 1 1] [1 2 2 1] [1 3 3 1] [1 4 4 1]]]
    (is (= (turned two) (turned (map (fn [[a b o k]] [b a o k]) two)) (turned (map (fn [[a b o k]] [o a b k]) two))))
    (is (not= (turned two) (turned [[0 0 0 1] [1 0 1 1] [2 1 2 1] [2 2 3 1] [2 3 4 1]])) "here only one of the two is")))

(deftest giving-up-in-time
  (let [ring  (fn [n from] (for [i (range n)] [(+ from i) (+ from (mod (inc i) n))]))
        part  (fn [edges] (first (@#'shapes/parts {:nodes (into {} (for [e edges, v e] [v "x"])) :edges (for [[a b] edges] [a b 1])})))
        asked (atom 0)
        known (@#'shapes/interner)
        hub   (fn [& rings] (part (mapcat (fn [r] (concat r (for [[a] r] [:hub a]))) rings)))]
    (with-redefs [shapes/patience 5
                  shapes/refine (let [refine @#'shapes/refine] (fn [& args] (swap! asked inc) (apply refine args)))]
      (is (false? (@#'shapes/same-part? known (hub (ring 20 0) (ring 20 100)) (hub (ring 40 0))))))
    (is (>= 10 @asked) "nothing is worked out after that")))

(deftest which-side-is-the-output
  (let [c    (shapes/classifier)
        of   #(shapes/shape c (apply bilinear %))
        same #(= (:turned (of %1)) (:turned (of %2)))]
    (is (some? (:turned (of [3 4 3 [0 1 2]]))))
    (is (same [3 3 4 [0 1 2]] [3 3 4 [1 0 2]]))
    (is (same [3 3 4 [0 1 2]] [3 4 3 [0 1 2]]) "another product, with its output for an input")
    (is (not= (:shape (of [3 3 4 [0 1 2]])) (:shape (of [3 4 3 [0 1 2]]))) "a circuit may not turn")
    (is (not (same [3 3 4 [0 1 2]] [2 3 4 [0 1 2]])))
    (is (= [29 29 26] (map (comp :known of) [[3 3 4 [0 1 2]] [3 4 3 [0 1 2]] [2 4 4 [0 1 2]]]))))
  (is (= 28 (shapes/known "2 × matrix product 2×2×2 + matrix product 2×4×2")))
  (is (nil? (shapes/known "matrix product 9×9×9")))
  (is (nil? (shapes/known nil)))
  (is (= {["B" 1] [["same tensor as" "case:A/v1"]] ["C" 1] [["same shape as" "case:B/v1"]]}
         (race/same-shapes [{:spec_version 1 :cases [{:case_id "A" :turned "t" :shape "x"} {:case_id "B" :turned "t" :shape "y"} {:case_id "C" :shape "y"}]}] {}))))
