(ns akashi.main.partial
  "A part of the graph to go on with while all of it is made. It comes from what is known of each
  resource, see akashi.main.known, in the order in which it is likely to be of use, and grows
  until it is large. That can be read while another process still writes it."
  (:require ["node:sqlite" :refer [DatabaseSync]]
            [akashi.projection :as projection]
            [clio.extern.js.lines :as lines]))

(def ^:private first-of-all
  "What is on this computer."
  ["repo" "project" "package" "branch" "directory" "file" "process" "container" "image" "missing" "namespace"
   "window" "desktop" "frame" "buffer" "layer" "elisp" "command" "shortcut"
   "github-repo" "pull-request" "issue" "alert" "person" "workflow" "run" "runner"
   "race" "category" "case" "solution" "server" "channel" "member" "site" "page"])

(def ^:private last-of-all "There can be hundreds of thousands." ["commit" "thread" "review" "comment" "attachment" "message"])

(def ^:private most "Of things. All of a large graph, twice, wouldn't fit in memory." 60000)
(def ^:private at-first "How many there are when it is shown for the first time." 2000)

(defn- now [] (js/performance.now))

(defn start!
  "Reads from the `file` and calls `show!` with a larger graph every now and then. Returns
  {:take! :written! :complete! :stop!}."
  [file show! & [{:keys [most at-first slice] :or {most most at-first at-first slice 12}}]]
  (let [read     (lines/reader)
        open     (fn [file]
                   (let [db (DatabaseSync. file #js {:readOnly true})]
                     {:db     db
                      :ask    (.prepare db "select rowid as n, source, at, body from latest where kind = ? and rowid > ? order by rowid limit 100")
                      :there? (.prepare db "select 1 from latest where id = ?")}))
        from     (atom (open file))
        part     (projection/part)
        had      (js/Set.) ; ids of what was read
        places   (js/Map.) ; of each kind, the last row that was read. What changes gets a new row.
        state    (atom {:shown 0 :complete? false :timer nil :closed? false :live []})
        kinds    (into first-of-all last-of-all)
        ->event  (fn [^js row]
                   {:event/type :resource/observed :event/at (.-at row) :event/source (keyword (.-source row)) :event/data (read (.-body row))})
        next-rows (fn []
                    (some (fn [kind]
                            (let [rows (.all ^js (:ask @from) kind (or (.get places kind) 0))]
                              (when (pos? (.-length rows))
                                (.set places kind (.-n ^js (aget rows (dec (.-length rows)))))
                                (array-seq rows))))
                          kinds))
        stop!    (fn []
                   (when-not (:closed? @state)
                     (js/clearTimeout (:timer @state))
                     (swap! state assoc :closed? true :timer nil)
                     (.close ^js (:db @from))))
        publish! (fn []
                   (swap! state assoc :shown (.-size had) :changed? false)
                   (show! (projection/part->db part) (.-size had)))
        ;; what was removed after it was read, while another process was still writing
        clear-out! (fn []
                     (doseq [id (js/Array.from had) :when (not (.get ^js (:there? @from) id))]
                       (.delete had id)
                       (swap! state assoc :changed? true)
                       (projection/add! part [{:event/type :resource/removed :event/data {:resource/id id}}]))
                     ;; and anything that happened since is newer than what was read
                     (projection/add! part (:live @state)))
        step     (fn step []
                   (let [start (now)
                         more? (loop []
                                 (if-let [rows (when (< (.-size had) most) (next-rows))]
                                   (let [events (mapv ->event rows)]
                                     (projection/add! part events)
                                     (doseq [e events] (.add had (:resource/id (:event/data e))))
                                     (swap! state assoc :changed? true)
                                     (if (< (- (now) start) slice) (recur) true))
                                   false))
                         last? (and (:complete? @state) (not more?))
                         _     (when last? (clear-out!))
                         {:keys [shown changed?]} @state
                         size  (.-size had)]
                     ;; making it takes as long as it is large, so only when it has grown by much
                     (when (if more? (>= size (max at-first (* 2 shown))) (and (pos? size) changed? (or last? (>= size (* 1.2 shown)))))
                       (publish!))
                     (when-not (or last? (:closed? @state))
                       ;; half of the time at most is for this
                       (swap! state assoc :timer (js/setTimeout step (if more? (max 4 (min 500 (- (now) start))) 400))))))]
    (swap! state assoc :timer (js/setTimeout step 0))
    {:take!     (fn [events] ; what happens meanwhile, which the graph that is shown has already
                  (when-not (:closed? @state)
                    (swap! state update :live into events)
                    (projection/add! part events)))
     :written!  (fn [events] ; what the user wrote earlier
                  (projection/add! part events)
                  (projection/add! part (filter #(= :user (:event/source %)) (:live @state)))
                  (publish!))
     ;; nothing is missing any more, and it is in this file from now on, where others may write
     :complete! (fn [file]
                  (when-not (:closed? @state)
                    (.close ^js (:db @from))
                    (reset! from (open file))
                    (swap! state assoc :complete? true)))
     :stop!     stop!}))
