(ns akashi.main.i3
  "The windows on screen, from the i3 window manager, by way of `i3-msg`. Titles often
  say what you are reading, so they are only kept in memory and never logged."
  (:require ["child_process" :as cp]
            ["process" :as process]
            [akashi.desktop :as desktop]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(defonce ^:private state
  (atom {:live       nil   ; workspaces as last seen, nil without i3
         :i3         nil   ; tells one run of i3 from another
         :misses     0
         :first-seen {}    ; {window-id ms}
         :pids       {}})) ; {window-id pid, or nil when it doesn't say}

(defn- msg [& args] (util/exec "i3-msg" args {:timeout 5000}))

(defn- run-of-i3
  "X numbers its windows anew each time it starts. The socket is named after i3's pid."
  []
  (if-let [known (:i3 @state)]
    (js/Promise.resolve known)
    (.then (if-let [socket (.. process -env -I3SOCK)]
             (js/Promise.resolve socket)
             (util/exec "i3" ["--get-socketpath"]))
           (fn [socket]
             (let [run (or (second (re-find #"(\d+)\s*$" socket)) (str (hash (str/trim socket))))]
               (swap! state assoc :i3 run)
               run)))))

(defn- look!
  "What is on screen now. `panel-of` says which X windows are Akashi's own."
  [panel-of]
  (.then (js/Promise.all #js [(run-of-i3) (msg "-t" "get_tree")])
         (fn [[run tree]]
           (let [live (-> (js->clj (js/JSON.parse tree) :keywordize-keys true)
                          (desktop/workspaces #(str "window:" % "@" run))
                          (desktop/change-windows #(if-let [panel (panel-of (:xid %))]
                                                     (assoc % :panel panel)
                                                     %)))]
             (swap! state assoc :live live :misses 0)
             live))))

;; --- for the graph -----------------------------------------------------------

(def ^:private min-age-ms
  "Menus, dialogs and launchers come and go. Each would be two events."
  10000)

(defn settled
  "Workspaces with only the windows that are recorded already or have been there a while."
  [live known? first-seen now]
  (for [w live
        :let [windows (filter #(or (known? (:id %)) (>= (- now (first-seen (:id %) now)) min-age-ms))
                              (desktop/windows w))]
        :when (seq windows)]
    (assoc w :windows windows)))

(defn- desktop-id [name] (str "desktop:" name))

(defn snapshots [settled process-of]
  (mapcat
   (fn [{:keys [name output windows visible? floating] :as workspace}]
     (cons (store/snapshot (desktop-id name) :desktop name
                           {:desktop/output   output
                            :desktop/visible? (when visible? true)
                            :desktop/layout   (desktop/outline workspace (into #{} (map :id) windows))}
                           [])
           (for [{:keys [id class title panel]} windows]
             (store/snapshot id :window (if panel title (or class "Unnamed window"))
                             {:window/floating? (when (some #(= id (:id %)) floating) true)}
                             (cond-> [["in" (desktop-id name)]]
                               (process-of id) (conj ["window of" (process-of id)]))))))
   settled))

(defn- ask-pid [xid] (util/exec "xprop" ["-id" (str xid) "_NET_WM_PID"] {:timeout 2000}))

(defn learn-pids
  "Resolves to `known` with the pids of new windows, nil for one that has none. Those
  for which `ask` fails are left out, to be asked about again."
  [known windows ask]
  (.then (js/Promise.all
          (for [{:keys [id xid]} windows :when (not (contains? known id))]
            (.then (ask xid)
                   (fn [answer] [id (some-> (re-find #"= (\d+)" answer) second js/parseInt)])
                   (constantly nil))))
         #(into known (remove nil?) %)))

(defn- record! [live]
  (let [windows (mapcat desktop/windows live)
        ids     (map :id windows)
        now     (js/Date.now)]
    (swap! state #(-> %
                      (update :pids select-keys ids)
                      (update :first-seen (fn [seen] (into {} (map (juxt identity (fn [id] (seen id now)))) ids)))))
    (.then (learn-pids (:pids @state) windows ask-pid)
           (fn [pids]
             (swap! state assoc :pids pids)
             (let [{:keys [first-seen]} @state
                   processes (into {} (map (juxt (comp :process/pid :attrs) :resource/id))
                                   (store/resources-from :processes))]
               (store/reconcile! :i3 (snapshots (settled live store/resource first-seen now)
                                                #(some-> (pids %) processes))))))))

;; --- keeping up --------------------------------------------------------------

(def ^:private patience "Restarting i3 takes a moment, in which nothing is really gone." 3)

(defn- poll! [{:keys [panel-of on-change]}]
  (-> (look! panel-of)
      (.then (fn [live] (on-change live) (record! live))
             (fn [_]
               (let [{:keys [live misses]} (swap! state update :misses inc)]
                 (when (or (nil? live) (= misses patience))
                   (swap! state assoc :live nil :i3 nil)
                   (on-change nil)
                   (store/reconcile! :i3 [])))))))

(defn- subscribe!
  "Calls `f` whenever i3 reports a change. Returns a function that ends it."
  [f]
  (let [child   (cp/spawn "i3-msg" #js ["-t" "subscribe" "-m" "[\"window\",\"workspace\"]"]
                          #js {:stdio #js ["ignore" "pipe" "ignore"]})
        pending (atom nil)
        end!    #(.kill child)]
    (.on child "error" (fn [_])) ; not installed, which poll! finds out too
    (.on (.-stdout child) "data"
         (fn [_]
           ;; a terminal can change its title many times a second
           (when-not @pending
             (reset! pending (js/setTimeout #(do (reset! pending nil) (f)) 100)))))
    (.once process "exit" end!)
    {:over? #(or (some? (.-exitCode child)) (some? (.-signalCode child)))
     :end!  (fn []
              (js/clearTimeout @pending)
              (.removeListener process "exit" end!)
              (end!))}))

(defn start!
  "`panel-of` gives the panel an X window shows, if it is Akashi's. `on-change` gets the
  workspaces, or nil without i3. Returns :poke and :stop, like any poller."
  [hooks]
  (let [events (atom nil)
        poller (atom nil)
        poke   #(when-let [p @poller] ((:poke p)))
        listen (fn []
                 (when (and (:live @state) (or (nil? @events) ((:over? @events))))
                   (some-> @events :end! (apply []))
                   (reset! events (subscribe! poke))))]
    (reset! poller (util/poller 3000 #(.then (poll! hooks) listen)))
    {:poke poke
     :stop (fn []
             ((:stop @poller))
             (some-> @events :end! (apply []))
             (reset! events nil))}))

;; --- doing -------------------------------------------------------------------

(defn send! [commands]
  (if (seq commands) (msg (str/join "; " commands)) (js/Promise.resolve)))

(defonce ^:private gathers (atom 0))

(defn gather!
  "Brings back a remembered workspace, once the `panels` that were just opened are there.
  Gives up when asked for another one meanwhile, which is then the one to end up at. That is the one that is
  brought back, or `back`, the name of another."
  [panel-of {:keys [workspace others panels back]}]
  (letfn [(ready [tries]
            (.then (look! panel-of)
                   (fn [live]
                     (if (or (zero? tries)
                             (every? (into #{} (mapcat desktop/panels) live) panels))
                       live
                       (js/Promise. (fn [resolve] (js/setTimeout #(resolve (ready (dec tries))) 100)))))))]
    (let [turn  (swap! gathers inc)
          send! #(if (= turn @gathers) (send! %) (js/Promise.resolve))]
      (.then (ready 30)
             (fn [live]
               (let [[places sizes] (desktop/gather live workspace others)]
                 (.then (send! places)
                        ;; a window may refuse a size, which is no reason to complain
                        #(-> (send! sizes)
                             (.catch (constantly nil))
                             (.then (fn [] (when back (send! [(desktop/show back)]))))))))))))

(defn- window [id]
  (or (desktop/find-window (:live @state) id)
      (throw (js/Error. "That window is no longer open"))))

(defn running? [] (some? (:i3 @state)))

(defn find-x
  "The window with this X id, or nil."
  [xid]
  (some #(when (= xid (:xid %)) %) (mapcat desktop/windows (:live @state))))

(defn window-id
  "The id of an X window, also of one that is too new to have been seen, or nil without i3."
  [xid]
  (when-let [run (:i3 @state)] (str "window:" xid "@" run)))

(defn title [id] (:title (window id)))

(defn close!
  "Asks the program to close it, as its own close button would."
  [id]
  (.then (send! [(desktop/on (:con (window id)) "kill")]) (constantly nil)))

(defn inspect [{:resource/keys [id]}] (title id))
