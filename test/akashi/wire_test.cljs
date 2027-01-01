(ns akashi.wire-test
  (:require [akashi.patch :as patch]
            [akashi.wire :as wire]
            [cljs.test :refer [deftest is]]))

;; Gives [what arrived, how many texts it took].
(defn- across [x]
  (let [receive (wire/receiver) texts (volatile! [])]
    (wire/write! {:x x} #(vswap! texts conj %))
    (let [got (mapv receive @texts)]
      (is (every? nil? (pop got)) "nothing to show before all of it is there")
      [(:x (peek got)) (count got)])))

(deftest what-arrives-is-what-was-sent
  (let [there #(first (across %))]
    (doseq [x [nil true 0 -1.5 1798748443196 9007199254740991 "" "~:not-a-keyword" "^ x" "a \"b\"\n…"
               :a :a/b 'sym [] {} #{} [nil [:value nil]] {1 :one "2" [2] [:k 3] {:x nil}} #{:a "b" 3}
               (list 1 2) (map inc [1 2]) (range 3) (rest [1 2 3]) (keys {:a 1}) (first {:a 1}) (sorted-map 2 :b 1 :a)
               (sorted-set 3 1) (take 3 (iterate inc 1)) (repeat 2 :x) (concat [1] [2]) (into {} (map (juxt str identity)) (range 40))
               #inst "2026-12-31T14:00:00.000-00:00" #uuid "00000000-0000-0000-0000-000000000001"]]
      (is (= x (there x))))
    (is (js/isNaN (there ##NaN)))
    (is (map? (:nodes (there {:nodes (patch/stem {"a" {:id "a"}})}))) "whatever is said about it")
    (is (thrown-with-msg? js/Error #"Not for windows" (there {:f inc})))))

(deftest large-maps-go-in-parts
  (let [many  (fn [n] (into {} (map (fn [i] [(str "é… " i) {:id i :rel nil}])) (range n)))
        large (many 45001)]
    (is (= [(many 20000) 1] (across (many 20000))))
    (is (= [large 4] (across large)))
    (doseq [x [[:value {:nodes large :edges (many 30000) :other 1}]
               [:map {:nodes [:map large ["a" "b"]] :edges [:value {}]} []]
               {1 [:value large] 2 [:value large]}]]
      (is (= x (first (across x))) "also inside a patch"))
    (let [receive (wire/receiver) texts (volatile! [])]
      (wire/write! {:a large} #(vswap! texts conj %))
      (wire/write! {:b large} #(vswap! texts conj %))
      (is (= [{:a large} {:b large}] (keep receive @texts)) "one message after the other"))))
