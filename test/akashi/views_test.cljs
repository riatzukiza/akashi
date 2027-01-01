(ns akashi.views-test
  (:require [akashi.main.index :as index]
            [akashi.main.views :as views]
            [akashi.projection :as projection]
            [cljs.test :refer [deftest is]]))

(deftest what-can-be-a-problem
  (let [db (projection/replay
            projection/empty-db
            (for [[id attrs] {"a:1" {:github/yours? true :github/alert "x"} "a:2" {:github/title "t"}
                              "a:3" {:docker/id "d"} "a:4" {:process/zombie? false}}]
              {:event/type :resource/observed :event/at 1
               :event/data {:resource/id id :resource/kind :note :resource/label id :attrs attrs :edges #{}}}))
        found (views/suspects db)]
    (is (= #{"a:1" "a:3"} (set (map first found))))
    (is (= (count found) (count (set found))) "once each, whatever it has")
    (is (some #{["a:1" :github/yours? true]} found))
    (is (= "t" (:github/title (projection/facts->entity (views/facts db "a:2")))))
    (is (nil? (views/facts db "a:9")))))

(deftest what-happened-to-one-thing
  (let [event (fn [n data] {:event/seq n :event/type :x :event/data data})
        log   (mapv event (range) [{:resource/id "a"} {:from "a" :to "a"} {:from "b" :to "a"} {:resource/id "b"}
                                   {:command {:resource/id "a"}} {:about "b" :resource/id "n"}])
        seqs  (fn [log n id] (mapv :event/seq (views/history log n id)))]
    (is (= [2 1 0] (seqs (subvec log 0 3) 3 "a")))
    (is (= [4 2 1 0] (seqs log 6 "a")) "the log grew")
    (is (= [2] (seqs log 3 "b")) "as of an earlier moment")
    (is (= [] (seqs log 6 "z") (seqs [] 0 "a")))
    (is (= [1] (seqs [(event 0 {:resource/id "b"}) (event 1 {:resource/id "a"})] 2 "a")) "another log")))

(deftest links-of-one-thing
  (let [seen (fn [id edges] {:event/type :resource/observed :event/at 1
                             :event/data {:resource/id id :resource/kind :file :resource/label id :attrs {} :edges edges}})
        db   (projection/replay projection/empty-db
                                [(seen "a" #{["in" "b"] ["in" "unknown"] ["like" "a"]}) (seen "b" #{}) (seen "c" #{["in" "b"] ["in" "a"]})
                                 {:event/type :knowledge/related :event/data {:from "c" :rel "see" :to "a"}}])]
    (is (= [["see" false "c"] ["in" true "b"] ["like" true "a"] ["in" false "c"]]
           (map (juxt :rel :out? (comp :id :other)) (views/links db (index/build db) "a"))))
    (is (empty? (views/links db (index/build db) "z")))))
