(ns akashi.disk-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.disk :as disk]
            [akashi.main.index :as index]
            [akashi.projection :as projection]
            [cljs.test :refer [async deftest is use-fixtures]]
            [akashi.main.session :as session]
            [datascript.core :as d]
            [re-frame.core :as rf]))

(def ^:private dir (atom nil))
(defn- file [] (path/join @dir "graph.db"))

(use-fixtures :each
  {:before #(reset! dir (fs/mkdtempSync (path/join (os/tmpdir) "akashi-disk-")))
   :after  #(do (disk/close!) (fs/rmSync @dir #js {:recursive true}))})

(defn- seen [n id label & edges]
  {:event/seq n :event/at (* 10 n) :event/source :files :event/type :resource/observed
   :event/data {:resource/id id :resource/kind (if (even? n) :file :directory) :resource/label label
                :attrs {:file/path (str "/" id) :file/size n :file/hidden? (even? n)} :edges (set edges)}})
(defn- gone [n id] {:event/seq n :event/at (* 10 n) :event/source :files :event/type :resource/removed :event/data {:resource/id id}})

(def ^:private log
  "More than fits in a few pages, with some of everything."
  (-> (into [(seen 1 "dir:0" "a \"quoted\" \\ name")]
            (for [n (range 2 3000)]
              (if (and (zero? (mod n 7)) (> n 100))
                (gone n (str "f" (- n 50)))
                (seen n (str "f" n) (str "file " n) ["in" "dir:0"] ["links to" (str "f" (quot n 2))] ["links to" (str "missing" (mod n 5))]))))
      (into [{:event/seq 3000 :event/at 30000 :event/source :user :event/type :knowledge/note-added :event/data {:resource/id "note:1" :text "A \"note\"" :about "f9"}}
             {:event/seq 3001 :event/at 30010 :event/source :user :event/type :knowledge/tagged :event/data {:resource/id "f9" :tag "x"}}])))

(defn- facts
  "All that is known, without numbers of entities, which depend on how it was made."
  [db]
  (let [id (fn [e] (let [{:resource/keys [id] k :edge/id} (d/entity db e)] (or id k)))]
    (set (for [{:keys [e a v]} (d/datoms db :eavt)] [(id e) a (if (#{:edge/from :edge/to} a) (id v) v)]))))

(defn- on [db events]
  (reduce (fn [db batch] (let [report (d/with db (projection/tx batch))] (disk/note! report) (:db-after report)))
          db (partition-all 100 events)))

(defn- again [] (disk/open! (file)) (disk/saved log 4000))

(deftest comes-back-as-it-was
  (disk/open! (file))
  (is (nil? (disk/saved log 4000)) "nothing there yet")
  (let [db (projection/graph log)]
    (disk/save! db (peek log) {})
    (let [{:keys [position index] found :db} (again)]
      (is (= (count log) position))
      (is (= (facts db) (facts found)))
      (is (= (index/build db) index) "and what windows draw")
      (is (= #{["A \"note\""]} (d/q '[:find ?t :where [?n :note/text ?t] [?l :edge/from ?n] [?l :edge/to ?f] [?f :resource/id "f9"]] found))))
    (is (= 0600 (bit-and 0777 (.-mode (fs/statSync (file))))) "only for you")))

(deftest only-what-is-new
  (disk/open! (file))
  (let [half (subvec log 0 1500)]
    (disk/save! (projection/graph half) (peek half) {})
    (loop [n 1500 db (:db (again)) round 0]
      (if (< n (count log))
        (let [to (min (count log) (+ n 260)) batch (subvec log n to)
              db (on db batch)]
          (disk/save! db (peek batch) {:sweep? true})
          (let [fresh (projection/graph (subvec log 0 to))]
            (is (= (facts fresh) (facts db)) (str "still readable after " to ", though most of it is only on disk"))
            (if (even? round)
              (recur to db (inc round)) ; on from what is in memory, or from a new start
              (let [{:keys [position index] found :db} (again)]
                (is (= to position))
                (is (= (index/build fresh) index) (str "after " to))
                (recur to found (inc round))))))
        (is (= (facts (projection/graph log)) (facts db)))))))

(deftest unused-pages-go
  (disk/open! (file))
  (disk/save! (projection/graph log) (peek log) {:sweep? true})
  (let [pages #(.-n ^js (@#'disk/one "select count(*) n from pages"))
        n     (pages)
        db    (reduce (fn [db i]
                        (let [e (seen (+ 4000 i) (str "f" (+ 10 (* 31 i))) (str "again " i) ["in" "dir:0"]) db (on db [e])]
                          (disk/save! db e {}) db))
                      (:db (again)) (range 30))]
    (is (< (+ n 30) (pages)))
    (@#'disk/sweep!)
    (is (< (pages) (+ n 10)))
    (let [before (facts db) {found :db} (do (disk/open! (file)) (disk/saved (conj log (assoc (seen 4029 "x" "x") :event/at 7)) 4000))]
      (is (= 30 (count (filter (fn [[_ a v]] (and (= :resource/label a) (re-find #"^again" (str v)))) before))))
      (is (= before (facts db)) "what is in use stays")
      (is (nil? found) "and a log where that event was at another time isn't this one's"))))

(deftest of-another-log-or-damaged
  (disk/open! (file))
  (disk/save! (projection/graph log) (peek log) {})
  (let [with (fn [events] (disk/open! (file)) (:position (disk/saved events 4000)))
        more (conj log (seen 3002 "new" "new"))]
    (is (= (count log) (with more)) "a longer one is fine")
    (is (nil? (do (disk/open! (file)) (disk/saved more 0))) "unless it is too much longer")
    (is (nil? (with (subvec log 0 2000))) "a shorter one isn't")
    (is (nil? (with (assoc-in log [(dec (count log)) :event/at] 1))) "nor one that went another way")
    (let [marker {:event/seq 0 :event/at 1 :event/source :log :event/type :log/trimmed :event/data {:through 3001 :dropped 3000}}]
      (is (= 2 (with [marker (log 2998) (seen 3002 "new" "new")])) "what was trimmed since is still in it")))
  (disk/close!)
  (fs/writeFileSync (file) "this is no database, but long enough to look at it as one")
  (disk/open! (file))
  (is (nil? (disk/saved log 4000)) "a damaged one is made anew")
  (disk/save! (projection/graph log) (peek log) {})
  (is (= (count log) (:position (again)))))

(deftest ids-of-links
  (doseq [[a b c] [["a" "in" "b"] ["a\"b" "in" "c"] ["a\\b" "in" "c"] ["a\nb" "in" "c"] ["é\u2028" "is a" "ü"] ["" "" ""]]]
    (is (= (pr-str [:observed a b c]) (projection/edge-id :observed a b c)))))

(deftest the-app-goes-on-from-it
  (async done
    (disk/open! (file))
    (let [half  (subvec log 0 2000)
          built (atom 0)
          build projection/graph]
      (disk/save! (projection/graph half) (peek half) {})
      (disk/open! (file))
      (session/on-change! ::disk disk/note!)
      (set! projection/graph (fn [events] (swap! built inc) (build events)))
      (-> (session/load! (constantly log) disk/saved)
          (.then (fn []
                   (let [same? (fn [n] (= (facts (build (subvec log 0 n))) (facts @session/graph)))
                         save! #(do (session/forget-earlier!) (disk/save! @session/graph (peek log) {:sweep? true}))]
                     (is (zero? @built) "only the events since were played")
                     (is (same? (count log)))
                     (is (= (index/build (build log)) (index/of @session/graph)))
                     (save!)
                     (doseq [n [2500 10 2999]]
                       (rf/dispatch-sync [:timeline/seek n])
                       (rf/dispatch-sync [:timeline/settle n])
                       (is (same? n) (str "the past can still be looked at, at " n)))
                     (rf/dispatch-sync [:timeline/live])
                     (is (same? (count log)))
                     (save!)
                     (let [{:keys [position index db]} (again)]
                       (is (= (count log) position))
                       (is (= (facts (build log)) (facts db)))
                       (is (= (index/build (build log)) index))))))
          (.catch (fn [e] (is (nil? e))))
          (.then (fn [] (set! projection/graph build) (session/on-change! ::disk identity) (done)))))))

(deftest a-save-that-fails-changes-nothing
  (disk/open! (file))
  (let [half (subvec log 0 1500) put @#'disk/put-pages!]
    (disk/save! (projection/graph half) (peek half) {})
    (let [db (projection/graph log)]
      (set! disk/put-pages! (fn [waiting] (put waiting) (throw (js/Error. "disk full"))))
      (is (thrown-with-msg? js/Error #"disk full" (disk/save! db (peek log) {})))
      (set! disk/put-pages! put)
      (let [{:keys [position index]} (do (disk/open! (file)) (disk/saved log 4000))]
        (is (= 1500 position))
        (is (= (index/build (projection/graph half)) index))))
    (let [db (projection/graph log)]
      (set! disk/put-pages! (fn [_] (throw (js/Error. "disk full"))))
      (is (thrown? js/Error (disk/save! db (peek log) {})))
      (set! disk/put-pages! put)
      (disk/save! db (peek log) {:sweep? true})
      (let [{:keys [index] found :db} (again)]
        (is (= (facts db) (facts found)) "the next time it is all written")
        (is (= (index/build db) index))))))
