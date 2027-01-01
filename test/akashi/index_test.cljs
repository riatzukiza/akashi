(ns akashi.index-test
  (:require [akashi.main.index :as index]
            [akashi.main.views :as views]
            [akashi.patch :as patch]
            [akashi.projection :as projection]
            [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]))

(defn- seen [id label edges]
  {:event/type :resource/observed :event/at 1
   :event/data {:resource/id id :resource/kind :file :resource/label label :attrs {} :edges edges}})
(defn- gone [id] {:event/type :resource/removed :event/data {:resource/id id}})
(defn- tie [type from to] {:event/type type :event/data {:from from :rel "like" :to to}})

(def ^:private log
  [(seen "a" "a" #{["in" "b"] ["in" "later"]})
   (seen "b" "b" #{["in" "a"]})
   (seen "a" "renamed" #{["in" "b"] ["in" "later"]})
   (seen "later" "here now" #{})
   (seen "a" "renamed" #{["in" "b"]})
   (tie :knowledge/related "later" "b")
   (seen "b" "b" #{["requires" "a"] ["in" "a"]})
   (seen "b" "b" #{["in" "a"]})
   {:event/type :knowledge/note-added :event/at 1 :event/data {:resource/id "n" :text "t" :about "b"}}
   (gone "b") ; what you wrote about it keeps it
   (gone "a")
   (seen "b" "b" #{["in" "a"]})
   (seen "a" "back" #{})
   (tie :knowledge/unrelated "later" "b")
   {:event/type :knowledge/note-removed :event/data {:resource/id "n"}}
   (gone "later")
   (gone "b")
   (gone "a")])

(deftest looking-at-what-changed-is-enough
  (doseq [step [1 2 5]] ; several transactions can pass before anyone asks
    (loop [batches (partition-all step log) db projection/empty-db index (index/build projection/empty-db) copy {}]
      (when-let [batch (first batches)]
        (let [[after pending] (reduce (fn [[db pending] event]
                                        (let [{:keys [db-after tx-data]} (d/with db (projection/tx [event]))]
                                          [db-after (index/touched pending db-after tx-data)]))
                                      [db index/untouched] batch)
              new  (index/refresh index after pending)
              ;; as a window would have it, which is told only what is in the patch
              p    (patch/diff (:drawn index) (:drawn new))
              copy (cond-> copy p (patch/patch p))]
          (is (= (index/build after) new) (str "after " (pr-str batch)))
          (is (= (:drawn new) copy))
          (recur (rest batches) after new copy))))))

(deftest a-map-is-only-spared-a-comparison-with-the-one-it-came-from
  (let [one   (patch/stem {:a 1 :b 1})
        two   (patch/from {:a 2 :b 1} one #{:a})
        three (patch/from {:a 2 :c 1} two #{:b :c})]
    (is (= #{:a} (set (patch/changed-keys one two))))
    (is (= #{:a :b :c} (set (patch/changed-keys one three))))
    (is (= [:b] (patch/changed-keys {:a 1 :b 1} {:a 1})) "without marks too")
    (is (= [:map {:a [:value 2]} []] (patch/diff one two)))
    (is (= three (patch/patch two (patch/diff two three))))
    (testing "one was skipped"
      (is (= three (patch/patch one (patch/diff one three)))))))

(deftest marks-follow-what-changed
  (let [node  (fn [id] {:id id :label id})
        steps [[{"a" (node "a") "b" (node "b")} #{"a"} #{}]
               [{"a" (node "a") "b" (node "b") "c" (node "c")} #{"a" "gone"} #{"c"}]
               [{"b" (node "b") "c" (assoc (node "c") :label "x")} #{} #{"c"}]
               [{"b" (node "b") "c" (node "c")} #{"b"} #{}]]]
    (reduce (fn [before [nodes settled claims]]
              (let [now (views/mark before nodes settled claims)]
                (is (= (:marked (views/mark nil nodes settled claims)) (:marked now)))
                (is (= (:marked now) (cond->> (patch/diff (:marked before) (:marked now))
                                       true (patch/patch (:marked before)))))
                now))
            nil steps)))
