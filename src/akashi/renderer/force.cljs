(ns akashi.renderer.force
  "The other way to arrange a graph: links pull their ends together and everything pushes
  the rest away, so what has much to do with each other ends up side by side, wherever it
  belongs. Worked out a little at a time, since a large graph takes seconds."
  (:require ["d3-force" :refer [forceCollide forceLink forceManyBody forceSimulation forceX forceY]]
            [akashi.patch :as patch]))

(def ^:private gap "Room around each thing." 2)
(def ^:private reach "How long a link likes to be, besides the size of its ends." 8)
(def ^:private faint "The pull of links that are not drawn, as a share of that of others." 0.05)
(def ^:private many "From here on it is worked out in fewer, rougher steps." 3000)

(def most "With more than this, every step takes so long that the window would stand still." 10000)

(defn too-much? [{:keys [nodes]}] (< most (count nodes)))

(defn same-pull?
  "Whether two scenes have the same things and links, whatever else is different."
  [a b]
  (and (every? #(and (contains? (:nodes a) %) (contains? (:nodes b) %)) (patch/changed-keys (:nodes a) (:nodes b)))
       (every? #(let [x (get (:edges a) %) y (get (:edges b) %)]
                  (and x y (= (:from x) (:from y)) (= (:to x) (:to y)) (= (:rel x) (:rel y))))
               (patch/changed-keys (:edges a) (:edges b)))))

(defn start
  "Begins to arrange `scene`. `packed` has the {id {:x :y :size}} of the usual layout: the sizes,
  and where things start that `before`, the places of an earlier version, doesn't have.
  `faint?` says of which relations the links hardly pull. `alpha` is how much is still to
  move, from 1 for all of it down to 0."
  [{:keys [nodes edges]} packed before faint? alpha]
  (let [by-id  (js/Map.)
        degree (js/Map.)
        ids    (.sort (into-array (filter packed (keys nodes)))) ; never by the order they came in
        links  (into-array
                (for [k (sort (keys edges))
                      :let [{:keys [from to rel]} (get edges k)]
                      :when (and (not= from to) (packed from) (packed to))]
                  #js {:source from :target to :weight (if (faint? rel) faint 1)}))
        count! (fn [id] (.set degree id (inc (or (.get degree id) 0))))
        beside (js/Map.)]
    (.forEach links (fn [^js l]
                      (let [a (.-source l) b (.-target l)]
                        (count! a)
                        (count! b)
                        ;; what is new starts next to something it is linked to
                        (when (and before (== 1 (.-weight l)))
                          (when (and (before a) (not (before b))) (.set beside b a))
                          (when (and (before b) (not (before a))) (.set beside a b))))))
    (.forEach ids (fn [id i]
                    (let [{:keys [size] :as usual} (packed id)
                          near (when (.has beside id) (before (.get beside id)))
                          {:keys [x y]} (or (get before id)
                                            (when near {:x (+ (:x near) (* reach (js/Math.cos i)))
                                                        :y (+ (:y near) (* reach (js/Math.sin i)))})
                                            usual)]
                      (.set by-id id #js {:id id :x x :y y :size size}))))
    (let [large? (< many (.-length ids))
          radius (fn [^js n] (.-size n))]
      (-> (forceSimulation (js/Array.from (.values by-id)))
          (.stop) ; it only moves when told to
          (.alpha alpha)
          (.alphaDecay (if large? 0.05 0.0228))
          (.force "link" (-> (forceLink links)
                             (.id (fn [^js n] (.-id n)))
                             (.distance (fn [^js l] (+ reach (radius (.-source l)) (radius (.-target l)))))
                             ;; one with many links is not dragged about by each of them
                             (.strength (fn [^js l]
                                          (/ (.-weight l)
                                             (min (.get degree (.-id (.-source l))) (.get degree (.-id (.-target l)))))))))
          (.force "push" (-> (forceManyBody)
                             (.strength (fn [n] (* -6 (radius n))))
                             (.theta (if large? 1.3 0.9))
                             (.distanceMax 1500)))
          ;; or what has no links would drift away
          (.force "x" (.strength (forceX 0) 0.06))
          (.force "y" (.strength (forceY 0) 0.06))
          (.force "room" (forceCollide (fn [n] (+ gap (radius n)))))))))

(defn alpha [^js run] (.alpha run))

(defn done? [^js run] (< (.alpha run) (.alphaMin run)))

(defn step!
  "Goes on for about `ms`, but at least one step."
  [^js run ms]
  (let [until (+ (js/performance.now) ms)]
    (loop []
      (when-not (done? run)
        (.tick run)
        (when (< (js/performance.now) until) (recur))))))

(defn places
  "Where everything is by now, as {id {:x :y :size}}."
  [^js run]
  (persistent!
   (reduce (fn [found ^js n] (assoc! found (.-id n) {:x (.-x n) :y (.-y n) :size (.-size n)}))
           (transient {}) (.nodes run))))

(defn resized
  "The places with the sizes that things have in `packed`."
  [places packed]
  (reduce-kv (fn [found id {:keys [size]}]
               (if (= size (:size (get found id))) found (assoc-in found [id :size] size)))
             places packed))

(defn layout
  "The usual layout `packed` with everything in these places. It has no :homes: where things
  belong decides nothing here."
  [packed places]
  (assoc packed
         :places places
         :homes  nil
         :span   (* 2 (transduce (map #(+ (:size %) (js/Math.hypot (:x %) (:y %)))) max 0 (vals places)))))
