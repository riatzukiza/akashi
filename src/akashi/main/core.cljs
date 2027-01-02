(ns akashi.main.core
  (:require ["electron" :refer [app dialog shell]]
            ["fs" :as fs]
            ["path" :as path]
            ["process" :as process]
            [akashi.desktop :as desktop]
            [akashi.graphs :as graphs]
            [akashi.inspectors :as inspectors]
            [akashi.log :as log]
            [akashi.main.activity :as activity]
            [akashi.main.api :as api]
            [akashi.main.background :as background]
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
            [akashi.main.old-log :as old-log]
            [akashi.main.partial :as partial]
            [akashi.main.origins :as origins]
            [akashi.main.processes :as processes]
            [akashi.main.race :as race]
            [akashi.main.remote :as remote]
            [akashi.main.session :as session]
            [akashi.main.sessions :as sessions]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [akashi.main.windows :as windows]
            [akashi.projection :as projection]
            [cljs.reader :as reader]
            [clojure.string :as str]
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
(def ^:private agents-workspace "agents")

(rf/reg-fx
 :window/open-aside ; on a workspace of their own, so that what an agent does is not in your way
 (fn [panels]
   (doseq [k panels]
     (windows/open! k {:aside? true})
     ;; i3 has it a moment after it is shown
     (doseq [ms [150 600]]
       (js/setTimeout #(when-let [x (when (i3/running?) (windows/xid k))]
                         (.catch (i3/send! [(str "[id=" x "] move container to workspace " agents-workspace)]) (constantly nil)))
                      ms)))))

(rf/reg-fx :walk/open (fn [panels] (doseq [k panels] (windows/open! k {:aside? true}))))

(rf/reg-fx
 :session/look-at ; a file in a worktree, shown where the one it is a copy of would be
 (fn [{:keys [path on-result]}]
   (-> (js/Promise.resolve) (.then #(sessions/look-at path)) (.catch (fn [e] {:error (ex-message e)}))
       (.then #(rf/dispatch (conj on-result %))))))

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
            (seq (get-in @db/app-db [:walk :views]))
            (< 60000 (- (js/Date.now) @documents-read)))
    (reset! documents-read (js/Date.now))
    (.then (documents/scan!)
           (fn [changed]
             ;; the watchers come first, or what they report would go from us to them each time
             (when (< 30 (js/process.uptime)) (documents/record!))
             (doseq [id (distinct (cons (session/document @db/app-db) (map :id (get-in @db/app-db [:walk :views]))))]
               (when (some-> (documents/id->path id) changed) (rf/dispatch [:resource/inspect id])))))))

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
  (origins/open! (.getPath app "userData"))
  (sessions/open! (.getPath app "userData"))
  (api/listen-to-hooks! (fn [program session event] (sessions/hooked! program session event) (poke! :sessions)))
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
                                                              detail (assoc :detail detail))))
                                     (origins/used)))
           :origins   (util/poller 30000 #(origins/poll! (sessions/projects)))
           :discord   (util/poller 1000
                                   #(when (messages/open?)
                                      (discord/poll!
                                       (fn [state detail]
                                         (set-status! :discord (cond-> {:state state}
                                                                 detail (assoc :detail detail)))))))
           ;; apart from reading, as the graph takes longer to take it in
           :messages  (util/poller 10000 discord/record!)
           :sessions  (util/poller 2000 #(sessions/poll! (fn [touched] (doseq [[id files] touched] (rf/dispatch [:session/touched id files])))))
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

(defn- start-api!
  "Only when asked for, with AKASHI_API=1."
  []
  (when (= "1" (.. process -env -AKASHI_API))
    (let [failed (fn [e] (js/console.error "Other programs can't ask for the graph" e)
                   (rf/dispatch [:toast/error (str "Other programs can't ask for the graph: " (ex-message e))]))]
      (try (.catch (api/start! (.getPath app "userData")) failed)
           (catch :default e (failed e))))))

(defn ^:dev/after-load reload!
  "Development only. Swaps in new code behind the open windows; the log, what is known
  about each resource and what you are looking at stay as they are."
  []
  (when (or windows/stays? (windows/open? :main))
    (start-api!)
    (doseq [{:keys [stop]} (vals @pollers)] (stop))
    (activity/stop!)
    (files/stop!)
    (windows/listen!)
    (feeds/restart! #(when (and (not (session/growing?)) (session/outdated?)) (rf/dispatch-sync [:graph/replay])))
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
                   ;; an inspector that is tied to nothing was opened to follow an agent
                   (try (saved/save! file (cond->> (k new) (= :inspectors k) (filterv #(not= #{} (:from %)))))
                        (catch :default e
                          (rf/dispatch [:toast/error (str "Your " what " can't be saved: " (ex-message e))]))))))))

(def ^:private settle-ms "An app that quits closes its windows first, which isn't you who stops following." 3000)

(defn- keep-following!
  "Whom you follow, but not the windows: they open when there is something to see."
  []
  (let [file (path/join (.getPath app "userData") "following.edn") timer (atom nil)
        who  (saved/load! file #(or (nil? %) (= :all %) (string? %)))]
    (when who (rf/dispatch-sync [:saved/restore :following {:who who :panels []}]))
    (add-watch db/app-db ::following
               (fn [_ _ old new]
                 (when-not (= (:who (:following old)) (:who (:following new)))
                   (js/clearTimeout @timer)
                   (reset! timer (js/setTimeout #(try (saved/save! file (:who (:following @db/app-db)))
                                                      (catch :default e (rf/dispatch [:toast/error (str "Whom you follow can't be saved: " (ex-message e))])))
                                                settle-ms)))))))

(defn- save-graph!
  "So that the next start goes on from here. Not while you look at the past: what was there
  before is still right, only older."
  []
  (let [{:keys [log cursor]} @db/app-db]
    (when (and (pos? (:latest log 0)) (nil? cursor) (not (session/growing?)))
      (try
        (store/seal!)
        (index/of @session/graph) ; while what changed is still in memory
        (session/forget-earlier!)
        (disk/save! @session/graph (log/event-at (store/log) (:latest log)) {:sweep? true})
        (catch :default e ; the log has it all
          (rf/dispatch [:toast/error (str "The graph can't be saved, so the next start takes longer: " (ex-message e))]))))))

;; A long log takes minutes to take over, or to make a graph of. That happens in another
;; process, and meanwhile you have a part of the graph to go on with.

(defn- data [file] (path/join (.getPath app "userData") file))
(defn- grows! [news] (rf/dispatch [:graph/grows news]))

(defonce ^:private part (atom nil)) ; see akashi.main.partial, nil when all of the graph is there

(defn- part! [file] (when-not @part (reset! part (partial/start! file #(session/show-part! %1 %2)))))

(defn- in-background!
  "Tells how far `job` is as `what`. Calls `f` with anything else it tells."
  [job args what f]
  (grows! {:what what :done nil :of nil})
  (let [last (volatile! 0)]
    (background/start! job args
                     (fn [^js message]
                       (if-not (.-of message)
                         (f message)
                         (when (< 300 (- (js/Date.now) @last))
                           (vreset! last (js/Date.now))
                           (grows! {:done (.-done message) :of (.-of message)})))))))

(def ^:private long-log "In bytes. What is shorter takes a second or so, and needs no other process." 8000000)

(defn- open-log!
  "Resolves to the log. First takes over one from before it was a journal, and has what is known
  go up to its end."
  []
  (let [old    (data "events.edn")
        dir    (data "journal")
        to-do? (old-log/to-do? old dir)
        known! (fn [^js message] (when-let [file (.-known message)] (part! file)))]
    (-> (cond
          (store/open?) (js/Promise.resolve nil)
          (and to-do? (< long-log (.-size (fs/statSync old))))
          (in-background! "take over" [old dir] "Taking over your log, which happens once" known!)
          to-do? (old-log/take-over! old dir)
          (store/far-behind? dir)
          ;; if that fails, opening it does the same
          (.catch (in-background! "catch up" [dir] "Going through your log" known!) #(js/console.error %))
          :else (js/Promise.resolve nil))
        (.then (fn []
                 ;; before anything here writes to it
                 (when-let [{:keys [complete!]} @part]
                   (complete! (str dir "-known.db")))
                 (old-log/clean-up! dir) ; also what an earlier start left
                 (when-not (store/open?) (store/open! dir))
                 (store/log))))))

(defn- make-graph!
  "Writes the graph to disk and resolves to it. What was made goes from memory first."
  [log]
  (let [n (log/latest log)]
    (disk/start-over!)
    (disk/save! (projection/graph (log/upto log n)) (log/event-at log n) {})
    (.then (js/Promise. (fn [resolve] (js/setTimeout resolve 50))) #(disk/saved log session/near))))

(defn- can't-save! [e]
  (js/console.error "The graph can't be saved" e)
  (disk/close!)
  nil)

(defn- saved-graph
  "The graph on disk. If there is none of use it is written first, and then read like any
  other: a large one and all that is made from it don't fit in memory together. For a long log
  the promise gives :later, see `complete-graph!`. Without a disk that can be written it is made
  in memory, as the promise then gives nil."
  [log]
  (-> (js/Promise. (fn [resolve]
                     (disk/open! (data "graph.db"))
                     (resolve (try (disk/saved log session/near)
                                   (catch :default e (js/console.error "The saved graph can't be used" e))))))
      (.then (fn [found]
               (cond
                 found (do (when-let [{:keys [stop!]} @part] (stop!) (reset! part nil))
                           (rf/dispatch-sync [:graph/grown])
                           found)
                 (or @part (< long-log (store/size))) :later
                 (pos? (log/latest log)) (make-graph! log))))
      (.catch can't-save!)))

(defn- complete-graph!
  "Has all of the graph made, and then shown in place of a part of it."
  []
  (let [dir   (data "journal")
        file  (data "graph.db")
        ;; one that outlived its app may still be writing to another
        made  (str file "." (.-pid process) ".partial")
        known (str dir "-known.db")]
    (doseq [left (fs/readdirSync (data "")) :when (and (str/starts-with? left "graph.db.") (str/includes? left ".partial"))]
      (fs/rmSync (data left) #js {:force true}))
    (part! known)
    ((:complete! @part) known)
    (-> (in-background! "graph" [dir made] "Making your graph. The timeline comes with it"
                        (fn [^js message]
                          (when-let [text (.-written message)] ((:written! @part) (reader/read-string text)))))
        (.then (fn []
                 (disk/take! file made)
                 ;; however much has happened since
                 (disk/saved-slowly (store/log) ##Inf)))
        (.then (fn [found] (or found (throw (js/Error. "It doesn't belong to this log")))))
        (.catch (fn [e]
                  (js/console.error "The graph can't be made in another process" e)
                  (disk/open! file)
                  (make-graph! (store/log))))
        (.then (fn [found]
                 ((:stop! @part))
                 (session/complete! found disk/note!)))
        (.then (fn [] (reset! part nil) (save-graph!))))))

(def ^:private save-every "Five minutes. Writing what changed can take a second or two." (* 5 60 1000))

(defn- start! []
  (try
    ;; a part of the graph is not what is on disk
    (session/on-change! ::disk #(when-not (session/growing?) (disk/note! %)))
    (windows/listen!)
    (.on app "will-quit" (fn []
                           (doseq [{:keys [stop]} (vals @pollers)] (stop))
                           (api/stop!)
                           (sessions/save!)
                           (background/stop!) ; nothing it has done so far is needed
                           (session/stop-filling!)
                           (save-graph!)
                           (disk/close!)
                           (store/close!)))
    (-> (let [loaded (session/load! open-log! saved-graph (when-not windows/stays? (windows/open! :main)))] ; which first resets the session
          (keep! :graphs graphs/valid? "graph views")
          (keep! :inspectors inspectors/valid? "inspectors")
          (keep! :workspaces desktop/valid? "workspaces")
          (keep-following!)
          (keep! :recording #(boolean? (:on? %)) "choice to record what you do")
          (start-api!) ; which says so while the log isn't there yet
          loaded)
        (.then (fn []
                 (js/setInterval #(save-graph!) save-every)
                 (store/listen! (fn [events]
                                  (when-let [{:keys [take!]} @part] (take! events))
                                  (rf/dispatch [:events/recorded events])
                                  (activity/graph-news! events)))
                 (start-adapters!)
                 (start-recording!)
                 (when (session/growing?)
                   (.catch (complete-graph!)
                           (fn [e]
                             (js/console.error e)
                             (grows! {:what "Only a part of your graph is here" :done 0 :of 1})
                             (rf/dispatch [:toast/error (str "Only a part of your graph is here, as the rest can't be made: " (ex-message e))]))))))
        (.catch fail!))
    (catch :default e (fail! e))))

(defn- to-read
  "The document that `akashi read` names, from the arguments of a program."
  [args]
  (some #(second (re-matches #"--read=(/[\s\S]*)" %)) args))

(defn- to-follow [args] (some #(second (re-matches #"--follow=(.+)" %)) args))

(defn- open-again!
  "Somebody started Akashi while it runs: for its window, a document, or to follow an agent."
  [_ args]
  (let [file (to-read args) who (to-follow args)]
    (cond
      file (rf/dispatch [:document/open (files/file-id file)])
      who  (rf/dispatch [:session/follow (case who "all" :all "off" nil who)])
      :else (windows/open! :main))))

(defn main []
  (when-let [home (.. process -env -AKASHI_HOME)]
    (.setPath app "userData" (path/resolve home)))
  ;; two writers would interleave sequence numbers
  (if-not (.requestSingleInstanceLock app)
    (.quit app)
    (do
      (.on app "second-instance" open-again!)
      (.on app "window-all-closed" (fn [] (when-not windows/stays? (.quit app))))
      (.then (.whenReady app) start!))))
