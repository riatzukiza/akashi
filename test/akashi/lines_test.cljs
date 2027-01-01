(ns akashi.lines-test
  (:require [akashi.main.lines :as lines]
            [cljs.reader :as reader]
            [cljs.test :refer [deftest is]]
            [clojure.string :as str]))

(defn- random-value [depth]
  (case (rand-int (if (pos? depth) 11 8))
    0 nil
    1 (rand-nth [true false])
    2 (- (rand-int 2000000000) 1000000000)
    3 (* 1000 (rand-int 2000000000))
    4 (rand-nth [0.5 -1e30 1.25e-7 'sym "a\u0001b" :1 :a.b/c? :needs-rebase])
    5 (rand-nth [:resource/id :race/superseded? :x :file/size])
    (6 7) (str/join (repeatedly (rand-int 12) #(rand-nth ["\\" "\"" "\n" "\t" "é" "😀" "\u2028" " " "," "{" "]" "a" ":b" "#" ";" "/" "\r" "\f" "\b"])))
    8 (vec (repeatedly (rand-int 4) #(random-value (dec depth))))
    9 (set (repeatedly (rand-int 12) #(random-value (dec depth))))
    10 (into {} (repeatedly (rand-int 12) #(vector (random-value (dec depth)) (random-value (dec depth)))))))

(deftest reads-the-same-as-the-ordinary-reader
  (let [read-line (lines/reader)]
    (dotimes [_ 5000]
      (let [line (pr-str {:event/data (random-value 3) :event/seq 1})]
        (is (= (reader/read-string line) (read-line line)) line)))))

(deftest equal-ids-and-keywords-are-one-object
  (let [read-line (lines/reader)
        [a b]     (map read-line ["{:k :file/path :id \"file:/a b\"}" "{:id \"file:/a b\" :k :file/path}"])]
    (is (identical? (:k a) (:k b)))
    (is (= a b))))

(deftest damage-is-not-read-as-something-else
  (let [read-line (lines/reader)]
    (doseq [line ["{:a 1" "{:a}" "{:a 1 :a 2}" "#{1 1}" "{:a \"b}" "[1 2" "{:a 1}}" ":a/b/" "{:a \"\\q\"}"]]
      (is (= (try (reader/read-string line) (catch :default _ :thrown))
             (try (read-line line) (catch :default _ :thrown)))
          line))))
