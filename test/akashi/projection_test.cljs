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

;; --- at once -----------------------------------------------------------------

(defn- named
  "All there is in a db, with ids instead of the numbers of entities."
  [db]
  (let [ids (into {} (mapcat #(map (juxt :e :v) (d/datoms db :aevt %))) [:resource/id :edge/id])]
    (into #{} (map (fn [{:keys [e a v]}] [(ids e) a (if (#{:edge/from :edge/to} a) (ids v) v)]))
          (d/datoms db :eavt))))

(defn- any-log
  "Also what the app never does: whatever the log says, both ways have to make the same of it."
  [n]
  (let [id #(rand-nth ["f:a" "f:b" "f:c" "f:d" "note:1"])]
    (vec (for [i (range n)
               :let [[type data]
                     (case (rand-int 11)
                       (0 1 2 3) (observed (id) (rand-nth [{} {:file/size (rand-int 3)} {:file/path "p" :git/list ["x" "y"]}])
                                           (into #{} (repeatedly (rand-int 4) #(vector (rand-nth ["in" "r"]) (id)))))
                       (4 5) [:resource/removed {:resource/id (id)}]
                       6 [(rand-nth [:knowledge/tagged :knowledge/untagged]) {:resource/id (id) :tag (rand-nth ["x" "y"])}]
                       7 [:knowledge/related {:from (id) :rel "r" :to (id)}]
                       8 [:knowledge/unrelated {:from (id) :rel "r" :to (id)}]
                       9 [:knowledge/note-added (cond-> {:resource/id (id) :text "n"} (zero? (rand-int 2)) (assoc :about (id)))]
                       10 [:knowledge/note-removed {:resource/id (id)}])]]
           {:event/seq (inc i) :event/at (inc i) :event/source :files :event/type type :event/data data}))))

(deftest at-once-equals-replay
  (is (= #{} (named (p/graph []))))
  (dotimes [_ 1500]
    (let [log  (any-log (inc (rand-int 40)))
          n    (rand-int (count log))
          full (named (p/replay p/empty-db log))]
      (is (= full (named (p/graph log))) (pr-str log))
      (is (= full (named (p/replay (p/graph (subvec log 0 n)) (subvec log n)))) "and it goes on from there"))))

;; --- trimming ----------------------------------------------------------------

(defn- visible
  "What a user can tell apart: entity ids and unobserved stubs do not count."
  [db]
  {:resources (into {} (map (fn [[id e]]
                              [id (update (dissoc (d/pull db '[*] e) :db/id) :resource/tags set)]))
                    (d/q '[:find ?id ?e :where [?e :resource/kind] [?e :resource/id ?id]] db))
   :edges     (edges db)})

(defn- random-log
  "Only what the app can produce: users act on resources that are on the graph."
  [n]
  (loop [log [] db p/empty-db]
    (if (= n (count log))
      log
      (let [ids    ["f:a" "f:b" "f:c" "f:d"]
            on     (for [{e :e} (d/datoms db :aevt :resource/kind)]
                     (:resource/id (d/entity db e)))
            id     (rand-nth ids)
            target (when (seq on) (rand-nth on))
            seen?  (= :present (:resource/state (pull db id)))
            [source type data]
            (case (rand-int (if target 9 1))
              (0 1 2 3) [:files :resource/observed
                         (second (observed id (rand-nth [{} {:file/size (rand-int 3)} {:file/path id}])
                                           (into #{} (repeatedly (rand-int 3) #(vector "in" (rand-nth ids))))))]
              (4 5)     (when seen? [:files :resource/removed {:resource/id id}])
              6         [:user (rand-nth [:knowledge/tagged :knowledge/untagged])
                         {:resource/id target :tag (rand-nth ["x" "y"])}]
              7         [:user (rand-nth [:knowledge/related :knowledge/unrelated])
                         {:from target :rel "r" :to (rand-nth on)}]
              8         [:user :knowledge/note-added
                         {:resource/id (str "note:" (count log)) :text "n" :about target}])
            event  (when type
                     (event/check {:event/seq (inc (count log)) :event/at (inc (count log))
                                   :event/source source :event/type type :event/data data}))]
        (if event
          (recur (conj log event) (p/replay db [event]))
          (recur log db))))))

(deftest trimming-never-changes-the-graph
  (dotimes [_ 150]
    (let [log     (random-log 40)
          cutoff  (+ 2 (rand-int 38))
          trimmed (p/trim log cutoff)
          ;; a second pass over an already trimmed log, later on
          again   (when trimmed (p/trim trimmed (min 40 (+ cutoff 5))))
          ;; the graph after each prefix, built one event at a time
          graphs  (fn [log] (mapv visible (reductions #(p/replay %1 [%2]) p/empty-db log)))
          full    (graphs log)]
      (doseq [t (remove nil? [trimmed again])]
        (event/check (first t))
        (let [short (graphs t)
              upto  #(max (:event/seq (t (dec %))) (get-in t [0 :event/data :through]))]
          (is (every? #(= (short %) (full (upto %))) (range (p/earliest t) (inc (count t))))
              (pr-str cutoff log)))
        (is (= (filter #(= :user (:event/source %)) log)
               (filter #(= :user (:event/source %)) t)))
        (is (= (count log) (+ (dec (count t)) (get-in t [0 :event/data :dropped]))))))))

(deftest nothing-to-trim
  (is (nil? (p/trim [] 100)))
  (is (nil? (p/trim (events (observed "f:a" {} #{})) 9999)) "the newest event stays")
  (is (= 0 (p/earliest [])))
  (is (= 1 (p/earliest (events (observed "f:a" {} #{}))))))
