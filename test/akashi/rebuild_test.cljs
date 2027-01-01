(ns akashi.rebuild-test
  "Making the graph anew while the app goes on."
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.log :as log]
            [akashi.main.disk :as disk]
            [akashi.main.index :as index]
            [akashi.main.known :as known]
            [akashi.main.old-log :as old-log]
            [akashi.main.partial :as partial]
            [akashi.main.rebuild :as rebuild]
            [akashi.main.session :as session]
            [akashi.main.store :as store]
            [akashi.projection :as projection]
            [cljs.reader :as reader]
            [cljs.test :refer [async deftest is use-fixtures]]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(def ^:private dir (atom nil))
(defn- in [file] (path/join @dir file))

(use-fixtures :each
  {:before #(reset! dir (fs/mkdtempSync (path/join (os/tmpdir) "akashi-rebuild-")))
   :after  (fn []
             (async done
               (store/listen! nil)
               ;; the session must not go on with a log that is closed
               (-> (session/load! (constantly (log/in-memory [])))
                   (.finally (fn []
                               (store/close!)
                               (disk/close!)
                               (fs/rmSync @dir #js {:recursive true})
                               (done))))))})

(defn- facts
  "All that is known, without numbers of entities."
  [db]
  (let [id (fn [e] (let [{:resource/keys [id] k :edge/id} (d/entity db e)] (or id k)))]
    (set (for [{:keys [e a v]} (d/datoms db :eavt)] [(id e) a (if (#{:edge/from :edge/to} a) (id v) v)]))))

(defn- file [n & [label]]
  (store/snapshot (str "file:/f" n) :file (or label (str "file " n)) {:file/path (str "/f" n)} [["in" "dir:/"] ["links to" (str "file:/f" (quot n 2))]]))

(defn- fill! []
  (store/emit! :user [[:workspace/root-added {:path "/"}]])
  (store/reconcile! :files (cons (store/snapshot "dir:/" :directory "/" {:file/path "/"} []) (map file (range 1 900))))
  (store/reconcile! :git (for [n (range 300)] (store/snapshot (str "commit:/#" n) :commit (str "commit " n) {:git/sha (str n)} [["touches" (str "file:/f" n)]])))
  (store/update! :files [(file 5 "changed") (file 6 "changed")] ["file:/f7" "file:/f8"])
  (store/emit! :user [[:knowledge/tagged {:resource/id "file:/f5" :tag "x"}] [:knowledge/tagged {:resource/id "file:/f9" :tag "y"}]
                      [:knowledge/note-added {:resource/id "note:1" :text "A \"note\"" :about "file:/f6"}]
                      [:knowledge/untagged {:resource/id "file:/f9" :tag "y"}]
                      [:knowledge/related {:from "file:/f5" :rel "like" :to "file:/f6"}]]))

(defn- all-of-it [] (projection/graph (store/events)))
(defn- until [f]
  (let [start (js/Date.now)]
    (js/Promise. (fn [resolve reject]
                   ((fn step []
                      (cond (f) (resolve nil)
                            (< 10000 (- (js/Date.now) start)) (reject (js/Error. "This never came true"))
                            :else (js/setTimeout step 5))))))))
(defn- job [job told & args] (apply (get rebuild/jobs job) #(swap! told conj (js->clj % :keywordize-keys true)) args))
(defn- take-over! [f file dir] ((get rebuild/jobs "take over") f file dir))
(defn- written [told] (reader/read-string (some :written told)))

(deftest a-part-becomes-all-of-it
  (async done
    (store/open! (in "journal"))
    (fill!)
    (let [shown (atom []) told (atom [])
          {:keys [take! written! complete! stop!]} (partial/start! (in "journal-known.db") #(swap! shown conj [%1 %2]) {:at-first 200 :slice 0})]
      (-> (until #(<= 1000 (or (second (peek @shown)) 0)))
          (.then (fn []
                   (is (< 2 (count @shown)) "it grew")
                   (is (apply < (map second @shown)))
                   (is (< (count (d/datoms (ffirst @shown) :aevt :git/sha)) 1) "files are of more use than commits")
                   ;; while it goes on
                   (store/listen! take!)
                   (store/update! :files [(file 10 "changed since") (file 2000)] ["file:/f11"])
                   (store/emit! :user [[:knowledge/untagged {:resource/id "file:/f5" :tag "x"}]])
                   (job "graph" told (in "journal") (in "made"))))
          (.then (fn []
                   (written! (written @told))
                   (let [db (first (peek @shown))]
                     (is (= "A \"note\"" (:note/text (d/entity db [:resource/id "note:1"]))) "and what the user wrote is there too")
                     (is (nil? (:resource/tags (d/entity db [:resource/id "file:/f5"]))) "as it is by now"))
                   (complete! (in "journal-known.db"))
                   (js/Promise. (fn [resolve] (js/setTimeout resolve 600)))))
          (.then (fn []
                   (is (= (facts (all-of-it)) (facts (first (peek @shown)))))
                   (stop!)
                   (stop!)))
          (.catch #(is (nil? (or (.-stack %) %))))
          (.finally done)))))

(deftest a-part-stays-small
  (async done
    (store/open! (in "journal"))
    (fill!)
    (let [shown (atom [])
          {:keys [complete! stop!]} (partial/start! (in "journal-known.db") #(swap! shown conj %2) {:at-first 200 :most 500 :slice 0})]
      (complete! (in "journal-known.db"))
      (-> (until #(<= 500 (or (peek @shown) 0)))
          (.then #(js/Promise. (fn [resolve] (js/setTimeout resolve 100))))
          (.then (fn [] (is (<= 500 (peek @shown) 600)) (stop!)))
          (.catch #(is (nil? (or (.-stack %) %))))
          (.finally done)))))

(deftest all-of-it-takes-the-place-of-the-part
  (async done
    (store/open! (in "journal"))
    (fill!)
    (let [told (atom []) before (atom nil)]
      (-> (session/load! store/log (constantly :later))
          (.then (fn []
                   (is (session/growing?))
                   (is (pos? (get-in @db/app-db [:log :latest])) "the log is there")
                   (is (empty? (d/datoms @session/graph :eavt)))
                   (session/show-part! (projection/graph (take 100 (store/events))) 99)
                   (store/listen! #(rf/dispatch-sync [:events/recorded %]))
                   (rf/dispatch-sync [:timeline/seek 3])
                   (is (nil? (:cursor @db/app-db)) "there is no past yet")
                   (rf/dispatch-sync [:resource/select "file:/f5"])
                   (job "graph" told (in "journal") (in "graph.db.partial"))))
          (.then (fn []
                   (reset! before (log/latest (store/log)))
                   ;; more than goes in at once, with more to come in between
                   (store/update! :files (for [n (range 3000 3400)] (file n)) ["file:/f12"])
                   (store/update! :files [(file 3001 "changed again")] ["file:/f3002"])
                   (disk/take! (in "graph.db") (in "graph.db.partial"))
                   (disk/saved-slowly (store/log) ##Inf)))
          (.then (fn [{:keys [position] :as found}]
                   (let [more (volatile! 0)]
                     (is (= @before position))
                     (session/complete! found (fn [report]
                                                (disk/note! report)
                                                (when (< (vswap! more inc) 4)
                                                  (store/update! :files [(file (+ 5000 @more))] [(str "file:/f" (+ 20 @more))])))))))
          (.then (fn []
                   (is (not (session/growing?)))
                   (is (= (facts (all-of-it)) (facts @session/graph)) "each event is in it once")
                   (is (= (index/build @session/graph) (select-keys (index/of @session/graph) [:nodes :edges :drawn :requires])))
                   (is (= "file:/f5" (:selected @db/app-db)) "you still look at the same")
                   (is (false? (fs/existsSync (in "graph.db.partial"))))
                   ;; and it goes on from there, on disk as well
                   (store/update! :files [(file 1 "at last")] [])
                   (is (= (facts (all-of-it)) (facts @session/graph)))
                   (let [log (store/log)]
                     (disk/save! @session/graph (log/event-at log (log/latest log)) {:sweep? true})
                     (disk/close!)
                     (disk/open! (in "graph.db"))
                     (let [{:keys [position db index]} (disk/saved log 0)]
                       (is (= (log/latest log) position))
                       (is (= (facts (all-of-it)) (facts db)))
                       (is (= (index/build db) index))))
                   (rf/dispatch-sync [:timeline/seek 3])
                   (is (= 3 (:cursor @db/app-db)))))
          (.catch #(is (nil? (or (.-stack %) %))))
          (.finally done)))))

(deftest an-old-log-can-be-looked-at-while-it-is-taken-over
  (async done
    (let [line   (fn [n id label] (pr-str {:event/seq n :event/at n :event/source :files :event/type :resource/observed
                                           :event/data (assoc (file n label) :resource/id id)}))
          gone   (fn [n id] (pr-str {:event/seq n :event/at n :event/source :files :event/type :resource/removed :event/data {:resource/id id}}))
          long   (apply str (repeat 3000 "x"))
          ;; in several parts
          lines  (concat (for [n (range 1 3001)] (line n (str "file:/f" n) long)) [(gone 3001 "file:/f1") (line 3002 "file:/f2" "changed")])
          shown  (atom nil) part (atom nil) done? (atom [])]
      (fs/writeFileSync (in "events.edn") (str (apply str (interpose "\n" lines)) "\n"))
      (fs/mkdirSync (in "journal.1.partial")) ; from a start that was cut short
      (-> (take-over!
           (fn [^js message]
             (if-let [file (.-known message)]
               (do (is (false? (fs/existsSync (in "journal.1.partial"))))
                   (reset! part (partial/start! file #(reset! shown %1) {:at-first 50})))
               (swap! done? conj [(.-done message) (.-of message) (some? @shown)])))
           (in "events.edn") (in "journal"))
          (.then (fn []
                   (is (some #(nth % 2) @done?) "before all was there")
                   (is (apply = (take 2 (last @done?))))
                   (is (known/usable? (in "journal-known.db") 3002))))
          (.then (fn []
                   ((:complete! @part) (in "journal-known.db"))
                   (old-log/clean-up! (in "journal"))
                   (store/open! (in "journal"))
                   (is (= 3002 (log/latest (store/log)) (:seq (known/position))) "nothing was left in a file beside it")
                   (is (= "changed" (:resource/label (store/resource "file:/f2"))))
                   (until #(and @shown (= 2999 (count (d/datoms @shown :aevt :resource/kind)))))))
          (.then (fn []
                   (is (= (facts (all-of-it)) (facts @shown)) "without what was removed since it was read")
                   ((:stop! @part))
                   (is (empty? (filter #(re-find #"partial" %) (fs/readdirSync @dir))))))
          (.catch #(is (nil? (or (.-stack %) %))))
          (.finally done)))))

(deftest what-is-known-catches-up-in-parts
  (async done
    (store/open! (in "journal"))
    (fill!)
    (store/reconcile! :deps (for [n (range 7000)] (store/snapshot (str "project:" n) :project (apply str "p" n (repeat 1500 "y")) {} [])))
    (store/close!)
    (is (not (store/far-behind? (in "journal"))))
    (is (not (store/far-behind? (in "other"))))
    (doseq [end ["" "-wal" "-shm"]] (fs/rmSync (str (in "journal-known.db") end) #js {:force true}))
    (is (store/far-behind? (in "journal")))
    (let [told (atom [])]
      (-> (job "catch up" told (in "journal"))
          (.then (fn []
                   (is (= (in "journal-known.db") (:known (first @told))))
                   (is (< 1 (count (filter :done @told))))
                   (is (apply = ((juxt :done :of) (peek @told))))
                   (is (not (store/far-behind? (in "journal"))))
                   (store/open! (in "journal"))
                   (is (= (log/latest (store/log)) (:seq (known/position))))
                   (is (= 7000 (count (store/resources-from :deps))))))
          (.catch #(is (nil? (or (.-stack %) %))))
          (.finally done)))))
