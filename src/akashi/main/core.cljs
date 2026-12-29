(ns akashi.main.core
  (:require ["electron" :refer [app BrowserWindow dialog ipcMain shell]]
            ["path" :as path]
            ["process" :as process]
            ["url" :as url]
            [akashi.main.commands :as commands]
            [akashi.main.deps :as deps]
            [akashi.main.docker :as docker]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.processes :as processes]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [cljs.reader :as reader]))

(defonce ^:private window (atom nil))
(defonce ^:private status (atom {}))
(defonce ^:private pollers (atom {}))

(def ^:private page-url
  (if ^boolean js/goog.DEBUG
    "http://localhost:8280/dev.html" ; served by `npm run dev`
    (str (url/pathToFileURL (path/join js/__dirname "public" "index.html")))))

(defn- send! [channel value]
  (when-let [^js w @window]
    (when-not (.isDestroyed w)
      (.send (.-webContents w) channel (pr-str value)))))

(defn- set-status! [k v]
  (when (not= v (get @status k))
    (swap! status assoc k v)
    (send! "akashi:status" @status)))

(defn- poke! [k]
  (when-let [f (get-in @pollers [k :poke])] (f)))

(defn- drop-status! [stale?]
  (swap! status #(into {} (remove (comp stale? key)) %))
  (send! "akashi:status" @status))

(defn- sync-roots! []
  (let [roots (store/roots)]
    (drop-status! #(and (vector? %) (not (roots (second %))))))
  (files/sync-roots! (.getPath app "userData")
                     (fn [root state]
                       (set-status! [:root root] {:state state})
                       (poke! :git)
                       (poke! :deps))))

(def ^:private ui
  {:confirm
   (fn [question]
     (.then (.showMessageBox dialog @window
                             #js {:type "warning" :message question
                                  :buttons #js ["Cancel" "Continue"]
                                  :defaultId 0 :cancelId 0})
            #(= 1 (.-response ^js %))))
   :choose-directory
   (fn []
     (.then (.showOpenDialog dialog @window #js {:properties #js ["openDirectory"]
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

(defn- handle!
  "Registers an EDN-in, EDN-out channel that only our own page may call."
  [channel f]
  (.removeHandler ipcMain channel) ; there is one already after a hot reload
  (.handle ipcMain channel
           (fn [^js event payload]
             (if (= page-url (some-> event .-senderFrame .-url))
               (.then (js/Promise.resolve (f (reader/read-string payload))) pr-str)
               (js/Promise.reject (js/Error. "Unknown sender"))))))

(defn- register-ipc! []
  (handle! "akashi:load" (fn [_] {:events (store/events) :status @status}))
  (handle! "akashi:inspect" commands/inspect)
  (handle! "akashi:command"
           (fn [cmd]
             (.then (commands/execute! ui cmd)
                    (fn [result]
                      (when (:ok result) (after-command! cmd))
                      result)))))

(defn- open-window! []
  (let [w (BrowserWindow.
           #js {:width 1440 :height 900 :minWidth 960 :minHeight 600
                :backgroundColor "#12161c"
                :title "Akashi"
                :webPreferences #js {:preload          (path/join js/__dirname "preload.js")
                                     :contextIsolation true
                                     :sandbox          true
                                     :nodeIntegration  false}})
        contents (.-webContents w)]
    (reset! window w)
    (.setWindowOpenHandler contents (fn [_] #js {:action "deny"}))
    (.on contents "will-navigate" (fn [^js e] (.preventDefault e)))
    (.catch (.loadURL w page-url)
            (fn [e]
              (.showErrorBox dialog "Akashi could not load its page"
                             (str (ex-message e)
                                  (when ^boolean js/goog.DEBUG
                                    "\n\nThis is a debug build. Is `npm run dev` running?")))))))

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
  "Development only. Swaps in new code behind the open window; the log and what is
  known about each resource stay as they are."
  []
  (when @window
    (doseq [{:keys [stop]} (vals @pollers)] (stop))
    (files/stop!)
    (register-ipc!)
    (start-adapters!)))

(defn- start! []
  (try
    (store/open! (path/join (.getPath app "userData") "events.edn"))
    (store/listen! #(send! "akashi:events" %))
    (register-ipc!)
    (open-window!)
    (start-adapters!)
    (catch :default e
      (.showErrorBox dialog "Akashi could not start" (or (ex-message e) (str e)))
      (.exit app 1))))

(defn main []
  (when-let [home (.. process -env -AKASHI_HOME)]
    (.setPath app "userData" (path/resolve home)))
  ;; two writers would interleave sequence numbers
  (if-not (.requestSingleInstanceLock app)
    (.quit app)
    (do
      (.on app "second-instance" (fn [] (some-> ^js @window .focus)))
      (.on app "window-all-closed" (fn [] (.quit app)))
      (.then (.whenReady app) start!))))
