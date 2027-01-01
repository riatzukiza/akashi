(ns akashi.attempts-test
  (:require [akashi.main.attempts :as attempts]
            [akashi.main.race :as race]
            [cljs.test :refer [deftest is testing]]))

(defn- runs [& cost-and-seconds]
  (for [[cost seconds] (partition 2 cost-and-seconds)] {:cost cost :seconds seconds :method "m" :at seconds}))

(deftest reading
  (is (= [["A-1" 1 5] ["A-1" 2 6]]
         (map (juxt :case :version :cost)
              (attempts/runs (str "{\"case\":\"A-1\",\"cost\":5}\n\nnonsense\n[1]\n{\"case\":\"A-1\",\"version\":2,\"cost\":6,\"seconds\":3}\n{\"case\":\"A-1\",\"co")))))
  (is (empty? (attempts/runs nil))))

(deftest what-runs-say
  (let [says (fn [to-beat & more] (:race/tried (attempts/summary to-beat (apply runs more))))]
    (is (= "found better" (says 9 8 60 9 60)))
    (is (= "fell short" (says 7 8 60 8 60 8 60 8 60)) "someone did better, so it says nothing about the case")
    (is (= "levelled off" (says 8 8 60 8 60 8 60 8 60 9 60)))
    (is (= "levelled off" (says 8 8 60 8 60)))
    (is (= "only equalled" (says 8 8 60)) "too few")
    (is (= "only equalled" (says 8 8 60 8 60 8 60 8 60 9 60 9 60)) "not often enough")
    (is (= "rarely equalled" (says 8 8 60 8 60 8 60 8 60 9 60 9 60 9 60 9 60 9 60)))
    (is (= "rarely equalled" (says 8 8 5 8 5 8 5 8 5 8 5 9 60 8 60)) "short runs don't count")
    (is (nil? (attempts/summary 8 []))))
  (is (= [8 2 3 60 180 ["m"] 60]
         ((juxt :race/tried-best :race/tried-hits :race/tried-runs :race/tried-each :race/tried-seconds :race/tried-with :race/tried-at)
          (attempts/summary 8 (runs 8 60 8 60 9 60))))))

(deftest runs-that-began-at-the-record
  (let [from (fn [record & costs] (for [c costs] {:cost c :seconds 60 :method "m" :start "best known" :record record}))
        says (fn [to-beat runs] ((juxt :race/tried :race/tried-best :race/tried-hits :race/tried-runs) (attempts/summary to-beat runs)))]
    (testing "can't end above it, so ending there is no sign that others would"
      (is (= ["fell short" 9 1 3] (says 8 (concat (from 8 8 8 8) (runs 9 60 10 60 10 60)))))
      (is (= ["levelled off" 8 2 2] (says 8 (concat (from 8 8 8 8) (runs 8 60 8 60))))))
    (testing "but one that went below it found something"
      (is (= ["found better" 7 0 2] (says 8 (concat (from 8 7 8) (runs 8 60 9 60)))))
      (is (= ["rarely equalled" 7 0 2] (says 7 (concat (from 8 7 8) (runs 8 60 9 60))))))
    (testing "alone they say little"
      (is (= ["only equalled" 8 0 0] (says 8 (from 8 8 8)))))
    (testing "and fell short once someone broke that record"
      (is (= ["fell short" 8 0 0] (says 7 (from 8 8 8)))))))

(deftest methods-judge-apart
  (let [by (fn [method & costs] (for [c costs] {:cost c :seconds 60 :method method}))]
    (is (= ["levelled off" 8 3 3 ["strong" "weak"] 420]
           ((juxt :race/tried :race/tried-best :race/tried-hits :race/tried-runs :race/tried-with :race/tried-seconds)
            (attempts/summary 8 (concat (by "weak" 9 9 10 8) (by "strong" 8 8 8)))))
        "what a weaker method missed is no sign that there is more")))

(deftest chances
  (let [a-case (fn [id size & {:as more}] (merge {:case_id id :size size :reference_cost 30} more))
        races  [{:spec_version 1 :checker_family "X" :cases [(a-case "small" 1) (a-case "middle" 2) (a-case "big" 3)
                                                             (a-case "new" 1) (a-case "done" 9 :lifecycle_state "optimal")]}
                {:spec_version 1 :checker_family "Y" :cases [(a-case "hard" 1) (a-case "harder" 2) (a-case "best" 1 :known 30) (a-case "behind" 1 :known 29)]}]
        best   {["small" 1] {:cost 9} ["middle" 1] {:cost 9} ["big" 1] {:cost 9 :exact? true}}
        found  (race/chances races best (constantly false))]
    (is (= "hardly" ((race/chances races best :exact?) ["big" 1])) "one that holds")
    (is (= {"small" "slight" "middle" "slight" "big" "fair" "new" "good" "hard" "fair" "harder" "fair" "best" "slight" "behind" "good"}
           (update-keys found first)))))
