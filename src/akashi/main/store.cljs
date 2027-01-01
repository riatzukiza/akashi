(ns akashi.main.store
  "The single writer. Every event goes through `emit!`: validated, appended to the journal on
  disk, folded into what is known, then handed to listeners.

  The journal is Clio's, with its own form of event. Nothing outside this namespace sees that."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.event :as event]
            [akashi.log :as log]
            [akashi.main.known :as known]
            [akashi.projection :as projection]
            [clio.extern.js.fs :as native]
            [clio.extern.js.lines :as lines]
            [clio.infra.journal :as journal]))

(defonce ^:private open (atom nil)) ; {:dir :journal}
(defonce ^:private listener (atom nil))

(def ^:private keep-ms "Thirty days" (* 30 24 60 60 1000))

(def ^:private worth-trimming
  "Fewer dropped events than this do not justify rewriting the log on startup."
  1000)

;; --- the journal --------------------------------------------------------------

(defn- iso [at] (.toISOString (js/Date. at)))

(defn ->entry
  "For the journal: who told of it is the actor, what it is about the subject."
  [{:event/keys [at source type data]}]
  {:event/type    type
   :event/at      (iso at)
   :event/actor   (name source)
   :event/subject (or (some not-empty (log/mentioned {:event/data data})) (not-empty (:path data)) "akashi")
   :event/data    data})

(defn ->event [{:event/keys [seq at actor type data]}]
  {:event/seq    seq
   :event/at     (js/Date.parse at)
   :event/source (keyword actor)
   :event/type   type
   :event/data   data})

(defn open-journal!
  "Also begins one that isn't there yet. A record cut short by a crash was never acknowledged:
  it is put in a file of its own."
  [dir]
  ;; next to the app, as that is where its parts are, also for Electron
  (native/load-native-locks! {:resolve-from (str (path/dirname js/__dirname) "/")})
  (when-not (fs/existsSync (path/join dir "head.edn"))
    (fs/mkdirSync dir #js {:recursive true :mode 0700})
    (journal/create! dir "akashi"))
  (fs/chmodSync dir 0700) ; nobody else gets in, so the files in it may have any mode
  (journal/open! dir event/catalog {:journal/torn-tail   :set-aside
                                    :journal/line-reader lines/reader}))

(defn- events-between [j from to]
  (reify
    IReduce
    (-reduce [this f] (-reduce this f (f)))
    (-reduce [_ f init] (journal/reduce-events j (fn [result e] (f result (->event e))) init {:from (inc from) :to to}))
    ISeqable
    (-seq [this] (seq (into [] this)))))

(defn- track! "Events as the journal has them." [events]
  (known/track! (mapv ->event events) (:event/id (peek events))))

(defn take-over!
  "For events from elsewhere, into a journal and what is known that are both open."
  [j entries]
  (track! (journal/append! j entries)))

(defrecord ^:private Kept [j]
  log/ILog
  (latest [_] (:seq (journal/position j)))
  (earliest [this]
    (or (:checkpoint/through (journal/checkpoint j))
        ;; taken over from a log that was trimmed itself
        (when-let [{:event/keys [type data]} (log/event-at this 1)]
          (if (= :log/trimmed type) (:through data) 1))
        0))
  (event-at [_ n] (some-> (journal/event-at j n) ->event))
  (between [_ from to] (events-between j from to))
  (mentions [_ id n most] (known/mentions id n most))
  (roots-at [_ n] (known/roots-at n)))

(defn reader
  "The log in `dir` as it is now, for another process than the one that has it open."
  [dir]
  (->Kept (journal/open-reader dir {:journal/line-reader lines/reader})))

(defn open? [] (some? @open))
(defn log "See akashi.log." [] (->Kept (:journal @open)))

;; --- keeping it small ---------------------------------------------------------

(defn- trim!
  "Drops what is older than thirty days and no longer matters, see projection/needed."
  [j]
  (let [log     (->Kept j)
        cutoff  (- (js/Date.now) keep-ms)
        from    (:checkpoint/through (journal/checkpoint j) 0)
        ;; the newest event always stays
        through (reduce (fn [n {:event/keys [seq at]}] (if (< at cutoff) seq (reduced n)))
                        from (log/between log from (dec (log/latest log))))]
    (when (<= worth-trimming (- through from))
      (let [needed (projection/needed (log/upto log through) (log/between log through (log/latest log)))]
        (when (<= worth-trimming (- (reduce (fn [n _] (inc n)) 0 (log/upto log through)) (.-size needed)))
          (journal/compact! j {:through through
                               :keep?   #(.has needed (:event/seq %))
                               :reason  "No longer needed to tell how things were thirty days ago or later"})
          (known/forget! through #(.has needed %)))))))

(defn- catch-up-some!
  "What is known goes on from where it was, if the journal still knows of that event. It is
  written after the journal, so a crash can have come in between. Returns how many events are
  still to go."
  [j]
  (let [{n :seq id :id} (known/position)
        latest (:seq (journal/position j))
        from   (if (journal/known-position? j {:projection/seq n :projection/event-id id})
                 n
                 (do (known/start-over!) 0))
        ;; some numbers may have gone, so count what there is
        batch  (journal/reduce-events j (fn [batch event]
                                          (let [batch (conj batch event)] (if (< (count batch) 5000) batch (reduced batch))))
                                      [] {:from (inc from) :to latest})]
    (track! batch)
    (if (seq batch) (- latest (:event/seq (peek batch))) 0)))

(defn- catch-up! [j] (while (pos? (catch-up-some! j))))

(defn- known-file [dir] (str dir "-known.db"))

(defn far-behind?
  "Whether `open!` would have to go through so many events that no window would respond for long."
  [dir]
  (let [segments (if (fs/existsSync dir) (journal/segment-sizes dir) [])]
    (and (< 8000000 (reduce + (map :bytes segments)))
         (not (known/usable? (known-file dir) (dec (:from (peek segments))))))))

(defn size "Of the log that is open, in bytes." []
  (reduce + (map :bytes (journal/segment-sizes (:dir @open)))))

(defn prepare!
  "What `open!` would do that takes long, a part at a time. Calls `told` with how many events
  are done, and of how many. Not while the store is open."
  [dir told]
  (let [j    (open-journal! dir)
        all  (:seq (journal/position j))
        step (fn step []
               (let [left (catch-up-some! j)]
                 (told (- all left) all)
                 (when (pos? left) (.then (js/Promise. (fn [resolve] (js/setTimeout resolve 0))) step))))]
    (-> (js/Promise.resolve)
        (.then #(known/open! (known-file dir)))
        (.then step)
        (.finally (fn [] (known/close!) (journal/close! j))))))

(defn close!
  "What can't be written by now is only what spares the next start some work."
  []
  (try (some-> (:journal @open) journal/close!)
       (catch :default e (js/console.error "The journal can't be sealed:" (ex-message e))))
  (known/close!)
  (reset! open nil))

(defn open!
  "Opens the journal in the folder `dir`, and what is known beside it. First drops what is old
  enough."
  [dir]
  (close!)
  (let [j (open-journal! dir)]
    (try
      (known/open! (known-file dir))
      (catch-up! j)
      (trim! j)
      (reset! open {:dir dir :journal j})
      (catch :default e (journal/close! j) (known/close!) (throw e))))
  nil)

(defn seal!
  "What was verified up to now needn't be again after a crash."
  []
  (some-> (:journal @open) journal/seal!))

;; --- what is known ------------------------------------------------------------

(defn listen! [f] (reset! listener f))
(defn events "All of them, for a log that fits in memory." [] (into [] (log/upto (log) (log/latest (log)))))
(defn roots "Those watched now." [] (known/roots-at js/Number.MAX_SAFE_INTEGER))
(defn resource [id] (known/resource id))
(defn source-of "Who told of a resource last." [id] (known/source-of id))

;; These go to the disk each time, so ask for no more than is needed.
(defn resources-from
  ([source] (known/resources-from source))
  ([source kinds] (known/resources-from source kinds)))
(defn of-repo [source repo] (known/of-repo source repo))
(defn ids-from
  ([source] (known/ids-from source))
  ([source kinds] (known/ids-from source kinds)))
(defn labels-from [source kinds] (known/labels-from source kinds))
(defn commits-from "The ids of commits that what a source told leads to." [source] (known/leads-from source))
(defn version "See known/version." [source] (known/version source))
(defn any-from? [source] (known/any-from? source))

;; --- recording ----------------------------------------------------------------

(defn- append!
  "A failed write may have left some of the events there. The journal is then read again, and
  gets those that are missing."
  [entries]
  (let [{:keys [dir journal]} @open]
    (try
      (journal/append! journal entries)
      (catch :default e
        (let [{:keys [events]} (:clio/append-recovery (ex-data e))]
          (when-not events (throw e))
          (journal/close! journal)
          (let [j (open-journal! dir)]
            (swap! open assoc :journal j)
            (catch-up! j)
            (journal/append-exact! j events)
            events))))))

(defn emit!
  "`entries` are [event-type data] pairs."
  [source entries]
  (when (seq entries)
    (let [at       (js/Date.now)
          appended (append! (mapv (fn [[type data]]
                                    (->entry {:event/at at :event/source source :event/type type
                                              :event/data (known/clean data)}))
                                  entries))
          fresh    (mapv ->event appended)]
      (known/track! fresh (:event/id (peek appended)))
      (when-let [f @listener] (f fresh))
      fresh)))

(defn snapshot
  "Builds an observation, dropping attrs the adapter could not determine."
  [id kind label attrs edges]
  {:resource/id    id
   :resource/kind  kind
   :resource/label (str label)
   :attrs          (into {} (remove (comp nil? val)) attrs)
   :edges          (set edges)})

(defn- changed
  "Also what looks the same but was reported by another source: from now on it is this one's."
  [source snapshots]
  (for [s (known/news source snapshots)] [:resource/observed s]))

(defn- removals
  "Only of what is this source's own. Another may still see what this one no longer does."
  [source ids]
  (for [id ids :when (= source (source-of id))] [:resource/removed {:resource/id id}]))

(defn unclaimed
  "Without what another source reports, or both would keep taking it from each other."
  [source snapshots]
  (known/unclaimed source snapshots))

(defn update!
  "Records partial news: snapshots to upsert, ids that went away."
  [source snapshots removed-ids]
  (emit! source (concat (removals source removed-ids) (changed source snapshots))))

(defn news "Those of `snapshots` that aren't known like this." [source snapshots] (vec (known/news source snapshots)))
(defn told? "See known/told?." [source n] (known/told? source n))
(defn sum "A number that is another one for another snapshot." [snapshot] (known/sum-once snapshot))
(defn gone "The ids of what `source` told that `present` doesn't have, a js/Set or js/Map." [source present] (known/gone source present))
(defn mark-of-repo "See known/mark-of-repo." [source repo kinds] (known/mark-of-repo source repo kinds))

(defn reconcile!
  "Records a complete picture: anything `source` reported before that is not in
  `snapshots` is gone. Unchanged resources produce no events."
  [source snapshots]
  (let [present (js/Set.)]
    (run! #(.add present (:resource/id %)) snapshots)
    (update! source snapshots (known/gone source present))))
