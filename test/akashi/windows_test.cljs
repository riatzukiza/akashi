(ns akashi.windows-test
  "Several windows over the one session, without Electron."
  (:require [akashi.main.feeds :as feeds]
            [akashi.main.session :as session]
            [akashi.main.views :as views]
            [akashi.patch :as patch]
            [akashi.projection :as projection]
            [cljs.reader :as reader]
            [cljs.test :refer [async deftest is testing]]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-posh.core :as rp]))

(defn- note [n text]
  {:event/seq n :event/at n :event/source :user :event/type :knowledge/note-added
   :event/data {:resource/id (str "note:" n) :text text}})

(def ^:private shown (atom {}))    ; {window {feed-id value}}, as the windows would have it
(def ^:private messages (atom [])) ; [window feed-ids]

(defn- receive! [window patches]
  (swap! messages conj [window (set (keys patches))])
  (doseq [[id p] (reader/read-string (pr-str patches))]
    (swap! shown update-in [window id] patch/patch p)))

;; core registers the real ones, which need Electron
(rf/reg-fx :resource/look-up
           (fn [{:keys [id on-result]}] (rf/dispatch (conj on-result {:text (str "live " id)}))))
(rf/reg-fx :window/open (fn [_]))
(rf/reg-fx :command/execute (fn [_]))

(defn- start! [events]
  (rp/connect! session/conn)
  (reset! shown {})
  (reset! messages [])
  (feeds/connect! receive!)
  (session/load! (constantly events)))

(defn- settled [] (js/Promise. (fn [resolve] (js/setTimeout resolve 150))))

(deftest any-moment-is-the-same-as-a-full-replay
  (async done
    (let [events (mapv #(if (and (> % 1000) (zero? (mod % 3)))
                          (assoc (note % "") :event/type :knowledge/note-removed
                                 :event/data {:resource/id (str "note:" (- % 1000))})
                          (note % (str "text " %)))
                       (range 1 2501))
          graph  #(set (map (juxt :a :v) (d/datoms % :eavt)))]
      (.then (start! events)
             (fn []
               (doseq [n [2500 1 1000 999 2001 2000 1500 2500]]
                 (rf/dispatch-sync [:timeline/seek n])
                 (rf/dispatch-sync [:timeline/settle n])
                 (is (= (graph (projection/replay projection/empty-db (subvec events 0 n)))
                        (graph @session/conn))
                     (str "at " n)))
               (done))))))

(deftest reading-the-index-finds-what-a-query-would
  (let [seen (fn [n id edges]
               {:event/seq n :event/at n :event/source :files :event/type :resource/observed
                :event/data {:resource/id id :resource/kind :file :resource/label id
                             :attrs {} :edges edges}})
        db   (projection/replay projection/empty-db
                                [(seen 1 "a" #{["in" "b"] ["in" "never seen"]})
                                 (seen 2 "b" #{["in" "a"]})
                                 (seen 3 "c" #{["in" "b"]})
                                 {:event/type :resource/removed :event/data {:resource/id "b"}}
                                 (update (note 5 "n") :event/data assoc :about "c")])]
    (is (= 3 (count (views/nodes db))))
    (is (= (d/q '[:find ?id ?kind ?label ?state
                  :where [?e :resource/kind ?kind] [?e :resource/id ?id]
                         [?e :resource/label ?label] [?e :resource/state ?state]] db)
           (set (views/nodes db))))
    (is (= 4 (count (views/edges db))))
    (is (= (d/q '[:find ?key ?from ?to ?rel ?origin
                  :where [?e :edge/id ?key]
                         [?e :edge/from ?a] [?a :resource/id ?from]
                         [?e :edge/to ?b] [?b :resource/id ?to]
                         [?e :edge/rel ?rel] [?e :edge/origin ?origin]] db)
           (set (views/edges db))))))

(deftest resolved-threads-are-settled-with-their-comments
  (let [seen (fn [n id state edges]
               {:event/seq n :event/at n :event/source :github :event/type :resource/observed
                :event/data {:resource/id id :resource/kind :thread :resource/label id
                             :attrs (if state {:github/state state} {}) :edges edges}})
        log  [(seen 1 "t1" "resolved" #{["on" "pr"]}) (seen 2 "t2" "unresolved" #{["on" "pr"]})
              (seen 3 "c1" nil #{["on" "t1"]}) (seen 4 "c2" nil #{["on" "t2"]})
              (seen 5 "x" nil #{["about" "t1"]})]
        db   (projection/replay projection/empty-db log)]
    (is (= #{"t1" "c1"} (views/settled db)))
    (is (= #{} (views/settled (projection/replay db [(seen 6 "t1" "unresolved" #{["on" "pr"]})])))
        "reopened")))

(defn- steps
  "Runs each function once the effects of the one before have reached the windows."
  [done fs]
  (-> (reduce (fn [p f] (.then p (fn [] (f) (settled)))) (js/Promise.resolve) fs)
      (.catch #(is (nil? %)))
      (.then (fn [] (feeds/close! 1) (feeds/close! 2) (done)))))

(deftest windows-share-one-session
  (async done
    (steps done
      [#(do (start! [(note 1 "a") (note 2 "b")])
            (feeds/watch! 1 1 [:scene])
            (feeds/watch! 1 2 [:selected])
            (feeds/watch! 2 1 [:inspector])
            (feeds/watch! 2 2 [:timeline])
            (feeds/watch! 2 3 [:inspection]))
       #(do (is (= #{"note:1" "note:2"} (set (keys (get-in @shown [1 1 :nodes])))))
            (is (nil? (get-in @shown [2 1])))
            (is (= 2 (get-in @shown [2 2 :total])))
            (rf/dispatch [:resource/select "note:1"]))
       #(testing "a click in one shows in the other"
          (is (= "note:1" (get-in @shown [1 2])))
          (is (= "a" (get-in @shown [2 1 :entity :note/text])))
          (is (= "live note:1" (get-in @shown [2 3 :text])))
          (rf/dispatch [:events/recorded [(note 3 "c")]]))
       #(testing "news reaches every window"
          (is (contains? (get-in @shown [1 1 :nodes]) "note:3"))
          (is (= 3 (get-in @shown [2 2 :total])))
          (rf/dispatch [:timeline/seek 1]))
       #(testing "and so does a look at the past"
          (is (= #{"note:1"} (set (keys (get-in @shown [1 1 :nodes])))))
          (is (true? (get-in @shown [2 2 :past?])))
          (rf/dispatch [:events/recorded [(note 4 "d")]]))
       #(testing "which stands still while the log grows"
          (is (= #{"note:1"} (set (keys (get-in @shown [1 1 :nodes])))))
          (is (= 4 (get-in @shown [2 2 :total])))
          (rf/dispatch [:timeline/live]))
       #(is (= 4 (count (get-in @shown [1 1 :nodes]))))])))

(deftest changes-arrive-together-and-only-where-watched
  (async done
    (steps done
      [#(do (start! [(note 1 "a")])
            (feeds/watch! 1 1 [:search])
            (feeds/watch! 1 2 [:selected])
            (feeds/watch! 2 1 [:kind-counts])
            (rf/dispatch-sync [:filter/search "a"])
            (rf/dispatch-sync [:resource/select "note:1"]))
       #(do (reset! messages [])
            (rf/dispatch [:problems/focus [:cause "x"]]))
       #(do (is (= [[1 #{1 2}]] @messages))
            (feeds/unwatch! 1 1)
            (reset! messages [])
            (rf/dispatch [:filter/search "b"]))
       #(do (is (= [] @messages))
            (testing "a reloaded page gets everything again"
              (feeds/close! 2)
              (feeds/watch! 2 1 [:kind-counts])))
       #(is (= [[2 #{1}]] @messages))])))

(deftest a-code-reload-keeps-windows-going
  (async done
    (steps done
      [#(do (start! [(note 1 "a")])
            (feeds/watch! 1 1 [:scene]))
       #(do (reset! messages [])
            (feeds/restart! (fn [] (rf/dispatch-sync [:graph/replay]))))
       #(do (is (= [] @messages))
            (rf/dispatch [:events/recorded [(note 2 "b")]]))
       #(is (= 2 (count (get-in @shown [1 1 :nodes]))))])))

(deftest panels-move-out-and-back
  (async done
    (steps done
      [#(do (start! [])
            (feeds/watch! 1 1 [:detached])
            (rf/dispatch [:panel/detach :inspector])
            (rf/dispatch [:panel/detach :graph]))
       #(do (is (= #{:inspector} (get-in @shown [1 1])))
            (rf/dispatch [:panel/attach :inspector]))
       #(is (= #{} (get-in @shown [1 1])))])))

(deftest windows-only-reach-what-is-meant-for-them
  (is (thrown-with-msg? js/Error #"No such view" (feeds/watch! 1 1 [:events])))
  (is (not (session/from-windows :command/done)))
  (is (not (session/from-windows :session/start))))
