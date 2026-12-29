(ns akashi.main.store
  "The single writer. Every event goes through `emit!`: validated, appended to
  disk, folded into `known`, then handed to listeners."
  (:require [akashi.main.log :as log]
            [akashi.projection :as projection]))

(defonce ^:private state
  (atom {:file nil :events [] :known projection/empty-known}))

(defonce ^:private listener (atom nil))

(defn open! [file]
  (let [events (log/open! file)]
    (reset! state {:file   file
                   :events events
                   :known  (reduce projection/track projection/empty-known events)})))

(defn listen! [f] (reset! listener f))
(defn events [] (:events @state))
(defn roots [] (get-in @state [:known :roots]))
(defn resource [id] (get-in @state [:known :resources id]))

(defn resources-from [source]
  (filter #(= source (:source %)) (vals (get-in @state [:known :resources]))))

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
      (swap! state #(-> %
                        (update :events into fresh)
                        (update :known (fn [k] (reduce projection/track k fresh)))))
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

(defn- changed [snapshots]
  (for [s snapshots
        :when (not= s (dissoc (resource (:resource/id s)) :source))]
    [:resource/observed s]))

(defn- removals [ids]
  (for [id ids :when (resource id)] [:resource/removed {:resource/id id}]))

(defn update!
  "Records partial news: snapshots to upsert, ids that went away."
  [source snapshots removed-ids]
  (emit! source (concat (removals removed-ids) (changed snapshots))))

(defn reconcile!
  "Records a complete picture: anything `source` reported before that is not in
  `snapshots` is gone. Unchanged resources produce no events."
  [source snapshots]
  (let [present (into #{} (map :resource/id) snapshots)]
    (update! source snapshots
             (remove present (map :resource/id (resources-from source))))))
