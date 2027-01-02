(ns akashi.main.activity
  "Records what you do, while that is switched on: every key you press in any program, by
  way of `xinput`, what i3 does, and the commands Emacs runs, which a hook tells over a
  socket. That includes passwords, so it has files of its own that only you can read, apart
  from the log of the graph, and keys are the first to go. See activity.cljc for the entries."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["net" :as net]
            ["os" :as os]
            ["path" :as path]
            ["process" :as process]
            ["readline" :as readline]
            [akashi.activity :as activity]
            [akashi.main.emacs :as emacs]
            [akashi.main.files :as files]
            [akashi.main.i3 :as i3]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]
            [shadow.resource :as rc]))

(defonce ^:private state
  (atom {:dir nil :on-news nil :use activity/no-use :setup nil
         :stops []        ; what ends the recording
         :later nil       ; entries that came in while reading what was used before
         :cleaner nil     ; the timer that removes old files, whether or not we record
         :window nil      ; the X window with the focus
         :emacs nil}))    ; the connection of the hook

(defonce ^:private waiting (atom []))
(defonce ^:private counter (atom 0))

;; --- files -------------------------------------------------------------------

(def ^:private keep-days {"keys" 30 "actions" 90})

(defn- day [ms]
  (let [d (js/Date. ms) two #(.padStart (str %) 2 "0")]
    (str (.getFullYear d) "-" (two (inc (.getMonth d))) "-" (two (.getDate d)))))

(defn- file-of [{:keys [source at]}]
  (path/join (:dir @state) (str (if (= :keys source) "keys" "actions") "-" (day at) ".jsonl")))

(defn- recorded
  "[kind day path] of the files there are, oldest first."
  []
  (sort (for [name (fs/readdirSync (:dir @state))
              :let [[_ kind day] (re-matches #"(keys|actions)-(\d{4}-\d\d-\d\d)\.jsonl" name)] :when kind]
          [kind day (path/join (:dir @state) name)])))

(defn- write! [entries]
  (doseq [[file entries] (group-by file-of entries)]
    (fs/appendFileSync file (str (str/join "\n" (map #(js/JSON.stringify (clj->js %)) entries)) "\n")
                       #js {:mode 0600})))

(defn- drop-old! []
  (try
    (doseq [[kind d file] (recorded)
            :when (neg? (compare d (day (- (js/Date.now) (* 86400000 (keep-days kind))))))]
      (fs/rmSync file))
    (catch :default e (js/console.error "could not remove old recordings:" (ex-message e)))))

(defn- read-use!
  "What was used according to the files as they are now, a line at a time."
  []
  (reduce (fn [done [file size]]
            (if (zero? size)
              done
              (.then done
                     (fn [use]
                       (js/Promise.
                        (fn [resolve]
                          (let [use   (volatile! use)
                                input (fs/createReadStream file #js {:end (dec size)})
                                lines (readline/createInterface #js {:input input})]
                            (.on input "error" #(resolve @use)) ; it may be gone by now
                            (.on lines "line"
                                 (fn [line]
                                   ;; one cut short by a crash says nothing
                                   (when-let [e (try (js->clj (js/JSON.parse line) :keywordize-keys true)
                                                     (catch :default _ nil))]
                                     (vswap! use activity/count-in (update e :source keyword)))))
                            (.on lines "close" #(resolve @use)))))))))
          (js/Promise.resolve activity/no-use)
          (vec (for [[kind _ file] (recorded) :when (= "actions" kind)] [file (.-size (fs/statSync file))]))))

(defn forget-keys!
  "Removes every key press there is on disk."
  []
  (doseq [[kind _ file] (recorded) :when (= "keys" kind)] (fs/rmSync file))
  (swap! waiting (partial filterv #(not= :keys (:source %)))))

;; --- taking in ---------------------------------------------------------------

(defn- flush! []
  (when-let [entries (seq @waiting)]
    (reset! waiting [])
    (write! (remove #(= :graph (:source %)) entries)) ; those have a log
    (swap! state #(if (:later %)
                    (update % :later into entries)
                    (update % :use (partial reduce activity/count-in) entries)))
    ((:on-news @state) (filterv #(not= "origin" (:what %)) entries))))

(defn- take-in! [source entry]
  (when (empty? @waiting) (js/setTimeout flush! 120))
  (swap! waiting conj (merge {:n (swap! counter #(max (inc %) (js/Date.now))) :at (js/Date.now)}
                             entry {:source source})))

(defn- child!
  "Runs a program and calls `f` with each line it writes. Starts it again if it ends."
  [program args f]
  (let [now     (atom nil)
        ended?  (atom false)
        end!    #(do (reset! ended? true) (some-> ^js @now .kill))]
    (letfn [(run []
              (when-not @ended?
                (let [child (cp/spawn program (clj->js args) #js {:stdio #js ["ignore" "pipe" "ignore"]})]
                  (reset! now child)
                  (.on (readline/createInterface #js {:input (.-stdout child)}) "line"
                       #(when-not @ended? (f %))) ; it may have more to say after it was told to end
                  (.on child "error" (fn [_]))
                  (.on child "close" #(when-not @ended? (js/setTimeout run 3000))))))]
      (run)
      (.once process "exit" end!)
      #(do (.removeListener process "exit" end!) (end!)))))

(defn- watch-keys! []
  (let [names (atom {}) held (atom {})
        learn! (fn [] (.then (util/exec "xmodmap" ["-pke"]) #(reset! names (activity/keymap %)) (constantly nil)))
        timer  (js/setInterval learn! 60000)] ; the layout may change
    (learn!)
    ;; of the master keyboard, or each key would be told once more by the real one
    (let [end! (child! "xinput" ["test-xi2" "--root" "3"]
                       (fn [line]
                         (let [[now key] (activity/read-keys @held @names line)]
                           (reset! held now)
                           (when key
                             (take-in! :keys (cond-> (assoc key :what "key")
                                               (:window @state) (assoc :window (:window @state))))))))]
      #(do (js/clearInterval timer) (end!)))))

(defn- window-id [xid] (or (i3/window-id xid) (str "window:" xid)))

(defn- watch-i3! []
  (child! "i3-msg" ["-t" "subscribe" "-m" "[\"window\",\"workspace\",\"binding\"]"]
          (fn [line]
            (when-let [{:keys [what window] :as entry}
                       (some-> (try (js->clj (js/JSON.parse line) :keywordize-keys true) (catch :default _ nil))
                               (activity/of-i3 window-id))]
              (when (= "focus" what) (swap! state assoc :window window))
              (take-in! :i3 entry)))))

;; --- Emacs -------------------------------------------------------------------

(defn- of-emacs
  "What the hook said, with ids for the names of buffers: those are never written."
  [{:keys [buffer to saves xid mode] :as said}]
  (let [saved (when (seq saves) (files/file-id saves))]
    (into {} (remove (comp nil? val))
          (assoc said
                 :buffer (some-> buffer emacs/id-of)
                 :to     (some-> to emacs/id-of)
                 :saves  (when (and saved (store/resource saved)) saved)
                 :mode   (some-> mode activity/short-mode)
                 :xid    nil
                 :window (some-> xid (js/parseInt 10) window-id)))))

(defn- watch-emacs! []
  (let [ours   (not-empty (.. process -env -XDG_RUNTIME_DIR))
        ;; always the same one, so that a crash leaves nothing that stays. Where others can
        ;; write too, one that nobody can have made before us
        dir    (if ours
                 (path/join ours (str "akashi-" (.getuid process) "-" (js/Math.abs (hash (:dir @state)))))
                 (fs/mkdtempSync (path/join (os/tmpdir) "akashi-")))
        ended? (atom false)
        socket (path/join dir "emacs")
        server (net/createServer
                (fn [^js connection]
                  (when @ended? (.destroy connection))
                  (some-> ^js (:emacs @state) .destroy)
                  (swap! state assoc :emacs connection)
                  (.on connection "error" (fn [_]))
                  (.on connection "close" #(when (identical? connection (:emacs @state)) (swap! state assoc :emacs nil)))
                  (.on (readline/createInterface #js {:input connection}) "line"
                       (fn [line]
                         (when-not @ended?
                           (.write connection ".") ; the hook ends itself if nobody listens
                           (when-let [said (try (js->clj (js/JSON.parse line) :keywordize-keys true) (catch :default _ nil))]
                             (take-in! :emacs (of-emacs said))))))))
        clean! #(fs/rmSync dir #js {:recursive true :force true})
        ;; Emacs may be started, or started again, at any time
        look!  (fn []
                 (when (and (not @ended?) (emacs/running?) (nil? (:emacs @state)))
                   (-> (emacs/load! (rc/inline "akashi/main/emacs-watch.el") socket)
                       (.then #(emacs/ask-setup!))
                       (.then (fn [setup]
                                (swap! state assoc :setup setup)
                                ((:on-news @state) [])))
                       (.catch #(js/console.error "could not watch Emacs:" (ex-message %))))))]
    (.on server "error" (fn [_]))
    (when ours
      (clean!)
      (fs/mkdirSync dir #js {:mode 0700}))
    (.listen server socket)
    (.once process "exit" clean!)
    (let [{:keys [stop]} (util/poller 3000 #(js/Promise.resolve (look!)))]
      (fn []
        (reset! ended? true)
        (stop)
        (some-> ^js (:emacs @state) .destroy)
        (.close server)
        (.removeListener process "exit" clean!)
        (clean!)))))

;; --- on and off --------------------------------------------------------------

(def ^:private quiet
  "Sources of news that are not something you did, or are told by their own entries."
  #{:processes :i3 :emacs :docker :deps :race :activity :sessions :log})

(defn graph-news!
  "What changed on the graph, for what was recorded to be linked to."
  [events]
  (when (seq (:stops @state))
    ;; a thousand files at once, such as after switching branches, are one thing that happened
    (doseq [{:event/keys [source type data]} (take 20 events)
            :when (and (not (quiet source)) (#{:resource/observed :resource/removed} type))
            :let [{:resource/keys [id kind label]} data]]
      (take-in! :graph (cond-> {:what (if (= :resource/removed type) "gone" "changed") :id id}
                         kind (assoc :kind kind) label (assoc :label label))))))

(defn stop! []
  (doseq [f (:stops @state)] (f))
  (flush!)
  (swap! state assoc :stops [] :window nil))

(defn start!
  "Records until `stop!`. `focused` is the window with the focus, if known. If one of the
  sources can't be watched it throws, and then watches none."
  [focused]
  (when (empty? (:stops @state))
    (swap! state assoc :window focused)
    (try
      (doseq [watch! [watch-emacs! watch-i3! watch-keys!]]
        (let [end! (watch!)] (swap! state update :stops conj end!)))
      (catch :default e
        (stop!)
        (throw e)))))

(defn open!
  "Reads what was used before from `dir`, where from now on nothing is kept for too long.
  `on-news` gets new entries."
  [dir on-news]
  (fs/mkdirSync dir #js {:recursive true :mode 0700})
  (some-> (:cleaner @state) js/clearInterval)
  (swap! state assoc :dir dir :on-news on-news :later []
         :cleaner (doto (js/setInterval drop-old! 3600000) (.unref)))
  (drop-old!)
  (.then (read-use!)
         (fn [use]
           (swap! state #(assoc % :use (reduce activity/count-in use (:later %)) :later nil))
           (on-news []))))

;; --- what came of it ---------------------------------------------------------

(defn- size-of [dir]
  (.then (util/exec "du" ["-sk" dir] {:timeout 60000}) #(* 1024 (js/parseInt % 10)) (constantly nil)))

(defn- old-packages
  "Folders with packages for other versions of Emacs than the one that runs."
  [{:keys [home packages-in]}]
  (let [dir  (path/join home "elpa")
        ours (first (str/split (path/relative dir (or packages-in dir)) (re-pattern path/sep)))
        old  (when (and (seq ours) (not= ".." ours) (fs/existsSync dir))
               (filter #(and (re-matches #"\d+\.\d+" %) (not= ours %)) (fs/readdirSync dir)))]
    (.then (js/Promise.all (for [version old :let [dir (path/join dir version)]]
                             (.then (size-of dir) (fn [size] {:version version :dir dir :size size}))))
           vec)))

(defn- others
  "How many layers there are in the clone that are not used."
  [{:keys [home layers]}]
  (let [used  (into #{} (map #(str/replace (:dir %) #"/$" "")) layers)
        dir   (path/join home "layers")
        folders (fn [dir] (for [^js e (fs/readdirSync dir #js {:withFileTypes true}) :when (.isDirectory e)] (path/join dir (.-name e))))
        all   (when (fs/existsSync dir)
                (mapcat #(if (str/starts-with? (path/basename %) "+") (folders %) [%]) (folders dir)))]
    (count (remove used all))))

(defn report
  "Resolves to what is used of Spacemacs, or to nil without it. `clone?` is asked rarely, as
  measuring folders takes a while."
  []
  (let [{:keys [use setup]} @state]
    (if (:layers setup)
      (.then (or (:old setup)
                 (let [asked (old-packages setup)] (swap! state assoc-in [:setup :old] asked) asked))
             #(assoc (activity/report use setup) :old % :others (others setup)))
      (js/Promise.resolve nil))))

(defn record!
  "Puts what was learnt on the graph."
  []
  (let [{:keys [use setup]} @state]
    ;; without Emacs nothing is known of the layers, which doesn't mean they are gone
    (when (:layers setup)
      (store/reconcile! :activity (map #(apply store/snapshot %) (activity/resources use setup))))))

(defn status [] {:emacs? (some? (:emacs @state))})
