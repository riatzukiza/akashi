(ns akashi.store-test
  "The log on disk and what is known from it."
  (:require ["fs" :as fs]
            ["node:crypto" :as crypto]
            ["os" :as os]
            ["path" :as path]
            [akashi.log :as log]
            [akashi.main.known :as known]
            [akashi.main.old-log :as old-log]
            [akashi.main.store :as store]
            [akashi.projection :as projection]
            [cljs.test :refer [async deftest is testing use-fixtures]]
            [clio.extern.js.fs :as native]
            [clojure.string :as str]
            [datascript.core :as d]))

(def ^:private dir (atom nil))
(defn- in [& parts] (apply path/join @dir parts))

(use-fixtures :each
  {:before #(reset! dir (fs/mkdtempSync (path/join (os/tmpdir) "akashi-store-")))
   :after  #(do (store/close!) (fs/rmSync @dir #js {:recursive true}))})

(defn- file [id n & edges] (store/snapshot id :file id {:file/size n} edges))
(defn- seqs [] (mapv :event/seq (store/events)))
(defn- segment [] (let [folder (in "journal" (first (filter #(str/starts-with? % "generation-") (fs/readdirSync (in "journal")))))]
                    (path/join folder (last (sort (filter #(str/ends-with? % ".edn") (fs/readdirSync folder)))))))

(deftest what-comes-back-is-what-went-in
  (store/open! (in "journal"))
  (is (= [0 0 nil nil] [(log/latest (store/log)) (log/earliest (store/log)) (log/event-at (store/log) 1) (store/resource "x:1")]))
  (let [before   (js/Date.now)
        recorded (into (store/emit! :user [[:workspace/root-added {:path "/é"}] [:workspace/root-added {:path "/b"}]])
                       (store/reconcile! :files [(file "file:/b" 1 ["in" "file:/"])]))]
    (is (= recorded (store/events)))
    (is (every? #(<= before (:event/at %) (js/Date.now)) recorded) "a number, to the millisecond")
    (is (= [:user :user :files] (map :event/source recorded)))
    (is (= 0700 (bit-and 0777 (.-mode (fs/statSync (in "journal"))))) "only for you")
    (is (= 0600 (bit-and 0777 (.-mode (fs/statSync (in "journal-known.db"))))))
    (store/emit! :user [[:workspace/root-removed {:path "/b"}]])
    (testing "and after a restart"
      (store/open! (in "journal"))
      (is (= [1 2 3 4] (seqs)))
      (is (= #{"/é"} (store/roots)))
      (is (= ["/b" "/é"] (vec (log/roots-at (store/log) 2))) "the folders of an earlier moment")
      (is (= (assoc (file "file:/b" 1 ["in" "file:/"]) :source :files) (store/resource "file:/b"))))))

(deftest a-torn-write-is-set-aside
  (store/open! (in "journal"))
  (store/emit! :user [[:workspace/root-added {:path "/a"}]])
  (store/close!)
  (fs/appendFileSync (segment) "{:event/id \"half")
  (store/open! (in "journal"))
  (store/emit! :user [[:workspace/root-removed {:path "/a"}]])
  (is (= [1 2] (seqs)))
  (store/close!)
  (fs/writeFileSync (segment) (str/replace (fs/readFileSync (segment) "utf8") "/a" "/x"))
  (is (thrown-with-msg? js/Error #"differs" (store/open! (in "journal"))) "damage is reported")
  (is (not (store/open?))))

(deftest what-is-known-catches-up
  (store/open! (in "journal"))
  (store/reconcile! :files [(file "file:/a" 1) (file "file:/b" 1)])
  (store/close!)
  (fs/copyFileSync (in "journal-known.db") (in "before"))
  (store/open! (in "journal"))
  (store/reconcile! :files [(file "file:/b" 2) (file "file:/c" 1)])
  (store/close!)
  (let [check (fn [why]
                (store/open! (in "journal"))
                (is (= {"file:/b" 2 "file:/c" 1} (into {} (map (juxt :resource/id (comp :file/size :attrs))) (store/resources-from :files))) why)
                (is (= [1 3] (sort (log/mentions (store/log) "file:/a" 9 9))) why)
                (is (nil? (store/reconcile! :files [(file "file:/b" 2) (file "file:/c" 1)])) why)
                (store/close!))]
    (fs/copyFileSync (in "before") (in "journal-known.db"))
    (check "after a crash between the two")
    (fs/rmSync (in "journal-known.db"))
    (check "when it is gone")
    (fs/writeFileSync (in "journal-known.db") "this is no database, but long enough to look at it as one")
    (check "when it is damaged")
    (fs/rmSync (in "journal") #js {:recursive true})
    (store/open! (in "journal"))
    (is (empty? (store/resources-from :files)) "and it isn't taken for that of another log")))

(deftest a-failed-write-is-finished
  (store/open! (in "journal"))
  (store/emit! :user [[:workspace/root-added {:path "/a"}]])
  (let [append native/append-locked-text!
        failed (fn [write] (set! native/append-locked-text! (fn [lock text] (set! native/append-locked-text! append) (write lock text) (throw (js/Error. "no space")))))]
    (failed (fn [_ _]))
    (store/emit! :user [[:workspace/root-added {:path "/b"}] [:workspace/root-added {:path "/c"}]])
    (failed (fn [lock text] (append lock (subs text 0 (+ 20 (str/index-of text "\n"))))))
    (store/emit! :user [[:workspace/root-added {:path "/d"}] [:workspace/root-added {:path "/e"}]])
    (is (= [1 2 3 4 5] (seqs)))
    (is (= #{"/a" "/b" "/c" "/d" "/e"} (store/roots)))))

(deftest a-version-changes-with-what-a-source-told
  (store/open! (in "journal"))
  (let [versions (fn [] (mapv store/version [:files :git]))
        v0 (versions)
        v1 (do (store/reconcile! :files [(file "file:/a" 1)]) (versions))
        v2 (do (store/reconcile! :files [(file "file:/a" 1)]) (versions))
        v3 (do (store/update! :git [(file "file:/a" 1)] nil) (versions))]
    (is (= [false true] (map = v0 v1)))
    (is (= v1 v2) "nothing new")
    (is (= [false false] (map = v2 v3)) "one that another source took over is no longer the first's")
    (is (= [] (store/unclaimed :files [(file "file:/a" 1)])))
    (is (= 1 (count (store/unclaimed :git [(file "file:/a" 1)]))))))

(deftest only-what-is-asked-for
  (store/open! (in "journal"))
  (store/reconcile! :github (for [[id kind repo to] [["pr:a#1" :pull-request "a" "commit:/c#1"] ["pr:b#1" :pull-request "b" "commit:/c#2"]
                                                     ["comment:a" :comment "a" "pr:a#1"] ["person:x" :person nil "person:y"]]]
                              (store/snapshot id kind (str "the " id) {:github/repo repo} [["to" to]])))
  (store/reconcile! :git [(store/snapshot "branch:/c#m" :branch "m" {:git/repo "/c"} [["points to" "commit:/c#3"]])])
  (is (= ["comment:a" "pr:a#1"] (map :resource/id (store/of-repo :github "a"))))
  (is (= [["branch:/c#m" :git]] (map (juxt :resource/id :source) (store/of-repo :git "/c"))))
  (is (= ["pr:a#1" "pr:b#1"] (map :resource/id (store/resources-from :github [:pull-request])) (sort (store/ids-from :github [:pull-request]))))
  (is (= [[:person "person:x" "the person:x"]] (store/labels-from :github [:person :note])))
  (is (= #{"commit:/c#1" "commit:/c#2"} (set (store/commits-from :github))))
  (is (= [] (store/commits-from :git)) "only what others lead to")
  (is (= [true false] (map store/any-from? [:git :race]))))

(deftest half-a-character-is-no-news-each-time
  (store/open! (in "journal"))
  (let [cut (store/snapshot "x:1" :note (subs "ab😀" 0 3) {:note/text {"😀\uD83D" [nil #{"\uDE00"}]}} [])]
    (is (= 1 (count (store/reconcile! :emacs [cut]))))
    (is (nil? (store/reconcile! :emacs [cut])))
    (is (= "ab\uFFFD" (:resource/label (store/resource "x:1"))))))

(defn- any-value [depth]
  (let [n (rand-int 4) more #(any-value (dec depth))]
    (case (if (zero? depth) (+ 4 (rand-int 4)) (rand-int 8))
      0 (into {} (repeatedly n (fn [] [(rand-nth ["a" "b" :a :b/c]) (more)])))
      1 (into #{} (repeatedly n more))
      (2 3) (vec (repeatedly n more))
      4 (rand-nth [nil true false])
      5 (rand-nth [0 1 -1 1.5 1e20 1798783200000])
      6 (rand-nth ["" "a" "b" "ab" "ba" "1" "nil"])
      7 (rand-nth [:a :b :a/b :b/c]))))

(deftest a-sum-tells-values-apart
  (let [values (into #{} (repeatedly 30000 #(any-value 3)))]
    (is (= (count values) (count (into #{} (map known/sum) values))))
    (is (every? js/Number.isSafeInteger (map known/sum values)))
    (is (= (known/sum {:a 1 :b #{1 2 3}}) (known/sum (array-map :b #{3 2 1} :a 1))) "whatever the order")))

;; --- a log from before it was a journal -----------------------------------------

(defn- old-events
  "As an old log may have them: days of news of a few things, and things you did."
  [n days]
  (let [now (js/Date.now) day (* 24 60 60 1000)]
    (mapv (fn [i]
            (let [id (str "file:/" (rand-int 60)) [source type data]
                  (case (rand-int 12)
                    0 [:user :knowledge/tagged {:resource/id id :tag "t"}]
                    1 [:user :knowledge/note-added {:resource/id (str "note:" i) :text "x\ny" :about id}]
                    2 [:user :workspace/root-added {:path (str "/" (rand-int 5))}]
                    (3 4) [:files :resource/removed {:resource/id id}]
                    [(rand-nth [:files :git]) :resource/observed (file id i ["in" (str "file:/" (rand-int 60))])])]
              {:event/seq i :event/at (js/Math.round (- now (* day days (- 1 (/ i n))))) :event/source source :event/type type :event/data data}))
          (range 1 (inc n)))))

(defn- write-old! [events & [end]]
  (fs/writeFileSync (in "events.edn") (str (str/join "\n" (map pr-str events)) "\n" end)))

(defn- known-of
  "How it was worked out before: a fold over all events."
  [events]
  (reduce (fn [m {:event/keys [type source data]}]
            (case type
              :resource/observed    (assoc m (:resource/id data) (assoc data :source source))
              :knowledge/note-added (assoc m (:resource/id data) {:resource/id (:resource/id data) :resource/kind :note :source source})
              (:resource/removed :knowledge/note-removed) (dissoc m (:resource/id data))
              m))
          {} events))

(defn- facts [db]
  (let [id (fn [e] (let [{:resource/keys [id] k :edge/id} (d/entity db e)] (or id k)))]
    (set (for [{:keys [e a v]} (d/datoms db :eavt)] [(id e) a (if (#{:edge/from :edge/to} a) (id v) v)]))))

(defn- sha [f] (-> (crypto/createHash "sha256") (.update (fs/readFileSync f)) (.digest "hex")))

(deftest an-old-log-is-taken-over
  (async done
    (let [old (old-events 3000 20)]
      (write-old! old "{:event/seq 3001, :event/a")
      (let [before (sha (in "events.edn"))]
        (fs/mkdirSync (in "journal.partial")) ; of a start that was cut short
        (-> (old-log/take-over! (in "events.edn") (in "journal"))
            (.then (fn [n]
                     (is (= 3000 n))
                     (store/open! (in "journal"))
                     (is (= old (store/events)))
                     (is (= before (sha (in "events.edn"))) "which is still as it was")
                     (is (= (known-of old) (into {} (map (juxt :resource/id identity)) (mapcat store/resources-from [:files :git :user]))))
                     (is (= ["events.edn" "journal" "journal-known.db"] (sort (remove #(re-find #"-(wal|shm)$" %) (fs/readdirSync @dir)))))
                     (old-log/take-over! (in "events.edn") (in "journal"))))
            (.then #(is (nil? %) "only once"))
            (.catch #(is (nil? %)))
            (.finally done))))))

(deftest one-that-was-trimmed-or-is-damaged
  (async done
    (let [old (into [{:event/seq 0 :event/at 5 :event/source :log :event/type :log/trimmed :event/data {:through 1500 :dropped 1000}}]
                    (drop 1000) (old-events 3000 20))]
      (write-old! old)
      (-> (old-log/take-over! (in "events.edn") (in "journal"))
          (.then (fn []
                   (store/open! (in "journal"))
                   (is (= (range 1 2002) (seqs)) "numbered anew")
                   (is (= 501 (log/earliest (store/log))))
                   (is (= (map :event/data (rest old)) (map :event/data (rest (store/events)))))
                   (fs/writeFileSync (in "events.edn") "{:event/seq 1}\n{:broken\n")
                   (old-log/take-over! (in "events.edn") (in "other"))))
          (.then #(is false "damage gets through") (fn [e] (is (re-find #"line 2" (.-message e)))))
          (.then (fn []
                   (write-old! [{:event/seq 1 :event/at 1 :event/source :files :event/type :resource/observed :event/data {:resource/id "x"}}])
                   (old-log/take-over! (in "events.edn") (in "other"))))
          (.then #(is false "what is no event gets through") (fn [_] (is (not (fs/existsSync (in "other"))))))
          (.catch #(is (nil? %)))
          (.finally done)))))

(deftest old-history-goes-when-it-is-opened
  (async done
    (let [old (old-events 5000 60) cutoff (- (js/Date.now) (* 30 24 60 60 1000))
          through (count (take-while #(< (:event/at %) cutoff) old))]
      (write-old! old)
      (-> (old-log/take-over! (in "events.edn") (in "journal"))
          (.then (fn []
                   (store/open! (in "journal"))
                   (let [log (store/log) left (store/events) known (known-of old)
                         kept (filter #(<= (:event/seq %) through) left)]
                     (is (< (- through 2) (log/earliest log) (+ through 2)))
                     (is (< (count kept) (/ through 2)))
                     (is (= (drop through old) (drop (count kept) left)) "nothing newer is touched")
                     (is (= (filter #(= :user (:event/source %)) old) (filter #(= :user (:event/source %)) left)) "nor what you did")
                     (doseq [n [through (+ through 100) 5000]]
                       (is (= (facts (projection/graph (take n old))) (facts (projection/graph (log/upto log n)))) (str "the graph at " n)))
                     (is (= known (into {} (map (juxt :resource/id identity)) (mapcat store/resources-from [:files :git :user]))))
                     (is (every? #(log/event-at log %) (log/mentions log "file:/1" 5000 5000)) "no mention of what is gone")
                     (let [files (js->clj (fs/readdirSync (in "journal")))]
                       (store/open! (in "journal"))
                       (is (= files (js->clj (fs/readdirSync (in "journal")))) "too little to be worth another time")
                       (is (= 5001 (:event/seq (first (store/emit! :user [[:workspace/root-added {:path "/z"}]])))) "numbering continues")))))
          (.catch #(is (nil? %)))
          (.finally done)))))
