(ns akashi.main.core
  (:require ["electron" :refer [app dialog shell]]
            ["path" :as path]
            ["process" :as process]
            [akashi.main.commands :as commands]
            [akashi.main.deps :as deps]
            [akashi.main.docker :as docker]
            [akashi.main.feeds :as feeds]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.processes :as processes]
            [akashi.main.session :as session]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [akashi.main.windows :as windows]
            [re-frame.core :as rf]
            [re-posh.core :as rp]))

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

(defn- after-command! [{:command/keys [type]}]
  (case (namespace type)
    "workspace" (sync-roots!)
    "process"   (poke! :processes)
    "git"       (poke! :git)
    "docker"    (poke! :docker)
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

(rf/reg-fx :window/open windows/open!)

(defn- start-adapters! []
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
           :github    (util/poller 5000
                                   #(github/poll!
                                     (fn [state detail]
                                       (set-status! :github (cond-> {:state state}
                                                              detail (assoc :detail detail))))))
           :docker    (util/poller 5000
                                   #(docker/poll!
                                     (fn [state detail]
                                       (set-status! :docker (cond-> {:state state}
                                                              detail (assoc :detail detail))))))}))

(defn ^:dev/after-load reload!
  "Development only. Swaps in new code behind the open windows; the log, what is known
  about each resource and what you are looking at stay as they are."
  []
  (when (windows/open? :main)
    (doseq [{:keys [stop]} (vals @pollers)] (stop))
    (files/stop!)
    (windows/listen!)
    ;; replayed in case the projection is what changed
    (feeds/restart! #(rf/dispatch-sync [:graph/replay]))
    (start-adapters!)))

(defn- fail! [e]
  (.showErrorBox dialog "Akashi could not start" (or (ex-message e) (str e)))
  (.exit app 1))

(defn- start! []
  (try
    (store/open! (path/join (.getPath app "userData") "events.edn"))
    (rp/connect! session/conn)
    (windows/listen!)
    (windows/open! :main)
    (-> (session/load! store/events)
        (.then (fn []
                 (store/listen! #(rf/dispatch [:events/recorded %]))
                 (start-adapters!)))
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
