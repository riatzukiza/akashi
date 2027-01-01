(ns akashi.patch
  "The difference between two values as data, so that a window is sent what changed
  in a view instead of all of it.")

;; A large map can say in its metadata what may differ from the one it was made from, so that
;; nobody has to compare them all: its :was is the :is of that one, and :touched has the keys.

(defn stem "Marks `m` as something later maps can be made from." [m]
  (vary-meta m assoc :is #js {} :was nil :touched nil))

(defn from
  "Marks `m` as made from `old` by changing no other keys than `touched`."
  [m old touched]
  (vary-meta m assoc :is #js {} :was (:is (meta old)) :touched touched))

(defn- made-from? [new old]
  (let [was (:was (meta new))] (and (some? was) (identical? was (:is (meta old))))))

(defn changed-keys
  "The keys of two maps whose values may differ, and all that do."
  [old new]
  (cond
    (identical? old new) nil
    (made-from? new old) (:touched (meta new))
    (not (every? string? (take 1 (keys new))))
    (into (filterv #(not (and (contains? old %) (identical? (get old %) (get new %)))) (keys new))
          (remove #(contains? new %)) (keys old))
    :else
    ;; a js/Map keeps the hash of a string, where ClojureScript works it out each time
    (let [left (js/Map.) found #js []]
      (reduce-kv (fn [_ k v] (.set left k v) nil) nil old)
      (reduce-kv (fn [_ k v]
                   (when-not (and (.has left k) (identical? v (.get left k))) (.push found k))
                   (.delete left k)
                   nil)
                 nil new)
      (.forEach left (fn [_ k] (.push found k)))
      (vec found))))

(defn diff
  "What turns `old` into `new`, or nil when they are equal: [:value new], or for two
  maps [:map {key patch} [removed keys]]."
  [old new]
  (cond
    (identical? old new) nil
    (and (map? new) (map? old) (made-from? new old))
    (let [ks      (:touched (meta new))
          changed (into {} (keep (fn [k]
                                   (when-some [v (get new k)]
                                     (when-let [p (if (contains? old k) (diff (get old k) v) [:value v])] [k p]))))
                        ks)
          removed (filterv #(and (contains? old %) (not (contains? new %))) ks)]
      (when (or (seq changed) (seq removed)) [:map changed removed]))
    ;; with something large in it, look at each part once and not at all of it first
    (and (map? old) (map? new) (seq old))
    (let [[_ changed removed :as p]
          [:map
           (persistent!
            (reduce-kv (fn [m k v]
                         (if (contains? old k)
                           (if-let [p (diff (get old k) v)] (assoc! m k p) m)
                           (assoc! m k [:value v])))
                       (transient {}) new))
           (into [] (remove #(contains? new %)) (keys old))]]
      (when (or (seq changed) (seq removed)) p))
    (= old new) nil
    :else [:value new]))

(def ^:private large 1000)

(defn- stems [x]
  (cond (not (map? x))      x
        (< large (count x)) (stem x)
        (< (count x) 10)    (update-vals x #(if (and (map? %) (< large (count %))) (stem %) %))
        :else               x))

(defn patch [old [op x removed]]
  (case op
    :value (stems x)
    :map   (let [new (reduce-kv (fn [m k p] (assoc m k (patch (get m k) p)))
                                (reduce dissoc old removed) x)]
             (if (< large (count new)) (from new old (into (vec removed) (keys x))) new))))
