(ns akashi.main.store
  "The single writer. Every event goes through `emit!`: validated, appended to
  disk, folded into `known`, then handed to listeners."
  (:require [akashi.main.log :as log]
            [akashi.projection :as projection]))

(defonce ^:private state
  (atom {:file nil :events [] :known projection/empty-known
         :by-source {}})) ; {source {id resource}}, asked for many times a second

(defonce ^:private listener (atom nil))

(def ^:private keep-ms "Thirty days" (* 30 24 60 60 1000))

(def ^:private worth-trimming
  "Fewer dropped events than this do not justify rewriting the log on startup."
  1000)

(defn- trim! [file events]
  (let [trimmed (projection/trim events (- (js/Date.now) keep-ms))]
    (if (and trimmed (>= (- (count events) (count trimmed)) worth-trimming))
      (do (log/replace! file trimmed) trimmed)
      events)))

(defn- by-source [resources]
  (reduce-kv (fn [m id r] (assoc-in m [(:source r) id] r)) {} resources))

(defn- regroup
  "`groups` once the resources with these `ids` went from what `before` has to what `after` has."
  [groups before after ids]
  (reduce (fn [m id]
            (let [old (get before id) new (get after id)]
              (cond-> m
                old (update (:source old) dissoc id)
                new (assoc-in [(:source new) id] new))))
          groups ids))

(defn open!
  "Reads the log, first trimming what is older than thirty days."
  [file]
  (let [events (trim! file (log/open! file))
        known  (reduce projection/track projection/empty-known events)]
    (reset! state {:file      file
                   :events    events
                   :known     known
                   :by-source (by-source (:resources known))})))

(defn listen! [f] (reset! listener f))
(defn open? [] (some? (:file @state)))
(defn events [] (:events @state))
(defn roots [] (get-in @state [:known :roots]))
(defn resource [id] (get-in @state [:known :resources id]))

(defn resources-from [source]
  (vals (get-in (if (:by-source @state)
                  @state
                  ;; the state is from before a hot reload
                  (swap! state #(assoc % :by-source (by-source (get-in % [:known :resources])))))
                [:by-source source])))

(defn emit!
  "`entries` are [event-type data] pairs."
  [source entries]
  (when (seq entries)
    (let [{:keys [file events]} @state
          at     (js/Date.now)
          start  (inc (:event/seq (peek events) 0))
          fresh  (into [] (map-indexed
                           (fn [i [type data]]
                             {:event/seq    (+ start i)
                              :event/at     at
                              :event/source source
                              :event/type   type
                              :event/data   data}))
                       entries)]
      (log/append! file fresh)
      (swap! state (fn [{:keys [known by-source] :as s}]
                     (let [after (reduce projection/track known fresh)]
                       (cond-> (-> s (update :events into fresh) (assoc :known after))
                         by-source (assoc :by-source (regroup by-source (:resources known) (:resources after)
                                                              (distinct (keep (comp :resource/id :event/data) fresh))))))))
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
  (for [s snapshots
        :when (not= (assoc s :source source) (resource (:resource/id s)))]
    [:resource/observed s]))

(defn- removals
  "Only of what is this source's own. Another may still see what this one no longer does."
  [source ids]
  (for [id ids :when (= source (:source (resource id)))] [:resource/removed {:resource/id id}]))

(defn unclaimed
  "Without what another source reports, or both would keep taking it from each other."
  [source snapshots]
  (filter #(contains? #{nil source} (:source (resource (:resource/id %)))) snapshots))

(defn update!
  "Records partial news: snapshots to upsert, ids that went away."
  [source snapshots removed-ids]
  (emit! source (concat (removals source removed-ids) (changed source snapshots))))

(defn reconcile!
  "Records a complete picture: anything `source` reported before that is not in
  `snapshots` is gone. Unchanged resources produce no events."
  [source snapshots]
  (let [present (into #{} (map :resource/id) snapshots)]
    (update! source snapshots
             (remove present (map :resource/id (resources-from source))))))
