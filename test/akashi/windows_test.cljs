(ns akashi.windows-test
  "Several windows over the one session, without Electron."
  (:require [akashi.logs :as logs]
            [akashi.main.feeds :as feeds]
            [akashi.main.index :as index]
            [akashi.main.session :as session]
            [akashi.main.views :as views]
            [akashi.patch :as patch]
            [akashi.projection :as projection]
            [akashi.wire :as wire]
            [cljs.test :refer [async deftest is testing]]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(defn- note [n text]
  {:event/seq n :event/at n :event/source :user :event/type :knowledge/note-added
   :event/data {:resource/id (str "note:" n) :text text}})

(def ^:private shown (atom {}))    ; {window {feed-id value}}, as the windows would have it
(def ^:private messages (atom [])) ; [window feed-ids]

(defn- receive! [window patches]
  (swap! messages conj [window (set (keys patches))])
  (doseq [[id p] (let [receive (wire/receiver) got (volatile! nil)] (wire/write! patches #(vreset! got (receive %))) @got)]
    (swap! shown update-in [window id] patch/patch p)))

(defn- stand-in!
  "For what core registers, which needs Electron. Each time, as other tests have theirs."
  []
  (rf/reg-fx :resource/look-up
             (fn [{:keys [id on-result]}] (rf/dispatch (conj on-result {:text (str "live " id)}))))
  (rf/reg-fx :window/open (fn [_]))
  (rf/reg-fx :command/execute (fn [_])))

(def ^:private events-so-far (atom []))

(defn- record! [event]
  (swap! events-so-far conj event)
  (rf/dispatch [:events/recorded [event]]))

(defn- start! [events]
  (reset! events-so-far (vec events))
  (stand-in!)
  (reset! shown {})
  (reset! messages [])
  (feeds/connect! receive!)
  (session/load! #(logs/growing events-so-far)))

(defn- settled [] (js/Promise. (fn [resolve] (js/setTimeout resolve 150))))

(deftest any-moment-is-the-same-as-a-full-replay
  (async done
    (let [events (mapv #(if (and (> % 1000) (zero? (mod % 3)))
                          (assoc (note % "") :event/type :knowledge/note-removed
                                 :event/data {:resource/id (str "note:" (- % 1000))})
                          (note % (str "text " %)))
                       (range 1 12001))
          graph  #(set (map (juxt :a :v) (d/datoms % :eavt)))]
      (.then (start! events)
             (fn []
               (doseq [n [12000 1 1000 999 9001 9000 8500 12000 5000 11999 12000]]
                 (rf/dispatch-sync [:timeline/seek n])
                 (rf/dispatch-sync [:timeline/settle n])
                 (is (= (graph (projection/replay projection/empty-db (subvec events 0 n)))
                        (graph @session/graph))
                     (str "at " n)))
               (done))))))

(deftest coming-back-to-the-present-builds-nothing
  (async done
    (let [events (mapv #(note % "x") (range 1 9001))
          built  (atom 0)
          build  projection/graph]
      (.then (start! events)
             (fn []
               (let [present @session/graph]
                 (set! projection/graph (fn [events] (swap! built inc) (build events)))
                 (rf/dispatch-sync [:timeline/seek 5000])
                 (rf/dispatch-sync [:timeline/settle 5000])
                 (swap! events-so-far conj (note 9001 "new"))
                 (rf/dispatch-sync [:events/recorded [(note 9001 "new")]])
                 (is (= 1 @built))
                 (rf/dispatch-sync [:timeline/live])
                 (is (= 1 @built))
                 (is (= (:max-eid @session/graph) (inc (:max-eid present))))
                 (set! projection/graph build)
                 (done)))))))

(deftest reading-the-index-finds-what-a-query-would
  (let [seen (fn [n id edges]
               {:event/seq n :event/at n :event/source :files :event/type :resource/observed
                :event/data {:resource/id id :resource/kind :file :resource/label id
                             :attrs {} :edges edges}})
        db   (projection/replay projection/empty-db
                                [(seen 1 "a" #{["in" "b"] ["in" "never seen"]})
                                 (seen 2 "b" #{["in" "a"]})
                                 (seen 3 "c" #{["in" "b"] ["in" "a"] ["requires" "never seen"]})
                                 {:event/type :resource/removed :event/data {:resource/id "b"}}
                                 (update (note 5 "n") :event/data assoc :about "c")])
        {:keys [nodes drawn needs]} (index/build db)]
    (is (= 3 (count nodes)))
    (is (= (d/q '[:find ?id ?kind ?label ?state
                  :where [?e :resource/kind ?kind] [?e :resource/id ?id]
                         [?e :resource/label ?label] [?e :resource/state ?state]] db)
           (set (map (juxt :id :kind :label :state) (vals nodes)))))
    (is (= 2 (count drawn)) "only those with something at both ends")
    (is (= (d/q '[:find ?key ?from ?to ?rel ?origin
                  :where [?e :edge/id ?key]
                         [?e :edge/from ?a] [?a :resource/id ?from] [?a :resource/kind]
                         [?e :edge/to ?b] [?b :resource/id ?to] [?b :resource/kind]
                         [?e :edge/rel ?rel] [?e :edge/origin ?origin]] db)
           (set (map (fn [[k {:keys [from to rel origin]}]] [k from to rel origin]) drawn))))
    (is (= [["c" "never seen"]] (vals needs)) "even of something unknown")
    (is (= #{[true "in" "a"] [false "about" "note:5"]}
           (set (map (juxt :out? :rel (comp :id :other)) (views/links db (index/build db) "c")))))))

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
            (feeds/watch! 1 1 [:scene 1])
            (feeds/watch! 1 2 [:selected])
            (feeds/watch! 2 1 [:inspector 1])
            (feeds/watch! 2 2 [:timeline])
            (feeds/watch! 2 3 [:inspection "note:1"]))
       #(do (is (= #{"note:1" "note:2"} (set (keys (get-in @shown [1 1 :nodes])))))
            (is (nil? (get-in @shown [2 1])))
            (is (= 2 (get-in @shown [2 2 :total])))
            (rf/dispatch [:resource/select "note:1"]))
       #(testing "a click in one shows in the other"
          (is (= "note:1" (get-in @shown [1 2])))
          (is (= "a" (get-in @shown [2 1 :entity :note/text])))
          (is (= "live note:1" (get-in @shown [2 3 :text])))
          (record! (note 3 "c")))
       #(testing "news reaches every window"
          (is (contains? (get-in @shown [1 1 :nodes]) "note:3"))
          (is (= 3 (get-in @shown [2 2 :total])))
          (rf/dispatch [:timeline/seek 1]))
       #(testing "and so does a look at the past"
          (is (= #{"note:1"} (set (keys (get-in @shown [1 1 :nodes])))))
          (is (true? (get-in @shown [2 2 :past?])))
          (record! (note 4 "d")))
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
            (feeds/watch! 1 1 [:scene 1]))
       #(do (reset! messages [])
            (feeds/restart! (fn [] (rf/dispatch-sync [:graph/replay]))))
       #(do (is (= [] @messages))
            (record! (note 2 "b")))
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

(deftest inspectors-show-what-the-views-they-are-tied-to-send
  (async done
    (let [showing (fn [] (mapv #(get-in @shown [1 % :id]) [1 2]))]
      (steps done
        [#(do (start! [(note 1 "a") (note 2 "b") (note 3 "c")])
              (feeds/watch! 1 1 [:inspector 1])
              (feeds/watch! 1 2 [:inspector 2])
              (feeds/watch! 1 3 [:inspector :reader])
              (feeds/watch! 1 4 [:inspectors])
              (feeds/watch! 1 5 [:detached])
              (feeds/watch! 1 6 [:inspection "note:1"])
              (rf/dispatch [:graph/add 1])
              (rf/dispatch [:inspector/add :graph-2])
              (rf/dispatch [:inspector/add :nowhere])
              (rf/dispatch [:inspector/tie 1 :graph-2 false]))
         #(do (is (= #{:inspector-2} (get-in @shown [1 5])) "a new one has a window")
              (is (= [1 2] (map :id (get-in @shown [1 4 :all]))))
              (rf/dispatch [:resource/select "note:1" :graph-1])
              (rf/dispatch [:resource/select "note:2" :graph-2]))
         #(do (is (= ["note:1" "note:2"] (showing)))
              (is (= "note:2" (get-in @shown [1 3 :id])) "the reader has the last one selected")
              (is (= "live note:1" (get-in @shown [1 6 :text])) "live detail of each stays")
              (rf/dispatch [:draft/keep "note:1" {:text "typed"}])
              (rf/dispatch [:resource/select nil :inspector]))
         #(do (is (= [nil "note:2"] (showing)) "emptying one leaves the other")
              (is (= "note:2" (get-in @shown [1 3 :id])) "and what is selected")
              (is (nil? (get-in @shown [1 6])))
              (rf/dispatch [:inspector/hold 2 true])
              (rf/dispatch [:inspector/tie 1 :graph-2 true])
              (rf/dispatch [:resource/select "note:1" :graph-2]))
         #(do (is (= ["note:1" "note:2"] (showing)) "a held one stays as it is")
              (is (= "typed" (get-in @shown [1 6 :draft :text])))
              (rf/dispatch [:resource/select "note:1" :inspector-2]))
         #(do (is (= ["note:1" "note:1"] (showing)) "except for a link in itself")
              (is (= [1 1] (map (fn [k] (get-in @shown [1 k :editor])) [1 2])) "only one may edit")
              (rf/dispatch [:panel/detach :reader]))
         #(do (is (= [:reader :reader] (map (fn [k] (get-in @shown [1 k :editor])) [1 2])))
              (rf/dispatch [:graph/close 2])
              (rf/dispatch [:inspector/remove 1]))
         #(do (is (= [nil "note:1"] (showing)))
              (is (= [{:id 2 :held? true :from #{}}] (get-in @shown [1 4 :all])))
              (rf/dispatch [:panel/detach :inspector]))
         #(is (= #{:inspector-2 :reader} (get-in @shown [1 5])) "a removed one can't be opened")]))))

(deftest following-an-agent
  (async done
    (let [opened (atom []) closed (atom [])
          on!    (fn [& event] (rf/dispatch-sync (vec event)))
          files  (fn [] (keep #(when-not (:session? %) (:shows %)) (get-in @db/app-db [:following :panels])))]
      (.then (start! [(note 1 "x")])
             (fn []
               (rf/reg-fx :window/open-aside #(swap! opened into %))
               (rf/reg-fx :window/close #(swap! closed into %))
               (rf/reg-fx :session/look-at (fn [_]))
               (on! :session/touched "session:a" [["file:/a" nil]])
               (is (= [] @opened) "nobody is followed")
               (on! :session/follow "session:a")
               (on! :session/touched "session:a" [])
               (on! :session/touched "session:b" [["file:/z" nil]])
               (on! :session/touched "session:a" [["file:/a" nil] ["file:/b" "/copy/b"]])
               (is (= [:inspector-2 :inspector-3 :inspector-4] @opened) "one with the session, and one for each file")
               (on! :session/touched "session:a" [["file:/c" nil] ["file:/a" nil] ["file:/d" nil]])
               (is (= ["file:/c" "file:/a" "file:/d"] (files)) "b was left alone longest")
               (is (= 4 (count @opened)))
               (on! :resource/select "note:1" nil)
               (is (= "note:1" (get-in @db/app-db [:shown 1])))
               (is (= ["file:/c" "file:/a" "file:/d"] (files)) "they keep to the agent")
               (on! :panel/attach :inspector-4)
               (is (= 4 (count (:inspectors @db/app-db))) "a window that is closed is gone")
               (on! :session/follow nil)
               (is (= 1 (count (:inspectors @db/app-db))))
               (is (= 3 (count @closed)))
               (is (nil? (:following @db/app-db)))
               (done))))))

(deftest the-whole-graph-is-sent-once
  (async done
    (let [part #(get-in @shown [1 1])
          sent #(into #{} (mapcat second) @messages)]
      (steps done
        [#(do (start! [(note 1 "apple") (note 2 "pear")])
              (feeds/watch! 1 1 [:scene/part 1])
              (feeds/watch! 1 2 [:scene :all]))
         #(do (is (= :whole (part)) "not the graph itself, which the other has")
              (is (= #{"note:1" "note:2"} (set (keys (get-in @shown [1 2 :nodes])))))
              (reset! messages [])
              (rf/dispatch [:rule/add 1 {:does :only :query "pea"}]))
         #(do (is (= ["note:2"] (keys (:nodes (part)))))
              (rf/dispatch [:rule/change 1 1 {:does :color}]))
         #(do (is (= :whole (part)) "a color leaves nothing out")
              (rf/dispatch [:rule/change 1 1 {:does :only :query "(near ?selected ?node)"}]))
         #(do (is (= :whole (part)) "nor does what waits for a selection")
              (rf/dispatch [:graph/toggle-kind 1 :note]))
         #(do (is (= {:nodes {} :edges {}} (part)))
              (is (= #{1} (sent)) "and none of it sent the rest again")
              (record! (note 3 "plum")))
         #(is (contains? (get-in @shown [1 2 :nodes]) "note:3") "which is kept up to date meanwhile")]))))

(deftest graph-views-have-controls-of-their-own
  (async done
    (steps done
      [#(do (start! [(note 1 "apple") (assoc-in (note 2 "pear") [:event/data :about] "note:1")])
            (feeds/watch! 1 1 [:graphs])
            (feeds/watch! 1 2 [:scene 1])
            (feeds/watch! 1 3 [:marks 1])
            (feeds/watch! 1 4 [:graph/found 1])
            (feeds/watch! 1 5 [:scene 2])
            (feeds/watch! 1 6 [:detached])
            (rf/dispatch [:rule/add 1 {:does :only :query "pea"}]))
       #(do (is (= ["note:2"] (keys (get-in @shown [1 2 :nodes]))))
            (is (= {} (get-in @shown [1 2 :edges])) "a link needs both ends")
            (is (= {1 {:nodes 1 :edges nil}} (get-in @shown [1 4])))
            (rf/dispatch [:graph/add 1])
            (rf/dispatch [:rule/change 1 1 {:does :color :query "(near ?selected ?node)" :id 9}]))
       #(testing "a copy goes its own way"
          (is (= [1 2] (map :id (get-in @shown [1 1]))))
          (is (= 2 (count (get-in @shown [1 2 :nodes]))))
          (is (= ["note:2"] (keys (get-in @shown [1 5 :nodes]))))
          (is (= {1 nil} (get-in @shown [1 4])) "nothing is selected")
          (rf/dispatch [:resource/select "note:1"]))
       #(do (is (= ["note:2"] (keys (get-in @shown [1 3 :colors]))))
            (rf/dispatch [:graph/toggle-kind 2 :note])
            (rf/dispatch [:rule/change 1 1 {:query "(near ?selected"}]))
       #(testing "a mistake is reported and changes nothing"
          (is (string? (get-in @shown [1 4 1 :error])))
          (is (= 2 (count (get-in @shown [1 2 :nodes]))))
          (is (= {} (get-in @shown [1 5 :nodes])))
          (rf/dispatch [:panel/detach :graph-1])
          (rf/dispatch [:panel/detach :graph-2])
          (rf/dispatch [:graph/close 2]))
       #(testing "the main window keeps one"
          (is (= #{:graph-1} (get-in @shown [1 6])))
          (is (= [1 2] (map :id (get-in @shown [1 1])))))])))

(deftest a-query-cannot-hang-the-app
  (let [db    (projection/replay projection/empty-db (map #(note % "x") (range 1 3000)))
        query "[?node :resource/id ?a] [?b :resource/id ?c] [?d :resource/id ?e] [(not= ?a ?c ?e)]"
        start (js/Date.now)]
    (is (re-find #"too long" (:error (views/find-in db query {}))))
    (is (re-find #"too long" (:error (views/find-in db query {}))) "and is not tried again")
    (is (< (- (js/Date.now) start) 3000))
    (is (= 2999 (count (:nodes (views/find-in db "x" {})))) "others still work")))

(deftest windows-only-reach-what-is-meant-for-them
  (is (thrown-with-msg? js/Error #"No such view" (feeds/watch! 1 1 [:log])))
  (is (not (session/from-windows :command/done)))
  (is (not (session/from-windows :session/start))))

(deftest a-rule-turned-on-again-is-tried-again
  (async done
    (let [query "[?node :resource/id ?a] [?b :resource/id ?c] [?d :resource/id ?e] [(not= ?a ?c ?e)]"
          found (fn [] [(get-in @shown [1 1 1]) (get-in @shown [1 2 1])])]
      (steps done
        [#(start! (mapv (fn [n] (note n "x")) (range 1 3000)))
         #(do (rf/dispatch-sync [:rule/add 1 {:does :light :query query}])
              (rf/dispatch-sync [:graph/add 1])
              (feeds/watch! 1 1 [:graph/found 1])
              (feeds/watch! 1 2 [:graph/found 2]))
         #(do (is (every? (comp (partial re-find #"too long") :error) (found)))
              (rf/dispatch [:timeline/seek 3]))
         #(do (is (every? :error (found)) "not by itself, though it would be quick now")
              (rf/dispatch [:rule/change 1 1 {:on? false}]))
         #(rf/dispatch [:rule/change 1 1 {:on? true}])
         #(is (= [{:nodes 3 :edges nil} {:nodes 3 :edges nil}] (found)) "also where it stayed on")]))))

(deftest the-map-knows-what-runs-in-a-window-also-in-the-past
  (async done
    (let [seen (fn [n id kind attrs edges]
                 {:event/seq n :event/at n :event/source :i3 :event/type :resource/observed
                  :event/data {:resource/id id :resource/kind kind :resource/label id :attrs attrs :edges edges}})
          log  [(seen 1 "desktop:1" :desktop {:desktop/output "eDP-1" :desktop/layout "window:7@1"} #{})
                (seen 2 "window:7@1" :window {} #{["in" "desktop:1"] ["window of" "process:7"]})
                (seen 3 "process:7" :process {} #{})
                (seen 4 "desktop:1" :desktop {:desktop/output "eDP-1"} #{})
                (seen 5 "window:7@1" :window {} #{["in" "desktop:2"]})]
          live [{:name "2" :output "eDP-1" :floating [] :tiled {:id "window:7@1" :title "live" :con 7}}]]
      (steps done
        [#(do (start! log)
              (feeds/watch! 1 1 [:workspaces/map])
              (feeds/watch! 1 2 [:workspaces/contents])
              (rf/dispatch [:desktop/seen live]))
         #(do (is (= [["2" "live"]] (map (juxt :name (comp :title :tiled)) (get-in @shown [1 1 :all]))))
              (is (= [] (get-in @shown [1 2 "window:7@1" :processes])))
              (rf/dispatch [:timeline/seek 3]))
         #(do (is (true? (get-in @shown [1 1 :past?])))
              (is (= [["desktop:1" "window:7@1"]] (map (juxt :name (comp :title :tiled)) (get-in @shown [1 1 :all]))))
              (is (= ["process:7"] (map :id (get-in @shown [1 2 "window:7@1" :processes])))))]))))

(deftest what-processes-were-started-with-is-only-looked-up-live
  (let [asked (atom [])]
    (rf/reg-fx :window/look (fn [wanted] (swap! asked conj wanted)))
    (async done
      (steps done
        [#(do (start! [(note 1 "one") (note 2 "two")])
              (feeds/watch! 1 1 [:look])
              (rf/dispatch [:window/look "window:7@1" ["process:7"]]))
         #(do (is (= [{:ids ["process:7"] :on-result [:window/looked "window:7@1"]}] @asked))
              (rf/dispatch [:window/looked "window:7@1" {"process:7" "node x"}]))
         #(do (is (= {:window "window:7@1" :commands {"process:7" "node x"}} (get-in @shown [1 1])))
              (rf/dispatch [:timeline/seek 1])
              (rf/dispatch [:window/look "window:7@1" ["process:7"]]))
         #(is (= 1 (count @asked)) "not for the past")]))))

(deftest a-graph-about-a-window-has-it-lit-and-controls-of-its-own
  (async done
    (let [id   "window:7@1"
          seen (fn [n id kind edges]
                 {:event/seq n :event/at n :event/source :i3 :event/type :resource/observed
                  :event/data {:resource/id id :resource/kind kind :resource/label id :attrs {} :edges edges}})]
      (steps done
        [#(do (start! [(seen 1 "process:7" :process #{}) (seen 2 id :window #{["window of" "process:7"]})
                       (note 3 "far")])
              (rf/dispatch-sync [:desktop/seen [{:name "1" :output "eDP-1" :floating []
                                                 :tiled {:layout "tabbed" :con 5
                                                         :parts [{:id id :title "a"} {:id "window:8@1" :title "b"}]}}]])
              (feeds/watch! 1 1 [:marks id])
              (feeds/watch! 1 6 [:marks "workspace:1"])
              (feeds/watch! 1 2 [:scene id])
              (feeds/watch! 1 3 [:scene :all])
              (feeds/watch! 1 4 [:scene 1])
              (feeds/watch! 1 5 [:graph/controls id]))
         #(do (is (= #{id "process:7"} (get-in @shown [1 1 :light :nodes])))
              (is (= 1 (count (get-in @shown [1 1 :light :edges]))))
              (is (= (get-in @shown [1 1]) (get-in @shown [1 6])) "the same for all that is on its workspace")
              (is (= 2 (count (get-in @shown [1 2 :nodes]))) "only what is near, to begin with")
              (is (= 2 (get-in @shown [1 5 :reach])))
              (rf/dispatch [:graph/reach id nil]))
         #(do (is (= 3 (count (get-in @shown [1 2 :nodes]))) "or everything")
              (rf/dispatch [:graph/toggle-kind id :note])
              (rf/dispatch [:rule/add id {:query "far"}])
              (rf/dispatch [:rule/change id 1 {:query "far" :on? true}]))
         #(do (is (= #{id "process:7"} (set (keys (get-in @shown [1 2 :nodes])))))
              (is (= [3 3] (map (fn [feed] (count (get-in @shown [1 feed :nodes]))) [3 4])) "no other changes")
              (is (= #{id "process:7" "note:3"} (get-in @shown [1 1 :light :nodes])) "a spotlight adds to it")
              (is (= #{:note} (get-in @shown [1 5 :hidden-kinds])))
              (is (nil? (get-in @shown [1 5 :reach])))
              (rf/dispatch [:graph/layout id :force])
              (rf/dispatch [:graph/reach id 99])
              (rf/dispatch [:graph/reach 1 1]))
         #(do (is (nil? (get-in @shown [1 5 :reach])) "not just any number")
              (is (= :force (get-in @shown [1 5 :layout])))
              (is (= 3 (count (get-in @shown [1 4 :nodes]))) "nor for a graph about no window"))]))))

(deftest a-graph-about-a-window-that-is-gone-is-empty
  (async done
    (steps done
      [#(do (start! [(note 1 "apple") (note 2 "pear")])
            (feeds/watch! 1 1 [:scene "window:9@1"]))
       #(is (= {} (get-in @shown [1 1 :nodes])) "and not the whole graph")])))

(deftest filters-on-a-map-are-not-kept
  (let [views  {"window:7@1" 1 "con:94" 1 "frame:1#2" 1 "pane:3" 1 "con:Frame 2/0" 1}
        after  (fn [event]
                 (reset! db/app-db (assoc session/initial-db :log {:latest 0 :earliest 0} :subviews views :detached #{:desktop :emacs}))
                 (rf/dispatch-sync event)
                 (set (keys (:subviews @db/app-db))))]
    (is (= #{"frame:1#2" "pane:3" "con:Frame 2/0"} (after [:panel/attach :desktop])))
    (is (= #{"window:7@1" "con:94"} (after [:panel/attach :emacs])))
    (is (= 5 (count (after [:panel/attach :inspector]))))
    (is (= #{"window:7@1" "frame:1#2" "pane:3"} (after [:timeline/live]))
        "at another time a container may be a different one")))

(def ^:private effects (atom []))

(deftest workspaces-come-and-go
  (rf/reg-fx :desktop/send (fn [commands] (swap! effects conj commands)))
  (rf/reg-fx :desktop/rename (fn [wanted] (swap! effects conj wanted)))
  (rf/reg-fx :desktop/gather (fn [wanted] (swap! effects conj wanted)))
  (rf/reg-fx :window/close (fn [panels] (swap! effects conj panels)))
  (async done
    (let [term {:con 7 :id "window:7@1" :xid 7 :class "term" :title "secret"}
          read {:con 8 :id "window:8@1" :xid 8 :class "akashi" :title "Akashi" :panel :reader}
          live [{:name "1" :output "eDP-1" :visible? true :focused? true :floating []
                 :tiled {:layout "splith" :parts [(assoc term :share 50) (assoc read :share 50)]}}]
          of   (fn [name] (some #(when (= name (:name %)) %) (get-in @shown [1 1 :all])))]
      (steps done
        [#(do (start! [])
              (reset! effects [])
              (feeds/watch! 1 1 [:workspaces/list])
              (feeds/watch! 1 2 [:toast])
              (feeds/watch! 1 3 [:detached])
              (rf/dispatch [:workspaces/add "alone"])
              (rf/dispatch [:panel/detach :reader])
              (rf/dispatch [:desktop/seen live])
              (rf/dispatch [:workspaces/save "1"]))
         #(testing "remembered from what i3 shows"
            (is (= ["1" "alone"] (map :name (get-in @shown [1 1 :all]))))
            (is (= [true true false true] ((juxt :live? :saved? :changed? :panels?) (of "1"))))
            (is (= [false true] ((juxt :live? :saved?) (of "alone"))))
            (rf/dispatch [:workspaces/rename "1" "alone"])
            (rf/dispatch [:panel/attach :reader])
            (rf/dispatch [:desktop/seen (assoc-in live [0 :tiled] term)]))
         #(do (is (re-find #"already" (get-in @shown [1 2 :text])))
              (is (true? (:changed? (of "1"))))
              (is (= [] @effects))
              (rf/dispatch [:workspaces/open "1"]))
         #(testing "brings its panels along"
            (is (= #{:reader} (get-in @shown [1 3])))
            (is (= [["1" [:reader] ["alone"]]]
                   (map (juxt (comp :name :workspace) :panels (comp (partial map :name) :others)) @effects)))
            (reset! effects [])
            (rf/dispatch [:window/move "window:7@1" "a \"b\""])
            (rf/dispatch [:window/layout "window:7@1" "tabbed; exec sh"])
            (rf/dispatch [:window/focus "window:9@1"])
            (rf/dispatch [:workspaces/rename "1" "one"]))
         #(testing "only known windows, and only what is meant for them"
            (is (= [["[con_id=7] move --no-auto-back-and-forth container to workspace \"a \\\"b\\\"\""]
                    {:from "1" :to "one" :on-success [:workspaces/renamed "1" "one"]}]
                   @effects))
            (is (true? (:saved? (of "1"))) "i3 may still refuse")
            (reset! effects [])
            (rf/dispatch [:workspaces/renamed "1" "one"])
            (rf/dispatch [:workspaces/rename "alone" "solo"])
            (rf/dispatch [:workspaces/close "one"]))
         #(do
            (is (= [[:reader]] @effects))
            (is (= [false true true] (map (comp boolean :saved? of) ["alone" "solo" "one"])))
            (is (re-find #"no longer open" (get-in @shown [1 2 :text])))
            (rf/dispatch [:desktop/seen nil])
            (rf/dispatch [:workspaces/save "panels"]))
         #(testing "without i3 the open panels are all there is"
            (is (false? (get-in @shown [1 1 :i3?])))
            (is (= 1 (:count (of "panels")))))]))))

(deftest what-a-window-narrows-itself
  (let [counts {:file 60000 :page 300000}
        hide   {:does :hide :query "x" :found {:nodes #{"a"}}}]
    (is (nil? (views/left-to-window #{} [] counts)) "the whole graph is no matter of this")
    (is (= {:hidden #{:page} :found [hide]} (views/left-to-window #{:page} [hide {:does :color :found {:nodes #{"b"}}}] counts)))
    (is (nil? (views/left-to-window #{:file :page} [] counts)) "little is left")
    (is (nil? (views/left-to-window #{:page} [{:does :only :found {:nodes #{"a"}}}] counts)) "nor likely much")))
