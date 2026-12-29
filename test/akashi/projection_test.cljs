(ns akashi.projection-test
  (:require [akashi.event :as event]
            [akashi.projection :as p]
            [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]))

(defn- events [& entries]
  (mapv (fn [i [type data]]
                 (event/check {:event/seq (inc i) :event/at 1000 :event/source :user
                               :event/type type :event/data data}))
        (range) entries))

(defn- observed [id attrs edges]
  [:resource/observed {:resource/id id :resource/kind :file :resource/label id
                       :attrs attrs :edges edges}])

(defn- db-of [& entries] (p/replay p/empty-db (apply events entries)))
(defn- pull [db id] (d/pull db '[*] [:resource/id id]))
(defn- edges [db]
  (d/q '[:find ?f ?r ?t :where [?e :edge/rel ?r] [?e :edge/from ?a] [?a :resource/id ?f]
         [?e :edge/to ?b] [?b :resource/id ?t]] db))

(deftest observation-replaces-previous
  (let [db (db-of (observed "f:a" {:file/size 1 :file/path "a"} #{["in" "f:x"]})
                  (observed "f:a" {:file/size 2} #{["in" "f:y"]}))]
    (is (= 2 (:file/size (pull db "f:a"))))
    (is (nil? (:file/path (pull db "f:a"))) "attrs not observed again are dropped")
    (is (= #{["f:a" "in" "f:y"]} (edges db)))))

(deftest edges-may-precede-their-target
  (let [db (db-of (observed "f:a" {} #{["in" "f:x"]}) (observed "f:x" {} #{}))]
    (is (= :file (:resource/kind (pull db "f:x"))))
    (is (= #{["f:a" "in" "f:x"]} (edges db)))))

(deftest removal
  (testing "nothing known about it: forgotten"
    (is (nil? (d/entid (db-of (observed "f:a" {} #{["in" "f:x"]})
                              [:resource/removed {:resource/id "f:a"}])
                       [:resource/id "f:a"]))))
  (testing "still pointed at: becomes a stub and recovers"
    (let [log [(observed "f:x" {} #{}) (observed "f:a" {} #{["in" "f:x"]})
               [:resource/removed {:resource/id "f:x"}]]]
      (is (nil? (:resource/kind (pull (apply db-of log) "f:x"))))
      (is (= #{["f:a" "in" "f:x"]} (edges (apply db-of (conj log (observed "f:x" {} #{}))))))))
  (testing "user knowledge survives"
    (let [db (db-of (observed "f:a" {} #{})
                    [:knowledge/note-added {:resource/id "note:1" :text "why" :about "f:a"}]
                    [:resource/removed {:resource/id "f:a"}])]
      (is (= :gone (:resource/state (pull db "f:a"))))
      (is (= #{["note:1" "about" "f:a"]} (edges db))))))

(deftest knowledge-round-trips
  (let [rel {:from "f:a" :rel "depends on" :to "f:b"}
        db  (db-of (observed "f:a" {} #{}) (observed "f:b" {} #{})
                   [:knowledge/tagged {:resource/id "f:a" :tag "t"}]
                   [:knowledge/tagged {:resource/id "f:a" :tag "u"}]
                   [:knowledge/untagged {:resource/id "f:a" :tag "t"}]
                   [:knowledge/related rel])]
    (is (= ["u"] (:resource/tags (pull db "f:a"))))
    (is (= #{["f:a" "depends on" "f:b"]} (edges db)))
    (is (empty? (edges (p/replay db (events [:knowledge/unrelated rel])))))))

(deftest incremental-equals-replay
  (let [log (events (observed "f:a" {:file/size 1} #{["in" "f:x"]})
                    (observed "f:x" {} #{})
                    [:knowledge/tagged {:resource/id "f:x" :tag "t"}]
                    [:resource/removed {:resource/id "f:a"}])]
    (is (= (p/replay p/empty-db log)
           (reduce #(p/replay %1 [%2]) p/empty-db log)))))

(deftest invalid-events-are-refused
  (is (thrown? js/Error (events [:resource/removed {}])))
  (is (thrown? js/Error (events (observed "f:a" {:file/size nil} #{})))))
