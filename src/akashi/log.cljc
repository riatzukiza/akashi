(ns akashi.log
  "What the app asks of the log of events, which stays on disk. A moment on the timeline is the
  number of an event, its seq: the graph as of `n` has every event up to and including that one.
  Before `earliest` some events are gone, and with them how things were.")

(defprotocol ILog
  (latest [log] "The number of the last event, 0 without any.")
  (earliest [log] "The first number for which the whole graph is still known.")
  (event-at [log n] "The event with this number, or nil.")
  (between [log from to] "Something to `reduce`: the events after `from`, up to and including `to`.")
  (mentions [log id n most] "The numbers of up to `most` events about `id`, the last first, none after `n`.")
  (roots-at [log n] "The folders that were watched, sorted."))

(defn upto [log n] (between log 0 n))

(defn watch
  "Folds an event into the set of folders that are watched."
  [roots {:event/keys [type data]}]
  (case type
    :workspace/root-added   (conj roots (:path data))
    :workspace/root-removed (disj roots (:path data))
    roots))

(defn mentioned
  "The ids an event is about."
  [{{:keys [command] :as data} :event/data}]
  (distinct (concat (vals (select-keys data [:resource/id :about :from :to]))
                    (vals (select-keys command [:resource/id])))))

(defrecord ^{:doc "A log in memory."} Events [events]
  ILog
  (latest [_] (:event/seq (peek events) 0))
  (earliest [_] (min 1 (count events)))
  (event-at [_ n] (some #(when (= n (:event/seq %)) %) events))
  (between [_ from to] (filterv #(< from (:event/seq %) (inc to)) events))
  (mentions [_ id n most]
    (->> (rseq events)
         (filter #(and (<= (:event/seq %) n) (some #{id} (mentioned %))))
         (map :event/seq)
         (take most)))
  (roots-at [_ n] (transduce (take-while #(<= (:event/seq %) n)) (completing watch) (sorted-set) events)))

(defn in-memory [events] (->Events (vec events)))
