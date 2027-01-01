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

(deftest views-that-go-through-much-are-told-of-all-that-matters
  (let [state (atom 7)
        rnd   (fn [n] (mod (quot (swap! state #(mod (+ (* % 1103515245) 12345) 2147483648)) 65536) n))
        pick  (fn [xs] (nth xs (rnd (count xs))))
        ids   (into ["pr:race#1" "pr:race#2"] (map #(str "x" %)) (range 9))
        some-of (fn [m] (into {} (remove (fn [_] (pos? (rnd 3)))) m))
        event (fn []
                (case (rnd 6)
                  0 (gone (pick ids))
                  1 (tie (pick [:knowledge/related :knowledge/unrelated]) (pick ids) (pick ids))
                  {:event/type :resource/observed :event/at (rnd 9)
                   :event/data {:resource/id (pick ids) :resource/label (str (rnd 3))
                                :resource/kind (pick [:file :pull-request :solution :case :person :container])
                                :attrs (some-of (case (rnd 3)
                                                  0 {:file/size (rnd 3)}
                                                  1 {:github/state (pick ["resolved" "open"]) :github/failing? (pick [true false]) :docker/id "d" :process/zombie? true}
                                                  {:race/race "r" :race/pr (inc (rnd 2)) :race/state (pick ["open" "merged"]) :race/by (pick ["a" "b"]) :race/superseded? true}))
                                :edges (set (repeatedly (rnd 3) #(vector (pick ["in" "on" "written by" "same problem as" "requires"]) (pick ids))))}}))
        views {:settled views/settled :suspects views/suspects :race (juxt views/race-facts views/claims)}
        found (fn [db] (update-vals views #(% db)))
        spared (atom 0)]
    (loop [n 0 db projection/empty-db before (found projection/empty-db) index (index/build projection/empty-db)]
      (when (< n 1500)
        (let [{:keys [db-after tx-data]} (d/with db (projection/tx (repeatedly (inc (rnd 2)) event)))
              touched (index/touched index/untouched db-after tx-data)
              about (:about touched)
              new   (index/refresh index db-after touched)
              after (found db-after)]
          (doseq [k (keys views) :when (not (about k))]
            (swap! spared inc)
            (when (not= (before k) (after k)) (is (= (before k) (after k)) (str k " at step " n))))
          (when (not= (index/build db-after) new) (is (= (index/build db-after) new) (str "index at step " n)))
          (recur (inc n) db-after after new))))
    (is (< 500 @spared))))
