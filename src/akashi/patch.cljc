(ns akashi.patch
  "The difference between two values as data, so that a window is sent what changed
  in a view instead of all of it.")

(defn diff
  "What turns `old` into `new`, or nil when they are equal: [:value new], or for two
  maps [:map {key patch} [removed keys]]."
  [old new]
  (cond
    (or (identical? old new) (= old new)) nil
    (and (map? old) (map? new) (seq old))
    [:map
     (persistent!
      (reduce-kv (fn [m k v]
                   (if (contains? old k)
                     (if-let [p (diff (get old k) v)] (assoc! m k p) m)
                     (assoc! m k [:value v])))
                 (transient {}) new))
     (into [] (remove #(contains? new %)) (keys old))]
    :else [:value new]))

(defn patch [old [op x removed]]
  (case op
    :value x
    :map   (reduce-kv (fn [m k p] (assoc m k (patch (get m k) p)))
                      (reduce dissoc old removed) x)))
