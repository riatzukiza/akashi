(ns akashi.patch-test
  (:require [akashi.patch :refer [diff patch]]
            [cljs.reader :as reader]
            [cljs.test :refer [deftest is]]))

(deftest a-patch-turns-old-into-new
  (doseq [values [[nil {} {:a 1} {:a nil} {:b nil} {} nil]
                  [{:nodes {"x" {:label "a" :state :present} "y" {}} :edges {}}
                   {:nodes {"x" {:label "b" :state :present} "z" {:label "c"}} :edges {"e" #{1}}}
                   {:nodes {} :edges {"e" #{1 2}}}]
                  [[1 2] [1 2 3] {[:root "/a"] {:state :ok}} {:github {:state :ok}}]]
          [old new] (partition 2 1 values)]
    (is (= new (patch old (reader/read-string (pr-str (diff old new))))))))

(deftest equal-values-need-no-patch
  (is (nil? (diff {:a #{1}} {:a #{1}})))
  (is (nil? (diff nil nil))))

(deftest only-what-changed-is-sent
  (is (= [:map {:nodes [:map {"x" [:map {:label [:value "b"]} []]} []]} []]
         (diff {:nodes {"x" {:label "a" :kind :file} "y" {:label "y"}}}
               {:nodes {"x" {:label "b" :kind :file} "y" {:label "y"}}}))))
