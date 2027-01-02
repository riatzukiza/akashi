(ns akashi.main.windows
  "The open windows and their line to the main process. A window holds no data of its
  own: it names the views it shows, gets patches for them, and sends back events."
  (:require ["electron" :refer [app BrowserWindow dialog ipcMain webContents]]
            ["path" :as path]
            ["url" :as url]
            [akashi.graphs :as graphs]
            [akashi.inspectors :as inspectors]
            [akashi.main.feeds :as feeds]
            [akashi.main.session :as session]
            [akashi.walk :as walk]
            [akashi.wire :as wire]
            [cljs.reader :as reader]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(def stays?
  "Whether the app goes on without windows, for what asks for the graph, see api.cljs. It then starts without
  one as well, and starting it again opens one."
  (= "1" (.. js/process -env -AKASHI_DAEMON)))

(def ^:private app-name "What windows are called after, to tell two that run apart."
  (or (not-empty (.. js/process -env -AKASHI_NAME)) "Akashi"))

(defonce ^:private windows (atom {})) ; :main or the panel it shows, to BrowserWindow

(def ^:private page-url
  (if ^boolean js/goog.DEBUG
    "http://localhost:8280/dev.html" ; served by `npm run dev`
    (str (url/pathToFileURL (path/join js/__dirname "public" "index.html")))))

(def ^:private shapes
  {:main      {:title "Akashi" :width 1440 :height 900 :minWidth 960 :minHeight 600}
   :sidebar   {:title "Akashi: Overview" :width 320 :height 900 :minWidth 220 :minHeight 300}
   :reader    {:title "Akashi: Closer look" :width 1100 :height 950 :minWidth 420 :minHeight 300}
   :desktop   {:title "Akashi: Workspaces" :width 1000 :height 700 :minWidth 320 :minHeight 240}
   :emacs     {:title "Akashi: Emacs" :width 1100 :height 750 :minWidth 320 :minHeight 240}
   :documents {:title "Akashi: Documents" :width 1300 :height 900 :minWidth 420 :minHeight 300}
   :discord   {:title "Akashi: Discord" :width 1200 :height 850 :minWidth 420 :minHeight 300}
   :activity  {:title "Akashi: Activity" :width 1200 :height 800 :minWidth 320 :minHeight 240}
   :race      {:title "Akashi: Race to Zero" :width 1200 :height 850 :minWidth 320 :minHeight 300}
   :layout    {:title "Akashi: Layout" :width 1200 :height 850 :minWidth 520 :minHeight 300}
   :walk      {:title "Akashi: Walkthrough" :width 560 :height 900 :minWidth 320 :minHeight 300}
   :timeline  {:title "Akashi: Timeline" :width 1000 :height 130 :minWidth 400 :minHeight 110}})

(defn- shape [k]
  (or (shapes k)
      (when-let [id (inspectors/panel->id k)]
        {:title (str "Akashi: " (inspectors/title id)) :width 440 :height 900 :minWidth 280 :minHeight 300})
      (when-let [n (walk/panel->n k)]
        {:title (str "Akashi: View " n) :width 900 :height 900 :minWidth 320 :minHeight 200})
      {:title (str "Akashi: Graph " (graphs/panel->id k))
       :width 1200 :height 900 :minWidth 420 :minHeight 300}))

(defn open? [k] (contains? @windows k))

(defn current
  "The one you are using, for a dialog to belong to."
  []
  (or (.getFocusedWindow BrowserWindow) (:main @windows)))

(defn xid "The X window of a panel, or nil." [k]
  (when-let [^js w (@windows k)] (when-not (.isDestroyed w) (.readUInt32LE (.getNativeWindowHandle w) 0))))

(defn panel-of
  "Which of ours an X window is."
  [xid]
  (some (fn [[k ^js w]]
          (when (and (not (.isDestroyed w)) (= xid (.readUInt32LE (.getNativeWindowHandle w) 0))) k))
        @windows))

(defn close!
  "Closes a panel's window, which puts it back in the main one."
  [k]
  (when-let [^js w (when-not (= :main k) (@windows k))] (.close w)))

(defn- closed! [k]
  (swap! windows dissoc k)
  (cond
    (or (= walk/guide k) (walk/panel->n k)) (rf/dispatch [:walk/closed k])
    (not= :main k) (rf/dispatch [:panel/attach k])
    stays?         (doseq [^js w (vals @windows)] (.close w)) ; panels are no use without the graph
    :else          (.quit app)))

(defn- keep-drafts!
  "Closing the main window ends the app, and with it what was typed but not saved. An app that
  stays still has it, until it ends."
  [^js w ^js e]
  (when-let [ids (seq (keys (:drafts @db/app-db)))]
    (when (zero? (.showMessageBoxSync
                  dialog w
                  #js {:type "warning" :buttons #js ["Cancel" (if stays? "Close anyway" "Discard and quit")]
                       :defaultId 0 :cancelId 0
                       :message (str "Unsaved changes in "
                                     (str/join ", " (map #(path/basename %) ids)))}))
      (.preventDefault e))))

(defn- load-page!
  "Resolves once the page is there, or its window is not. Tries again a few times first, as
  the server of a debug build may be busy."
  [^js w url tries]
  (.catch (.loadURL w url)
          (fn [e]
            (cond
              (.isDestroyed w) nil
              (pos? tries)     (.then (js/Promise. (fn [resolve] (js/setTimeout resolve 1000)))
                                      #(when-not (.isDestroyed w) (load-page! w url (dec tries))))
              :else
              (.showErrorBox dialog "Akashi could not load its page"
                             (str (ex-message e)
                                  (when ^boolean js/goog.DEBUG
                                    "\n\nThis is a debug build. Is `npm run dev` running?")))))))

(defn open!
  "Opens a window, or brings the one there is to the front. Returns a promise for a new one,
  which resolves once its page is there. A page that is asked for just before this process is
  busy for long never comes. `aside?` leaves the focus where it is."
  [k & [{:keys [aside?]}]]
  (if-let [^js w (@windows k)]
    (do (when (.isMinimized w) (.restore w))
        (.focus w))
    (let [w (BrowserWindow.
             (clj->js (assoc (update (shape k) :title str/replace-first "Akashi" app-name)
                             :backgroundColor "#12161c"
                             :show            (not aside?)
                             :webPreferences {:preload          (path/join js/__dirname "preload.js")
                                              :contextIsolation true
                                              :sandbox          true
                                              :nodeIntegration  false})))
          contents (.-webContents w)
          id       (.-id contents)]
      (swap! windows assoc k w)
      (when aside? (.showInactive w))
      (when (= :main k) (.on w "close" #(keep-drafts! w %)))
      (.on w "closed" #(closed! k))
      (.on w "page-title-updated" (fn [^js e] (.preventDefault e)))
      (.setWindowOpenHandler contents (fn [_] #js {:action "deny"}))
      (.on contents "will-navigate" (fn [^js e] (.preventDefault e)))
      ;; a page that reloads starts without copies, like a new one
      ;; Not when it is only about to: what is prevented above starts too, and the page stays
      (.on contents "did-navigate" #(feeds/close! id))
      (.on contents "render-process-gone" #(feeds/close! id))
      (.on contents "destroyed" #(feeds/close! id))
      (load-page! w (str page-url "#" (name k)) 3))))

(defn- handle!
  "Registers a channel that takes EDN and that only our own page may call."
  [channel f]
  (.removeHandler ipcMain channel) ; there is one already after a hot reload
  (.handle ipcMain channel
           (fn [^js event payload]
             (when-not (= page-url (some-> event .-senderFrame .-url (str/split #"#") first))
               (throw (js/Error. "Unknown sender")))
             (f (.. event -sender -id) (reader/read-string payload))
             nil)))

(defn listen! []
  (feeds/connect!
   (fn [id patches]
     (when-let [^js contents (.fromId webContents id)]
       (when-not (.isDestroyed contents)
         (wire/write! patches #(.send contents "akashi:patches" %))))))
  (handle! "akashi:watch" (fn [window [id query]] (feeds/watch! window id query)))
  (handle! "akashi:unwatch" feeds/unwatch!)
  (handle! "akashi:dispatch"
           (fn [_ event]
             (when-not (session/from-windows (first event))
               (throw (js/Error. (str "Not for windows: " (pr-str (first event))))))
             (rf/dispatch event))))
