(ns olympiad.judge-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]
            [olympiad.judge :as judge]
            [olympiad.report :as report]))

(deftest statistics
  (is (= [2.5 2.5 1 4 10 4] (map #(judge/stat % [4 1 3 2]) [:median :mean :min :max :sum :n])))
  (is (= [7 7] (map #(judge/stat % [7]) [:median :p95])))
  (is (= 95 (judge/stat :p95 (range 101))))
  (is (nil? (judge/stat :median []))))

(def ^:private samples {:a {:wall-ms [10 20 30] :programs [3 3 3]} :b {:wall-ms [100]}})
(defn- ok? [options & bounds] (map :ok? (judge/judge samples bounds options)))

(deftest bounds
  (is (= [true false true true false] (ok? {} [:<= [:median :a :wall-ms] 20] [:< [:median :a :wall-ms] 20] [:= [:max :a :programs] 3] [:>= [:n :a :wall-ms] 3] [:> 1 2])))
  (is (= [true false] (ok? {} [:<= [:median :a :wall-ms] [:/ [:median :b :wall-ms] 5]] [:<= [:median :a :wall-ms] [:/ [:median :b :wall-ms] 6]])))
  (is (= [false] (ok? {} [:<= [:median :nothing :wall-ms] 20])) "what wasn't measured is not fine")
  (testing "on a computer that is twice as fast"
    (is (= [false true] (ok? {:speed 2} [:<= [:median :a :wall-ms] 39] [:<= [:median :a :wall-ms] 40])))
    (is (= [true true] (ok? {:speed 2} [:= [:max :a :programs] 3] [:= [:n :a :wall-ms] 3])) "counts are the same")
    (is (= [true] (ok? {:speed 2} [:= [:/ [:median :b :wall-ms] [:median :a :wall-ms]] 5])) "and so are proportions"))
  (testing "where others use it too"
    (is (= [true false] (ok? {:slack 1.5} [:<= [:median :a :wall-ms] 14] [:<= [:median :a :wall-ms] 13])))
    (is (= [false] (ok? {:slack 1.5} [:<= [:median :a :programs] 2])) "that doesn't start more programs")
    (is (= [false] (ok? {:slack 1.5} [:<= [:median :b :wall-ms] [:* 4 [:median :a :wall-ms]]])))))

(deftest compared-with-before
  (let [summary #(judge/summary {:a {:wall-ms [%1] :programs [%2]}} {})]
    (is (= [] (judge/slower (summary 100 3) (summary 124 3) 0.25)))
    (is (= [{:label :a :metric :wall-ms :before 100 :now 126}] (judge/slower (summary 100 3) (summary 126 3) 0.25)))
    (is (= [] (judge/slower (summary 1 3) (summary 2.5 3) 0.25)) "too little to tell")
    (is (= [:programs] (map :metric (judge/slower (summary 1 3) (summary 1 4) 0.25))))
    (is (= [] (judge/slower nil (summary 1 3) 0.25)) "a new one")))

(deftest reports
  (let [result {:id :s/one :level :unit :status :failed :took-ms 1500 :tries 1 :summary (judge/summary samples {})
                :bounds (judge/judge samples [[:<= [:median :a :wall-ms] 5]] {})}
        error  {:id :s/two :status :error :error "1 < 2 & \"so\"\u0007" :took-ms 10 :tries 2}]
    (is (= "FAIL  s/one  1.5 s\n        OUTSIDE median of :a :wall-ms <= 5: 20.0 ms" (str/join "\n" (take 2 (str/split (str/replace (str/join "\n" (report/trial result {})) "20 ms" "20.0 ms") #"\n")))))
    (is (= ["ok    s/one  1.5 s"] (report/trial (assoc result :status :passed) {})) "no more than that if all is well")
    (let [xml (report/junit [result error])]
      (is (str/includes? xml "tests=\"2\" failures=\"1\" errors=\"1\""))
      (is (str/includes? xml "1 &lt; 2 &amp; &quot;so&quot;</error>")))
    (is (= [:s/one] (keys (:trials (report/baseline nil [result error])))) "not of what went wrong")
    (is (= [:s/one :s/zero] (keys (:trials (report/baseline {:trials {:s/zero {}}} [result])))) "what wasn't run stays")
    (is (str/includes? (report/totals [result error] 3 20) "Ran 2 trials in 0.0 s: 1 outside, 1 with errors, 3 not run."))))
