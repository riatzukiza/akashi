(ns olympiad.registry
  "The code that plans name, and the trials that are written in code.")

(defonce actions (atom {})) ; {id {:f :doc :args}}
(defonce trials (atom {}))

(defn action! [id action] (swap! actions assoc id action) id)
(defn trial! [{:trial/keys [id] :as trial}] (swap! trials assoc id trial) id)
