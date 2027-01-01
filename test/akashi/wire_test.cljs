(ns akashi.wire-test
  (:require [akashi.patch :as patch]
            [akashi.wire :as wire]
            [cljs.test :refer [deftest is]]))

(deftest what-arrives-is-what-was-sent
  (let [there #(wire/read-text (wire/write %))]
    (doseq [x [nil true 0 -1.5 1798748443196 9007199254740991 "" "~:not-a-keyword" "^ x" "a \"b\"\n…"
               :a :a/b 'sym [] {} #{} [nil [:value nil]] {1 :one "2" [2] [:k 3] {:x nil}} #{:a "b" 3}
               (list 1 2) (map inc [1 2]) (range 3) (rest [1 2 3]) (keys {:a 1}) (first {:a 1}) (sorted-map 2 :b 1 :a)
               (sorted-set 3 1) (take 3 (iterate inc 1)) (repeat 2 :x) (concat [1] [2]) (into {} (map (juxt str identity)) (range 40))
               #inst "2026-12-31T14:00:00.000-00:00" #uuid "00000000-0000-0000-0000-000000000001"]]
      (is (= x (there x))))
    (is (js/isNaN (there ##NaN)))
    (is (map? (:nodes (there {:nodes (patch/stem {"a" {:id "a"}})}))) "whatever is said about it")
    (is (thrown-with-msg? js/Error #"Not for windows" (wire/write {:f inc})))))
