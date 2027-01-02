(ns akashi.logs
  "Logs in memory, for tests."
  (:require [akashi.log :as log]))

(defn growing
  "A log of the events that an atom has by then."
  [events]
  (let [now #(log/in-memory @events)]
    (reify log/ILog
      (latest [_] (log/latest (now)))
      (earliest [_] (log/earliest (now)))
      (event-at [_ n] (log/event-at (now) n))
      (between [_ from to] (log/between (now) from to))
      (mentions [_ id n most] (log/mentions (now) id n most))
      (roots-at [_ n] (log/roots-at (now) n)))))
