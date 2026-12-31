(ns akashi.renderer.layout
  "Where everything goes. Nearly every resource belongs to one other (a file to its
  folder, a comment to its issue), so each gets an area of its own with what belongs
  to it packed inside. Nothing overlaps, and what you already know stays about where it was."
  (:refer-clojure :exclude [parents])
  (:require ["d3-hierarchy" :refer [packSiblings]]))

(def ^:private homes
  "What a kind belongs to: relations to try in order, :out when the resource itself
  has the relation, :in when the other one does, and optionally the other one's kind."
  {:directory    [[:out "in"]]
   :file         [[:out "in"]]
   :process      [[:out "working in"] [:out "child of"]]
   :repo         [[:out "located at"]]
   :branch       [[:out "branch of"]]
   :commit       [[:in "points to"]]
   :container    [[:out "mounts"] [:out "needs"] [:out "runs image"]]
   :project      [[:out "described by"]]
   :package      [[:in "depends on" :project] [:in "develops with" :project]]
   :namespace    [[:out "defined in"]]
   :github-repo  [[:in "hosted at"] [:out "fork of"]]
   :issue        [[:out "in"]]
   :pull-request [[:out "in"]]
   :comment      [[:out "on"]]
   :thread       [[:out "on"]]
   :review       [[:out "reviews"]]
   :workflow     [[:out "in"]]
   :run          [[:out "run of"]]
   :runner       [[:out "works for"]]
   :alert        [[:out "in"]]
   :race         [[:out "in"]]
   :case         [[:out "in"]]
   :solution     [[:out "solves"]]
   :category     [[:out "one of"]]
   :window       [[:out "in"]]
   :frame        [[:out "shown in"] [:out "frame of"]]
   :elisp        [[:out "part of"]]
   :command      [[:out "comes from"]]
   :shortcut     [[:out "runs"] [:out "goes to"]]
   :buffer       [[:out "visits"] [:out "runs"] [:out "open in"]]
   :note         [[:out "about"]]})

(def ^:private peers
  "Kinds that form long chains. They share the home of whichever is nearest, since
  nesting each link inside the one before would take ever more room."
  {:commit "child of" :package "depends on" :namespace "requires"})

(defn- home-rank
  "Where `[dir rel]` to something of `other-kind` comes among the homes of `kind`, if at all."
  [kind dir rel other-kind]
  (let [options (homes kind)]
    (loop [i 0]
      (when-let [[d r k] (get options i)]
        (if (and (keyword-identical? d dir) (= r rel)
                 (or (nil? k) (keyword-identical? k other-kind)))
          i
          (recur (inc i)))))))

(defn- homes-by-relation [nodes edges]
  (let [;; the lowest rank wins, then the lowest id, so the outcome never depends on order
        offer  (fn [best id kind dir rel home home-kind]
                 (if-let [i (home-rank kind dir rel home-kind)]
                   (let [[j other :as old] (get best id)]
                     (if (or (nil? old) (< i j) (and (= i j) (neg? (compare home other))))
                       (assoc! best id [i home])
                       best))
                   best))
        best   (reduce (fn [best {:keys [from to rel origin]}]
                         (let [a (:kind (nodes from)) b (:kind (nodes to))]
                           (if (or (= from to)
                                   ;; your connections cross the map, they don't redraw it
                                   (and (= :user origin) (not= :note a)))
                             best
                             (-> best
                                 (offer from a :out rel to b)
                                 (offer to b :in rel from a)))))
                       (transient {}) (vals edges))]
    (update-vals (persistent! best) second)))

(defn- without-circles [parents]
  (let [done (js/Set.)]
    (reduce (fn [parents id]
              (let [path (js/Set.)
                    end  (loop [at id]
                           (cond
                             (.has path at)                                      at
                             (or (.has done at) (not (contains? parents at))) nil
                             :else (do (.add path at) (recur (parents at)))))]
                (.forEach path #(.add done %))
                (if end (dissoc parents end) parents)))
            parents (sort (keys parents)))))

(defn- share-home
  "Gives everything reachable from `ids` through `near` the home of the one it was reached from."
  [parents near ids]
  (loop [queue (into cljs.core/PersistentQueue.EMPTY ids) parents parents]
    (if-let [id (peek queue)]
      (let [found (remove #(contains? parents %) (distinct (near id)))]
        (recur (into (pop queue) found)
               (into parents (map (fn [n] [n (parents id)])) found)))
      parents)))

(defn- with-peers [parents nodes edges]
  (reduce-kv
   (fn [parents kind chain-rel]
     (let [near    (reduce (fn [m {:keys [from to rel origin]}]
                             (if (and (= chain-rel rel) (not= :user origin)
                                      (= kind (:kind (nodes from)) (:kind (nodes to))))
                               (-> m (update from conj to) (update to conj from))
                               m))
                           {} (vals edges))
           ids     (sort (keys near))
           parents (share-home parents near (filter #(contains? parents %) ids))]
       ;; the rest have no home at all, so those linked together share an area
       (reduce (fn [parents id]
                 (if (contains? parents id)
                   parents
                   (share-home (assoc parents id [:group id]) near [id])))
               parents ids)))
   parents peers))

(defn parents
  "Id to the id it belongs to, or to [:group id] for an area with nothing at its centre."
  [{:keys [nodes edges]}]
  (-> (homes-by-relation nodes edges) without-circles (with-peers nodes edges)))

;; --- packing -----------------------------------------------------------------

(def ^:private gap 1.2)

(defn- round-up
  "To steps of 4%. Small arrivals then rarely change how much room an area takes,
  so what surrounds it stays put."
  [r]
  (js/Math.pow 1.04 (js/Math.ceil (/ (js/Math.log r) (js/Math.log 1.04)))))

(defn- pack
  "Lays out areas around the first one. Returns [radius [[area x y] ...]]."
  [areas]
  (let [circles (into-array (map (fn [a] #js {:r (:r a)}) areas))]
    (packSiblings circles)
    [(transduce (map (fn [^js c] (+ (.-r c) (js/Math.hypot (.-x c) (.-y c))))) max 0 circles)
     (mapv (fn [a ^js c] [a (.-x c) (.-y c)]) areas circles)]))

(defn- biggest-first [areas]
  (sort-by (juxt (fn [{:keys [r]}] (- (js/Math.round (/ (js/Math.log r) (js/Math.log 1.15)))))
                 (comp str :id))
           areas))

(defn- directions
  "To try for the nth area. Each starts a golden angle on from the last: with the
  same ones every time, areas would line up in spokes."
  [n]
  (map #(let [a (+ (* 2.399963 n) (* 2 js/Math.PI (/ % 16)))] [(js/Math.cos a) (js/Math.sin a)])
       (range 16)))

(defn- distance-to-touch
  "How far from `cx`,`cy` towards `ux`,`uy` a shape must be for all its discs to
  clear those in `placed`. Discs are #js [x y r], and `extent` reaches around the shape."
  [^js placed ^js shape extent cx cy ux uy margin]
  (let [n (.-length placed) m (.-length shape)]
    (loop [i 0 far 0]
      (if (= i n)
        far
        (let [^js p (aget placed i)
              px (- (aget p 0) cx) py (- (aget p 1) cy) pr (+ (aget p 2) margin)
              near (+ pr extent)
              ;; most discs are out of the way, or behind one already in it
              skip? (or (>= (js/Math.abs (- (* px uy) (* py ux))) near)
                        (<= (+ (* px ux) (* py uy) near) far))]
          (recur (inc i)
                 (loop [j 0 far far]
                   (if (or skip? (= j m))
                     far
                     (let [^js q  (aget shape j)
                           dx     (- px (aget q 0))
                           dy     (- py (aget q 1))
                           along  (+ (* dx ux) (* dy uy))
                           across (- (* dx uy) (* dy ux))
                           reach  (+ pr (aget q 2))
                           room   (- (* reach reach) (* across across))]
                       (recur (inc j)
                              (if (pos? room)
                                (js/Math.max far (+ along (js/Math.sqrt room)))
                                far)))))))))))

(defn- shifted [^js discs dx dy]
  (.map discs (fn [^js d] #js [(+ dx (aget d 0)) (+ dy (aget d 1)) (aget d 2)])))

(defn- extent-of [^js discs]
  (areduce discs i far 0
           (let [^js d (aget discs i)]
             (js/Math.max far (+ (aget d 2) (js/Math.hypot (aget d 0) (aget d 1)))))))

(defn- same-outline? [a b]
  (or (identical? a b)
      (and (= (:id a) (:id b)) (= (:r a) (:r b))
           (= 1 (.-length (:discs a)) (.-length (:discs b))))))

(defn- closest-spot
  "Where an area touches those in `placed`, coming from whichever side brings it
  nearest. The side it was on before, `was`, wins unless another is much nearer:
  a map that turns over when a file is added can't be learned."
  [placed {:keys [discs r extent]} n cx cy was]
  (let [far   (fn [[ux uy]] (distance-to-touch placed discs extent cx cy ux uy (* 0.06 r)))
        start (if was [(* 0.75 (far was)) was] [js/Infinity nil])
        [_ side] (reduce (fn [best side]
                           (let [d (far side)] (if (< d (first best)) [d side] best)))
                         start (directions n))
        d     (far side)]
    {:x (+ cx (* d (first side))) :y (+ cy (* d (second side))) :side side}))

(defn- nestle
  "Slides each area, biggest first, against those already there. Going by outlines
  instead of one circle around each area is what keeps the map compact.
  `before` is the result for an earlier version: up to the first area that differs,
  the same spots are right again. Returns {:discs :parts}, centred, and what the
  next version needs."
  [areas before]
  (let [kept   (count (take-while true? (map same-outline? areas (:order before))))
        sides  (zipmap (map :id (:order before)) (map :side (:spots before)))
        placed #js []
        spots  (reduce
                (fn [spots [n {:keys [id discs r] :as a}]]
                  (let [{:keys [wx wy w] :or {wx 0 wy 0 w 0}} (peek spots)
                        {:keys [x y side]}
                        (cond
                          (< n kept) (nth (:spots before) n)
                          (zero? n)  {:x 0 :y 0}
                          :else      (closest-spot placed a n (/ wx w) (/ wy w) (sides id)))
                        weight (* r r)]
                    (doseq [d (shifted discs x y)] (.push placed d))
                    (conj spots {:x x :y y :side side :w (+ w weight)
                                 :wx (+ wx (* weight x)) :wy (+ wy (* weight y))})))
                [] (map-indexed vector areas))
        {:keys [wx wy w]} (peek spots)
        cx     (/ wx w)
        cy     (/ wy w)]
    {:discs (shifted placed (- cx) (- cy))
     :parts (mapv (fn [a {:keys [x y]}] [a (- x cx) (- y cy)]) areas spots)
     :order areas
     :spots spots}))

(defn- disc [id r parts]
  {:id id :r r :extent r :discs #js [#js [0 0 r]] :parts parts})

(defn- build-area
  "The area of `id`, given those of what belongs to it and its earlier version, if any."
  [id kind-size inner before]
  (let [held (transduce (map (comp inc :held)) + 0 inner)
        size (when kind-size
               ;; what holds a lot is a landmark, and should look like one
               (+ kind-size (min 40 (* 0.7 (js/Math.sqrt held)))))
        self (when size (assoc (disc id (+ size gap) nil) :size size))]
    (if (empty? inner)
      (assoc self :held 0)
      (let [{single true groups false} (group-by (comp zero? :held) inner)
            ;; its own small things stay close around it, bigger areas go outside those
            [core-r core] (pack (cond->> (biggest-first single) self (cons self)))
            core          (when (seq core) (disc id (round-up (+ core-r gap)) core))]
        (if (empty? groups)
          (assoc core :held held)
          (let [{:keys [discs parts] :as nestled}
                (nestle (vec (biggest-first (cond->> groups core (cons core)))) (:nestled before))]
            {:id id :held held :discs discs :parts parts :extent (extent-of discs)
             :nestled (select-keys nestled [:order :spots])
             :r (js/Math.sqrt (transduce (map #(* (aget % 2) (aget % 2))) + 0 discs))}))))))

(defn- area
  "Reuses the area in `known` when nothing in it changed. Notes each one in `seen`."
  [id children size-of known seen]
  (let [inner (mapv #(area % children size-of known seen) (children id))
        size  (when-not (vector? id) (size-of id))
        old   (get known id)
        entry (if (and old (= size (:size old))
                       (= (count inner) (count (:inner old)))
                       (every? true? (map identical? inner (:inner old))))
                old
                {:size size :inner inner :area (build-area id size inner (:area old))})]
    (vswap! seen assoc! id entry)
    (:area entry)))

(defn- positions [root]
  (loop [todo [[root 0 0]] found (transient {})]
    (if-let [[{:keys [id size parts]} x y] (peek todo)]
      (recur (into (pop todo) (map (fn [[a dx dy]] [a (+ x dx) (+ y dy)])) parts)
             (if size (assoc! found id {:x x :y y :size size}) found))
      (persistent! found))))

(defn arrange
  "Returns {:parents, :places {id {:x :y :size}}, :span, :areas}. `kind-size` gives the radius
  of a kind. Passing the :areas of the last layout spares working out again what
  stayed the same, and keeps the rest near where it was."
  ([scene kind-size] (arrange scene kind-size nil))
  ([{:keys [nodes] :as scene} kind-size areas]
   (let [parents  (parents scene)
         children (-> (group-by parents (sort (keys parents)))
                      (as-> m (assoc m [:all] (concat (sort (remove #(contains? parents %) (keys nodes)))
                                                      (sort-by str (filter vector? (keys m)))))))
         seen     (volatile! (transient {}))
         root     (when (seq nodes)
                    (area [:all] children #(kind-size (:kind (nodes %))) areas seen))]
     {:parents parents
      :places  (if root (positions root) {})
      :span    (* 2 (:extent root 0))
      :areas   (persistent! @seen)})))
