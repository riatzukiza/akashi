(ns akashi.main.core
  (:require ["electron" :refer [app dialog shell]]
            ["path" :as path]
            ["process" :as process]
            [akashi.desktop :as desktop]
            [akashi.graphs :as graphs]
            [akashi.inspectors :as inspectors]
            [akashi.main.activity :as activity]
            [akashi.main.commands :as commands]
            [akashi.main.conversations :as conversations]
            [akashi.main.deps :as deps]
            [akashi.main.discord :as discord]
            [akashi.main.disk :as disk]
            [akashi.main.docker :as docker]
            [akashi.main.documents :as documents]
            [akashi.main.emacs :as emacs]
            [akashi.main.feeds :as feeds]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.graphs :as saved]
            [akashi.main.i3 :as i3]
            [akashi.main.index :as index]
            [akashi.main.messages :as messages]
            [akashi.main.processes :as processes]
            [akashi.main.race :as race]
            [akashi.main.remote :as remote]
            [akashi.main.session :as session]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [akashi.main.windows :as windows]
            [akashi.projection :as projection]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(defonce ^:private pollers (atom {}))

(defn- set-status! [k v] (rf/dispatch [:status/set k v]))

(defn- poke! [k]
  (when-let [f (get-in @pollers [k :poke])] (f)))

(defn- sync-roots! []
  (rf/dispatch [:status/keep-roots (store/roots)])
  (files/sync-roots! (.getPath app "userData")
                     (fn [root state]
                       (set-status! [:root root] {:state state})
                       (poke! :git)
                       (poke! :deps))))

(def ^:private ui
  {:confirm
   (fn [question]
     (.then (.showMessageBox dialog (windows/current)
                             #js {:type "warning" :message question
                                  :buttons #js ["Cancel" "Continue"]
                                  :defaultId 0 :cancelId 0})
            #(= 1 (.-response ^js %))))
   :choose-directory
   (fn []
     (.then (.showOpenDialog dialog (windows/current) #js {:properties #js ["openDirectory"]
                                                 :title      "Add a folder to the graph"})
            #(first (.-filePaths ^js %))))
   ;; openPath reports failure as a non-empty string
   :open-path
   (fn [p] (.then (.openPath shell p) #(when (seq %) (throw (js/Error. %)))))
   :open-url (fn [url] (.openExternal shell url))
   :reveal (fn [p] (.showItemInFolder shell p))
   :trash  (fn [p] (.trashItem shell p))})

(defn- after-command! [{:command/keys [type] :resource/keys [id]}]
  (case (namespace type)
    "workspace" (sync-roots!)
    "process"   (poke! :processes)
    "git"       (poke! :git)
    "docker"    (poke! :docker)
    "window"    (poke! :i3)
    "buffer"    (poke! :emacs)
    "activity"  (rf/dispatch [:activity/forgotten])
    ("file" "document") (do (when (= :file/edit type) (poke! :emacs))
                            (some-> (documents/id->path id) documents/look!))
    nil))

(rf/reg-fx
 :command/execute
 (fn [{:keys [command on-result]}]
   (.then (commands/execute! ui command)
          (fn [result]
            (when (:ok result) (after-command! command))
            (rf/dispatch (conj on-result result))))))

(rf/reg-fx
 :resource/look-up
 (fn [{:keys [id on-result]}]
   (.then (commands/inspect id) #(rf/dispatch (conj on-result %)))))

(rf/reg-fx
 :window/look
 (fn [{:keys [ids on-result]}]
   (.then (js/Promise.all
           (for [id ids :let [r (store/resource id)] :when (= :process (:resource/kind r))]
             (-> (processes/command-line r)
                 (.then (fn [text] [id (subs text 0 (min 500 (count text)))])
                        (constantly nil)))))
          #(rf/dispatch (conj on-result (into {} (remove nil?) %))))))

(rf/reg-fx :window/open windows/open!)
(rf/reg-fx :window/close (fn [panels] (run! windows/close! panels)))

(defn- or-toast! [promise]
  (-> promise
      (.then #(poke! :i3))
      (.catch #(rf/dispatch [:toast/error (str "i3 didn't do that: " (ex-message %))]))))

(rf/reg-fx
 :document/land
 (fn [{:keys [id on-result]}]
   (if-let [id (documents/landing id)]
     (do (documents/look! (documents/id->path id))
         (rf/dispatch (conj on-result id)))
     (rf/dispatch [:toast/error "This can't be shown here. Your browser may open it."]))))

(rf/reg-fx
 :document/fetch ; one that is elsewhere
 (fn [{:keys [id on-result]}]
   (-> (remote/fetch id)
       (.catch (fn [e] {:error (ex-message e)}))
       (.then #(rf/dispatch (conj on-result (dissoc % :about)))))))

(rf/reg-fx :document/scan (fn [_] (poke! :documents)))

(defonce ^:private documents-read (atom 0)) ; when they last were

(defn- follow-documents!
  "Closely while someone looks at them, and now and then for the graph."
  []
  (when (or (contains? (:detached @db/app-db) :documents)
            (< 60000 (- (js/Date.now) @documents-read)))
    (reset! documents-read (js/Date.now))
    (.then (documents/scan!)
           (fn [changed]
             ;; the watchers come first, or what they report would go from us to them each time
             (when (< 30 (js/process.uptime)) (documents/record!))
             (when-let [id (session/document @db/app-db)]
               (when (changed (documents/id->path id)) (rf/dispatch [:resource/inspect id])))))))

(rf/reg-fx :desktop/send (fn [commands] (or-toast! (i3/send! commands))))
(rf/reg-fx :desktop/rename
           (fn [{:keys [from to on-success]}]
             (or-toast! (.then (i3/send! [(desktop/rename from to)]) #(rf/dispatch on-success)))))
(rf/reg-fx :desktop/gather (fn [wanted] (or-toast! (i3/gather! windows/panel-of wanted))))

(rf/reg-fx
 :emacs/act ; and then what it shows in may still be on another workspace
 (fn [args]
   (-> (apply emacs/act! args)
       (.then (fn [xid]
                (poke! :emacs)
                (when-let [{:keys [con]} (when (= "go" (first args)) (i3/find-x xid))]
                  (or-toast! (i3/send! [(desktop/on con "focus")])))))
       (.catch #(rf/dispatch [:toast/error (ex-message %)])))))

(defn- focused-window []
  (some #(when (:focused? %) (:id %)) (mapcat desktop/windows (:desktop @db/app-db))))

(defn- record-activity! []
  (try (activity/start! (focused-window))
       (catch :default e
         (rf/dispatch [:activity/record false])
         (rf/dispatch [:toast/error (str "What you do can't be recorded: " (ex-message e))]))))

(rf/reg-fx :activity/record (fn [on?] (if on? (record-activity!) (activity/stop!))
                              (rf/dispatch [:activity/seen [] (activity/status)])))

(defn- learn!
  "Works out what was used, and what of that belongs on the graph."
  []
  (.then (activity/report)
         (fn [usage]
           (rf/dispatch [:usage/seen usage])
           (activity/record!))))

(defn- start-adapters! []
  (conversations/open! (path/join (.getPath app "userData") "github"))
  (try (messages/open! (path/join (.getPath app "userData") "discord" "messages.db"))
       (catch :default e (rf/dispatch [:toast/error (str "What was read from Discord can't be opened: " (ex-message e))])))
  (sync-roots!)
  (reset! pollers
          {:processes (util/poller 4000
                                   #(-> (processes/poll!)
                                        (.then (fn [] (set-status! :processes {:state :ok})))
                                        (.catch (fn [e] (set-status! :processes
                                                                     {:state  :unavailable
                                                                      :detail (ex-message e)})))))
           :git       (util/poller 5000
                                   #(.then (git/poll!)
                                           (fn [] (set-status! :git {:state :ok}))))
           :deps      (util/poller 5000 deps/poll!)
           :i3        (i3/start! {:panel-of  windows/panel-of
                                  :on-change #(rf/dispatch [:desktop/seen %])})
           :emacs     (util/poller 3000 #(emacs/poll! (fn [live] (rf/dispatch [:emacs/seen live]))))
           :activity  (util/poller 5000 learn!)
           :documents (util/poller 4000 follow-documents!)
           :github    (util/poller 5000
                                   #(github/poll!
                                     (fn [state detail]
                                       (set-status! :github (cond-> {:state state}
                                                              detail (assoc :detail detail))))))
           :discord   (util/poller 1000
                                   #(when (messages/open?)
                                      (discord/poll!
                                       (fn [state detail]
                                         (set-status! :discord (cond-> {:state state}
                                                                 detail (assoc :detail detail)))))))
           ;; apart from reading, as the graph takes longer to take it in
           :messages  (util/poller 10000 discord/record!)
           :race      (util/poller 30000
                                   #(-> (race/poll!)
                                        (.then (fn [] (set-status! :race {:state :ok})))
                                        (.catch (fn [e] (set-status! :race {:state  :unavailable
                                                                            :detail (ex-message e)})))))
           :docker    (util/poller 5000
                                   #(docker/poll!
                                     (fn [state detail]
                                       (set-status! :docker (cond-> {:state state}
                                                              detail (assoc :detail detail))))))}))

(defn- start-recording!
  "If that was on the last time."
  []
  (.then (activity/open! (path/join (.getPath app "userData") "activity")
                         #(rf/dispatch [:activity/seen % (activity/status)]))
         #(when (get-in @db/app-db [:recording :on?]) (record-activity!))))

(defn ^:dev/after-load reload!
  "Development only. Swaps in new code behind the open windows; the log, what is known
  about each resource and what you are looking at stay as they are."
  []
  (when (windows/open? :main)
    (doseq [{:keys [stop]} (vals @pollers)] (stop))
    (activity/stop!)
    (files/stop!)
    (windows/listen!)
    (feeds/restart! #(when (session/outdated?) (rf/dispatch-sync [:graph/replay])))
    (start-adapters!)
    (start-recording!)))

(defn- fail! [e]
  (.showErrorBox dialog "Akashi could not start" (or (ex-message e) (str e)))
  (.exit app 1))

(defn- keep!
  "Graph views and workspaces come back as they were. They are how you look at things,
  not something that happened, so they are not in the log."
  [k valid? what]
  (let [file (path/join (.getPath app "userData") (str (name k) ".edn"))]
    (when-let [before (saved/load! file valid?)] (rf/dispatch-sync [:saved/restore k before]))
    (add-watch db/app-db [::keep k]
               (fn [_ _ old new]
                 (when-not (identical? (k old) (k new))
                   (try (saved/save! file (k new))
                        (catch :default e
                          (rf/dispatch [:toast/error (str "Your " what " can't be saved: " (ex-message e))]))))))))

(defn- save-graph!
  "So that the next start goes on from here. Not while you look at the past: what was there
  before is still right, only older."
  []
  (let [{:keys [events cursor]} @db/app-db]
    (when (and (seq events) (nil? cursor))
      (try
        (index/of @session/graph) ; while what changed is still in memory
        (session/forget-earlier!)
        (disk/save! @session/graph (peek events) {:sweep? true})
        (catch :default e ; the log has it all
          (rf/dispatch [:toast/error (str "The graph can't be saved, so the next start takes longer: " (ex-message e))]))))))

(defn- saved-graph
  "The graph on disk. If there is none of use it is written first, and then read like any
  other: a large one and all that is made from it don't fit in memory together. Without a disk
  that can be written it is made in memory, as the promise then gives nil."
  [events]
  (let [load #(disk/saved events session/near)]
    (-> (js/Promise. (fn [resolve]
                       (disk/open! (path/join (.getPath app "userData") "graph.db"))
                       (resolve (try (load) (catch :default e (js/console.error "The saved graph can't be used" e))))))
        (.then (fn [found]
                 (or found
                     (when (seq events)
                       (disk/start-over!)
                       (disk/save! (projection/graph events) (peek events) {})
                       ;; what was made goes from memory once this function is done
                       (.then (js/Promise. (fn [resolve] (js/setTimeout resolve 50))) load)))))
        (.catch (fn [e]
                  (js/console.error "The graph can't be saved" e)
                  (disk/close!)
                  nil)))))

(def ^:private save-every "Five minutes. Writing what changed can take a second or two." (* 5 60 1000))

(defn- start! []
  (try
    (session/on-change! ::disk #(disk/note! %))
    (windows/listen!)
    (-> (let [page   (windows/open! :main)
              read!  (fn []
                       (when-not (store/open?) (store/open! (path/join (.getPath app "userData") "events.edn")))
                       (store/events))
              loaded (session/load! read! saved-graph page)] ; which first resets the session
          (keep! :graphs graphs/valid? "graph views")
          (keep! :inspectors inspectors/valid? "inspectors")
          (keep! :workspaces desktop/valid? "workspaces")
          (keep! :recording #(boolean? (:on? %)) "choice to record what you do")
          loaded)
        (.then (fn []
                 (js/setInterval #(save-graph!) save-every)
                 (.on app "will-quit" (fn [] (save-graph!) (disk/close!)))
                 (store/listen! (fn [events]
                                  (rf/dispatch [:events/recorded events])
                                  (activity/graph-news! events)))
                 (start-adapters!)
                 (start-recording!)))
        (.catch fail!))
    (catch :default e (fail! e))))

(defn main []
  (when-let [home (.. process -env -AKASHI_HOME)]
    (.setPath app "userData" (path/resolve home)))
  ;; two writers would interleave sequence numbers
  (if-not (.requestSingleInstanceLock app)
    (.quit app)
    (do
      (.on app "second-instance" (fn [] (windows/open! :main)))
      (.on app "window-all-closed" (fn [] (.quit app)))
      (.then (.whenReady app) start!))))
