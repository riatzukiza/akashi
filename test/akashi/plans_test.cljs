(ns akashi.plans-test
  (:require [akashi.main.plans :as plans]
            [akashi.main.race :as race]
            [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]))

(defn- parts [form & steps]
  (:parts (plans/plan (str "#@race X\nalg a {\n " form " {\n" (str/join ";\n" steps) ";\n}\n}"))))

(def ^:private dag (partial parts "dag expr(inputs: 4, outputs: 1)"))

(deftest circuits-by-what-they-work-out
  (testing "names, order, grouping and sign don't matter"
    (is (= (dag "node t0 = add(in[0], in[1])" "node t1 = sub(t0, in[2])" "node t2 = mul(t1, in[3])" "out [t2]")
           (dag "node t0 = add(in[1], in[0])" "node t7 = sub(in[2], t0)" "node t3 = mul(in[3], t7)" "out [t3]"))))
  (is (not= (dag "node t0 = add(in[0], in[1])") (dag "node t0 = sub(in[0], in[1])")))
  (is (= (parts "quant_linear m(inputs: 2)" "t0 = shl(x0, 1)") (parts "quant_linear m(inputs: 2)" "t0 = add(x0, x0)")))
  (is (= (parts "bitdag m(inputs: 3)" "t0 = xor(x0, x1)" "t1 = xor(t0, x2)")
         (parts "bitdag m(inputs: 3)" "t0 = xor(x1, x0)" "t1 = xor(x2, t0)")))
  (is (= 3 (count (parts "bitdag m(inputs: 2)" "t0 = and(x0, x1)" "t1 = or(x0, x1)" "t2 = xor(x0, x1)"))))
  (is (= 2 (count (parts "tropdag m(inputs: 2)" "t0 = add(x0, 3)" "t1 = min(t0, x1)" "t2 = min(x1, t0)")))))

(deftest other-plans
  (is (= (parts "memsched m(capacity: 4)" "load(0)" "compute(1)" "evict(0)")
         (parts "memsched m(capacity: 9)" "load(0)" "compute(1)" "evict(0)")) "the limits are the problem's")
  (is (not= (parts "memsched m(capacity: 4)" "load(0)" "load(1)" "evict(0)")
            (parts "memsched m(capacity: 4)" "load(1)" "load(0)" "evict(0)")))
  (is (= #{"2;0" "0;1"} (:parts (plans/plan "alg a {\n perm row_order[3] = [2, 0, 1];\n schedule s(rows: 3) { visit row_order; }\n}"))))
  (is (= (parts "network n(width: 4)" "cmp(0, 1)" "cmp(2, 3)") (parts "network n(width: 4)" "cmp(2, 3)" "cmp(0, 1)")))
  (is (nil? (plans/plan "opt o {\n population_size 1;\n}")))
  (is (nil? (plans/plan nil))))

(defn- solution [id at c steps & {:as more}]
  (merge {:id id :at at :case c :version 1 :plan {:form "tiles" :parts (set steps)}} more))

(deftest relations
  (let [found (plans/relate [(solution "a" 1 "A-1" (range 10))
                             (solution "b" 2 "B-1" (range 10))
                             (solution "c" 3 "C-1" (range 10))
                             (solution "d" 4 "A-1" (range 2 12) :before "a")
                             (solution "e" 5 "A-1" (range 3 13) :before "a")
                             (solution "f" 6 "F-1" (range 50 60))
                             (solution "tiny" 7 "T-1" [50 51])
                             (assoc-in (solution "g" 8 "G-1" (range 10)) [:plan :form] "groups")
                             (dissoc (solution "none" 9 "N-1" []) :plan)])]
    (is (= ["a" "a"] (map #(:same (found %)) ["b" "c"])) "to the first, not all to all")
    (is (= {:resembles {"b" (/ 8 12)} :kept 0.8} (found "d")) "the one it improves on is known already")
    (is (= "d" (ffirst (:resembles (found "e")))) "the most alike")
    (is (every? empty? (map found ["a" "f" "tiny" "g"])))
    (is (not (contains? found "none"))))
  (is (every? empty? (vals (plans/relate [(solution "tiny" 1 "T-1" (range 4)) (solution "more" 2 "A-1" (range 5))])))
      "a small one is like others by chance, also when it was first"))

(deftest cases-that-are-alike
  (let [member (fn [c] {:case_id c :spec_version 1})]
    (is (= {["B-1" 1] [["variant of" "case:A-1/v1"]]
            ["C-1" 1] [["same problem as" "case:B-1/v1"]]}
           (race/alike-cases [{:members (map member ["A-1" "B-1" "C-1"]) :identical_constraint_subgroups [["B-1" "C-1"]]}])))
    (is (= {["B-1" 1] [["same problem as" "case:A-1/v1"]]}
           (race/alike-cases [{:members (map member ["A-1" "B-1"]) :identical_constraint_subgroups [["A-1" "B-1"]]}])))))
