(ns akashi.renderer.layout
  "Where everything goes. Nearly every resource belongs to one other (a file to its
  folder, a comment to its issue), so each gets an area of its own with what belongs
  to it packed inside. Nothing overlaps, and what you already know stays about where it was."
  (:refer-clojure :exclude [parents])
  (:require ["d3-hierarchy" :refer [packSiblings]]
            [akashi.patch :as patch]))

(def ^:private homes
  "What a kind belongs to: relations to try in order, :out when the resource itself
  has the relation, :in when the other one does, and optionally the other one's kind."
  {:directory    [[:out "in"]]
   :file         [[:out "in"]]
   :process      [[:out "working in"] [:out "child of"]]
   :repo         [[:out "located at"]]
   :branch       [[:out "branch of"]]
   :commit       [[:in "points to"] [:out "only in"]]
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
   :page         [[:out "in"]]
   :channel      [[:out "in"]]
   :message      [[:out "in"]]
   :attachment   [[:out "attached to"]]
   :session      [[:out "started by"] [:out "works in"]]
   :note         [[:out "about"]]})

(def ^:private peers
  "Kinds that form long chains. They share the home of whichever is nearest, since
  nesting each link inside the one before would take ever more room."
  {:commit "child of" :package "depends on" :namespace "requires"})

(def ^:private homes-by-rel
  "The same by relation, since most relations say nothing about homes: [kind out? rank other-kind]."
  (let [m (js/Map.)]
    (doseq [[kind options] homes, [i [dir rel other]] (map-indexed vector options)]
      (when-not (.has m rel) (.set m rel #js []))
      (.push (.get m rel) #js [kind (= :out dir) i other]))
    m))

(def ^:private peer-kinds "Kind by the relation that chains it."
  (js/Map. (into-array (map (fn [[kind rel]] #js [rel kind]) peers))))

;; What follows goes through every link of the graph whenever one is added, hence the
;; js/Maps. `up` is {id home}, filled in and corrected along the way.

(defn- offers!
  "Notes in `best`, {id #js [rank home]}, what a link says about where its ends belong.
  Only about those in `only`, if given."
  [^js best ^js kinds {:keys [from to rel origin]} ^js only]
  (when-let [^js options (.get homes-by-rel rel)]
    (let [a (.get kinds from) b (.get kinds to)]
      (when-not (or (identical? from to) (= from to)
                    ;; your connections cross the map, they don't redraw it
                    (and (= :user origin) (not= :note a)))
        (dotimes [n (.-length options)]
          (let [^js o  (aget options n)
                out?   (aget o 1)
                id     (if out? from to)
                home   (if out? to from)
                i      (aget o 2)
                other  (aget o 3)]
            (when (and (keyword-identical? (if out? a b) (aget o 0))
                       (or (nil? other) (keyword-identical? other (if out? b a)))
                       (or (nil? only) (.has only id)))
              (let [^js old (.get best id)]
                ;; the lowest rank wins, then the lowest id, so the outcome never depends on order
                (when (or (nil? old) (< i (aget old 0))
                          (and (== i (aget old 0)) (neg? (compare home (aget old 1)))))
                  (.set best id #js [i home]))))))))))

(defn- homes-by-relation [^js kinds edges]
  (let [best (js/Map.)]
    (reduce-kv (fn [_ _ edge] (offers! best kinds edge nil) nil) nil edges)
    best))

(defn- break-circles!
  "Returns those that were in one."
  [^js up]
  (let [done (js/Set.) ringed (js/Set.)]
    (doseq [id (.sort (js/Array.from (.keys up)))]
      (let [path (js/Set.)
            end  (loop [at id]
                   (cond
                     (.has path at)                               at
                     (or (.has done at) (not (.has up at))) nil
                     :else (do (.add path at) (recur (.get up at)))))]
        (.forEach path #(.add done %))
        (when end
          (loop [at end]
            (when-not (.has ringed at) (.add ringed at) (recur (.get up at))))
          (.delete up end))))
    ringed))

(defn- share-home!
  "Gives everything reachable from `queue` through `near` the home of the one it was reached from."
  [^js up ^js near ^js queue]
  (loop [i 0]
    (when (< i (.-length queue))
      (let [id (aget queue i) ^js others (.get near id)]
        ;; the last link first
        (loop [j (dec (.-length others))]
          (when (>= j 0)
            (let [other (aget others j)]
              (when-not (.has up other)
                (.set up other (.get up id))
                (.push queue other)))
            (recur (dec j)))))
      (recur (inc i)))))

(defn- add-peers! [^js up ^js kinds edges]
  (let [chains (js/Map.) ; {kind {id [linked ids]}}
        link!  (fn [^js near a b]
                 (if-let [^js others (.get near a)] (.push others b) (.set near a #js [b])))]
    (reduce-kv (fn [_ _ {:keys [from to rel origin]}]
                 (when-let [kind (.get peer-kinds rel)]
                   (when (and (keyword-identical? kind (.get kinds from)) (keyword-identical? kind (.get kinds to))
                              (not= :user origin))
                     (when-not (.has chains kind) (.set chains kind (js/Map.)))
                     (link! (.get chains kind) from to)
                     (link! (.get chains kind) to from)))
                 nil)
               nil edges)
    (doseq [kind (keys peers) :let [^js near (.get chains kind)] :when near]
      (let [ids (.sort (js/Array.from (.keys near)))]
        ;; not that of a pull request: what is only in there says nothing about the rest
        (share-home! up near (.filter ids #(and (.has up %)
                                                (not= :pull-request (.get kinds (.get up %))))))
        ;; the rest have no home at all, so those linked together share an area
        (doseq [id ids :when (not (.has up id))]
          (.set up id [:group id])
          (share-home! up near #js [id]))))))

(defn- kinds-of ^js [nodes]
  (let [kinds (js/Map.)]
    (reduce-kv (fn [_ id node] (.set kinds id (:kind node)) nil) nil nodes)
    kinds))

(defn- all-homes
  "{:up {id home} :ringed ids}, going by the `best` home of each on its own."
  [^js best ^js kinds edges]
  (let [up (js/Map.)]
    (.forEach best (fn [^js found id] (.set up id (aget found 1))))
    (let [ringed (break-circles! up)]
      (add-peers! up kinds edges)
      {:up up :ringed ringed})))

(defn- from-js [^js m]
  (let [found (volatile! (transient {}))]
    (.forEach m (fn [v k] (vswap! found assoc! k v)))
    (persistent! @found)))

(defn parents
  "Id to the id it belongs to, or to [:group id] for an area with nothing at its centre."
  [{:keys [nodes edges]}]
  (let [kinds (kinds-of nodes)]
    (from-js (:up (all-homes (homes-by-relation kinds edges) kinds edges)))))

(def ^:private many "From here on, changes are worked out quicker all at once." 5000)

(defn- circular? [^js up id]
  (loop [at (.get up id) n 0]
    (cond (nil? at) false (or (= at id) (< 1000 n)) true :else (recur (.get up at) (inc n)))))

(defn- rehome
  "What changed since `before`: {:kinds :best :up :ringed}, :moved with those that belong
  elsewhere now, are new or are gone, and :sizes. nil when starting over is better."
  [{:keys [nodes edges] :as before} scene kind-size]
  (let [ids (patch/changed-keys nodes (:nodes scene))
        ks  (patch/changed-keys edges (:edges scene))
        ids (filterv (fn [id] (not (keyword-identical? (:kind (get nodes id)) (:kind (get (:nodes scene) id))))) ids)]
    (cond
      (or (< many (+ (count ids) (count ks)))
          (some #(and (contains? nodes %) (contains? (:nodes scene) %)) ids))
      nil

      ;; a label, a state, or links that say nothing of this: no need to copy anything
      (and (empty? ids)
           (not-any? #(not= (:scale (get nodes %)) (:scale (get (:nodes scene) %))) (patch/changed-keys nodes (:nodes scene)))
           (not-any? #(let [{:keys [rel]} (or (get edges %) (get (:edges scene) %))]
                        (or (.has homes-by-rel rel) (.has peer-kinds rel))) ks))
      (assoc (select-keys before [:kinds :best :up :ringed :sizes]) :moved (js/Set.))

      :else
      (let [kinds (js/Map. (:kinds before))
            best  (js/Map. (:best before))
            moved (js/Set. (into-array ids))
            look  (js/Set.) ; whose home may be another
            redo  (js/Set.) ; of those, the ones that lost what told us
            peer? (fn [id] (contains? peers (or (.get kinds id) (.get ^js (:kinds before) id))))
            chain (volatile! (some peer? ids))]
        ;; another size, so what is around it has to make room
        (doseq [id (patch/changed-keys nodes (:nodes scene))
                :when (not= (:scale (get nodes id)) (:scale (get (:nodes scene) id)))]
          (.add moved id))
        (doseq [id ids]
          (if-let [node (get (:nodes scene) id)]
            (.set kinds id (:kind node))
            (do (.delete kinds id) (.delete best id))))
        (doseq [k ks :let [{:keys [from to rel] :as edge} (or (get edges k) (get (:edges scene) k))]]
          (when (and (.has peer-kinds rel) (peer? from) (peer? to)) (vreset! chain true))
          (when (.has homes-by-rel rel)
            (.add look from)
            (.add look to)
            (when (identical? edge (get edges k)) ; changed or gone
              (doseq [[id other] [[from to] [to from]] :let [^js had (.get best id)]]
                (when (and had (= other (aget had 1))) (.add redo id))))))
        (.forEach redo #(.delete best %))
        (if (pos? (.-size redo))
          (reduce-kv (fn [_ _ {:keys [from to] :as edge}]
                       (when (or (.has redo from) (.has redo to)) (offers! best kinds edge redo))
                       nil)
                     nil (:edges scene)))
        (doseq [k ks :let [edge (get (:edges scene) k)] :when edge] (offers! best kinds edge nil))
        (let [^js old-best (:best before)
              ^js old-up   (:up before)
              home         (fn [^js m id] (when-let [^js found (.get m id)] (aget found 1)))
              other        (into [] (remove #(= (home best %) (home old-best %)))
                                 (into (set ids) (es6-iterator-seq (.values look))))
              up           (js/Map. old-up)]
          (doseq [id other]
            (if-let [to (home best id)] (.set up id to) (.delete up id)))
          ;; chains and circles are about more than those that changed
          (let [{:keys [up ringed]}
                (if (or @chain (some #(or (peer? %) (.has ^js (:ringed before) %) (circular? up %)) other))
                  (all-homes best kinds (:edges scene))
                  {:up up :ringed (:ringed before)})]
            (.forEach up (fn [to id] (when-not (= to (.get old-up id)) (.add moved id))))
            (.forEach old-up (fn [_ id] (when-not (.has up id) (.add moved id))))
            {:kinds kinds :best best :up up :ringed ringed :moved moved
             :sizes (into (:sizes before)
                          (keep #(when-let [kind (.get kinds %)] [kind (kind-size kind)])) ids)}))))))

(defn belongings
  "{:up {id home}}, a js/Map, with :moved, a js/Set of those for which that is different since
  `before`, the last result, or nil when it was worked out anew. For use without a layout."
  [{:keys [nodes edges] :as scene} before]
  (let [none (constantly 0)]
    (merge (or (when before (rehome before scene none))
               (let [kinds (kinds-of nodes), best (homes-by-relation kinds edges)]
                 (assoc (all-homes best kinds edges) :kinds kinds :best best :sizes {} :moved nil)))
           {:nodes nodes :edges edges})))

(defn parts
  "What can be looked at on its own: all that holds something, as {:id :held :areas} with
  how much is in it and how much of that holds something too. Those with most areas come
  first, since they have most to arrange. Takes the result of `parents`."
  [parents]
  (let [tally  (fn [ids]
                 (let [found (volatile! {})]
                   (doseq [id ids]
                     (loop [at (parents id)]
                       (when at (vswap! found update at (fnil inc 0)) (recur (parents at)))))
                   @found))
        held   (tally (keys parents))
        areas  (tally (keys held))]
    (sort-by (juxt (comp - :areas) (comp - :held) (comp str :id))
             (for [[id n] held] {:id id :held n :areas (areas id 0)}))))

(defn part
  "The scene with only `id` and what belongs to it, at any depth."
  [{:keys [nodes edges]} parents id]
  (let [children (group-by parents (keys parents))
        ids      (into #{} (filter nodes) (tree-seq children children id))]
    {:nodes (select-keys nodes ids)
     :edges (into {} (filter (fn [[_ {:keys [from to]}]] (and (ids from) (ids to)))) edges)}))

;; --- a few things ------------------------------------------------------------

(def ^:private few "Up to this many things are each given room for a label." 60)
(def ^:private near "Pixels to a unit of the layout that those are meant to be seen at." 2)
(def ^:private largest "Radius in pixels of the largest, for which that may be less." 40)
(def ^:private room "Pixels each way that those take up at least, or a single one would fill the window." 640)
(def ^:private airy "How many times the room that they need themselves they get to begin with." 1.7)
(def ^:private apart "How many times further from each other they go to fill that, at most." 4)
(def ^:private beside "Pixels between a node and its label, and the next one." 8)
(def ^:private give
  "Room for a label, as a share of how wide it is. In a small window all is drawn closer
  together, but text stays as large as it was."
  1.25)

(defn- make-room!
  "Moves boxes, #js {:x :y :left :right :half} in pixels, until none overlap. Each pair goes
  the shortest way, which for something as wide as a label is mostly up or down."
  [^js boxes]
  (loop [rounds 300]
    (let [moved (volatile! false)]
      (dotimes [i (.-length boxes)]
        (dotimes [j i]
          (let [^js a (aget boxes i), ^js b (aget boxes j)
                ;; the later one goes right or down when they are in the very same spot
                right? (>= (.-x a) (.-x b))
                below? (>= (.-y a) (.-y b))
                dx (if right?
                     (- (+ (.-x b) (.-right b)) (- (.-x a) (.-left a)))
                     (- (+ (.-x a) (.-right a)) (- (.-x b) (.-left b))))
                dy (- (+ (.-half a) (.-half b)) (abs (- (.-y a) (.-y b))))]
            (when (and (< 0.5 dx) (< 0.5 dy))
              (vreset! moved true)
              (if (< dx dy)
                (let [by (/ (if right? dx (- dx)) 2)]
                  (set! (.-x a) (+ (.-x a) by))
                  (set! (.-x b) (- (.-x b) by)))
                (let [by (/ (if below? dy (- dy)) 2)]
                  (set! (.-y a) (+ (.-y a) by))
                  (set! (.-y b) (- (.-y b) by))))))))
      (when (and @moved (pos? rounds)) (recur (dec rounds))))))

(defn- ends
  "The least and the most that `items` reach to."
  [items least most]
  [(transduce (map least) min js/Infinity items) (transduce (map most) max (- js/Infinity) items)])

(defn loosen
  "Packed as tight as they are, a few things would fill the window and hide each other's
  labels. This moves them apart until each has room for its label, which goes to the right
  of it. `label-width` gives how wide that is in pixels, by id. Also adds a :frame, what to
  fit to the window as {:x [from to] :y [from to]}: some room at least, so that nothing gets
  very large. A layout of more than a few things stays as it is."
  [{:keys [places] :as layout} label-width]
  (if-not (<= 1 (count places) few)
    layout
    (let [ids    (sort (keys places)) ; so it never depends on the order they came in
          discs  (vals places)
          widths (mapv #(* give (label-width %)) ids)
          scale  (min near (/ largest (transduce (map :size) max 0 discs)))
          radius #(* 1.3 scale (:size (places %))) ; what you select is drawn larger
          tall   #(max beside (+ (radius %) 2))
          wide   #(+ (* 2 (+ (radius %1) beside)) %2)
          side   (max room (js/Math.sqrt (* airy (reduce + (map #(* 2 (tall %1) (wide %1 %2)) ids widths)))))
          ;; along one axis: the middle, and pixels to a unit to begin with
          along  (fn [k side]
                   (let [[from to] (ends discs #(- (k %) (:size %)) #(+ (k %) (:size %)))]
                     [(/ (+ from to) 2) (* scale (max 1 (min apart (/ side (* scale (- to from))))))]))
          [cx fx] (along :x (- side (reduce max widths)))
          [cy fy] (along :y side)
          boxes  (into-array
                  (map (fn [id width]
                         (let [{:keys [x y]} (places id)
                               left (+ (radius id) beside)]
                           #js {:x (* fx (- x cx)) :y (* fy (- y cy))
                                :left left :right (- (wide id width) left) :half (tall id)}))
                       ids widths))
          _      (make-room! boxes)
          units  (fn [centre px] (+ centre (/ px scale)))
          framed (fn [centre [from to]]
                   (let [half (/ (max room (- to from)) 2), middle (/ (+ from to) 2)]
                     [(units centre (- middle half)) (units centre (+ middle half))]))]
      (assoc layout
             :places (into {} (map (fn [id ^js b] [id (assoc (places id) :x (units cx (.-x b)) :y (units cy (.-y b)))])
                                   ids boxes))
             :frame  {:x (framed cx (ends boxes (fn [^js b] (- (.-x b) (.-left b))) (fn [^js b] (+ (.-x b) (.-right b)))))
                      :y (framed cy (ends boxes (fn [^js b] (- (.-y b) (.-half b))) (fn [^js b] (+ (.-y b) (.-half b)))))}))))

;; --- packing -----------------------------------------------------------------

(def defaults
  "What the packing goes by. The layout window has a slider for each."
  {:gap        1.2      ; room around each thing
   :margin     0.06     ; room between areas, as a share of the one being placed
   :growth     0.7      ; how much larger something gets with what it holds
   :growth-max 40       ; and by how much at most
   :step       1.04     ; the room for small things goes up in steps of this factor
   :turn       2.399963 ; the golden angle, from where one area is tried to the next
   :sides      16})     ; how many sides each area is tried from

(defn- round-up
  "To steps of 4% unless told otherwise. Small arrivals then rarely change how much room
  an area takes, so what surrounds it stays put."
  [r step]
  (js/Math.pow step (js/Math.ceil (/ (js/Math.log r) (js/Math.log step)))))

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
  [n {:keys [turn sides]}]
  (map #(let [a (+ (* turn n) (* 2 js/Math.PI (/ % sides)))] [(js/Math.cos a) (js/Math.sin a)])
       (range sides)))

(defn- distance-to-touch
  "How far from `cx`,`cy` towards `ux`,`uy` a shape must be for all its discs to
  clear those in `placed`, or anything from `limit` up when it is no less than that.
  Discs are #js [x y r], and `extent` reaches around the shape. What was placed is
  #js [x y extent discs] each, so that most of it is passed over as a whole."
  [^js placed ^js shape extent cx cy ux uy margin limit]
  (let [m (.-length shape)]
    ;; the last ones are on the outside: starting there leaves the least to look at
    (loop [g (dec (.-length placed)) far 0]
      (if (or (neg? g) (>= far limit))
        far
        (let [^js group (aget placed g)
              gx   (- (aget group 0) cx) gy (- (aget group 1) cy)
              wide (+ (aget group 2) margin extent 1e-6)]
          (recur
           (dec g)
           (if (or (>= (js/Math.abs (- (* gx uy) (* gy ux))) wide)
                   (<= (+ (* gx ux) (* gy uy) wide) far))
             far
             (let [^js discs (aget group 3) n (.-length discs)]
               (loop [i 0 far far]
                 (if (or (== i n) (>= far limit))
                   far
                   (let [^js p (aget discs i)
                         px (- (aget p 0) cx) py (- (aget p 1) cy) pr (+ (aget p 2) margin)
                         near (+ pr extent)
                         ;; most discs are out of the way, or behind one already in it
                         skip? (or (>= (js/Math.abs (- (* px uy) (* py ux))) near)
                                   (<= (+ (* px ux) (* py uy) near) far))]
                     (recur (inc i)
                            (if skip?
                              far
                              (loop [j 0 far far]
                                (if (== j m)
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
                                             far))))))))))))))))))

(defn- shifted [^js discs dx dy]
  (.map discs (fn [^js d] #js [(+ dx (aget d 0)) (+ dy (aget d 1)) (aget d 2)])))

(defn- extent-of [^js discs]
  (areduce discs i far 0
           (let [^js d (aget discs i)]
             (js/Math.max far (+ (aget d 2) (js/Math.hypot (aget d 0) (aget d 1)))))))

(defn- same-outline? [a b]
  (or (identical? a b)
      (and (= (:id a) (:id b)) (== (:r a) (:r b))
           (let [^js p (:discs a) ^js q (:discs b)]
             (and (== (.-length p) (.-length q))
                  (.every p (fn [^js d i]
                              (let [^js e (aget q i)]
                                (and (== (aget d 0) (aget e 0)) (== (aget d 1) (aget e 1))
                                     (== (aget d 2) (aget e 2)))))))))))

(defn- closest-spot
  "Where an area touches those in `placed`, coming from whichever side brings it
  nearest. The side it was on before, `was`, wins unless another is much nearer:
  a map that turns over when a file is added can't be learned."
  [placed {:keys [discs r extent]} n cx cy was {:keys [margin] :as options}]
  (let [far   (fn [[ux uy] limit] (distance-to-touch placed discs extent cx cy ux uy (* margin r) limit))
        start (if was [(* 0.75 (far was js/Infinity)) was] [js/Infinity nil])
        [_ side] (reduce (fn [best side]
                           (let [d (far side (first best))] (if (< d (first best)) [d side] best)))
                         start (directions n options))
        d     (far side js/Infinity)]
    {:x (+ cx (* d (first side))) :y (+ cy (* d (second side))) :side side}))

(defn- clear?
  "Whether a shape at `x`,`y` is clear of all in `placed`, or nearly so."
  [^js placed ^js shape extent x y slack]
  (not (.some placed
              (fn [^js group]
                (and (< (js/Math.hypot (- (aget group 0) x) (- (aget group 1) y)) (+ extent (aget group 2)))
                     (.some ^js (aget group 3)
                            (fn [^js p]
                              (let [px (- (aget p 0) x) py (- (aget p 1) y) pr (- (aget p 2) slack)]
                                (and (< (js/Math.hypot px py) (+ pr extent))
                                     (.some shape (fn [^js q]
                                                    (< (js/Math.hypot (- px (aget q 0)) (- py (aget q 1)))
                                                       (+ pr (aget q 2))))))))))))))

(defn- first-gap
  "How far from `cx`,`cy` towards `ux`,`uy`, but no less than `start`, a shape first fits
  between those in `placed`."
  [^js placed ^js shape extent cx cy ux uy margin start]
  (let [taken #js []]
    (.forEach placed
              (fn [^js group]
                (let [gx (- (aget group 0) cx) gy (- (aget group 1) cy) wide (+ extent margin (aget group 2))]
                  (when (and (< (js/Math.abs (- (* gx uy) (* gy ux))) wide)
                             (> (+ (* gx ux) (* gy uy) wide) start))
                    (.forEach ^js (aget group 3)
                              (fn [^js p]
                                (let [px (- (aget p 0) cx) py (- (aget p 1) cy) pr (+ (aget p 2) margin)]
                                  (when (and (< (js/Math.abs (- (* px uy) (* py ux))) (+ pr extent))
                                             (> (+ (* px ux) (* py uy) pr extent) start))
                                    (.forEach shape
                                              (fn [^js q]
                                                (let [dx (- px (aget q 0)) dy (- py (aget q 1))
                                                      along (+ (* dx ux) (* dy uy)) across (- (* dx uy) (* dy ux))
                                                      reach (+ pr (aget q 2))
                                                      room  (- (* reach reach) (* across across))]
                                                  (when (pos? room)
                                                    (let [half (js/Math.sqrt room)]
                                                      (when (> (+ along half) start)
                                                        (.push taken #js [(- along half) (+ along half)])))))))))))))))
    (.sort taken (fn [^js a ^js b] (- (aget a 0) (aget b 0))))
    (loop [i 0 at start]
      (if (or (== i (.-length taken)) (>= (aget taken i 0) at))
        at
        (recur (inc i) (js/Math.max at (aget taken i 1)))))))

(defn- placed-at [{:keys [discs extent]} {:keys [x y]}] #js [x y extent (shifted discs x y)])

(defn- lay-out
  "Slides each area, biggest first, against those already there. Returns {id spot}."
  [areas sides options]
  (let [placed #js []]
    (loop [n 0 todo (seq areas) wx 0 wy 0 w 0 spots {}]
      (if-let [{:keys [id r] :as a} (first todo)]
        (let [{:keys [x y] :as spot} (if (zero? n) {:x 0 :y 0} (closest-spot placed a n (/ wx w) (/ wy w) (sides id) options))
              weight (* r r)]
          (.push placed (placed-at a spot))
          (recur (inc n) (next todo) (+ wx (* weight x)) (+ wy (* weight y)) (+ w weight) (assoc spots id spot)))
        spots))))

(defn- centre-of [areas spots]
  (let [[wx wy w] (reduce (fn [[wx wy w] {:keys [id r]}]
                            (let [{:keys [x y]} (spots id) weight (* r r)]
                              [(+ wx (* weight x)) (+ wy (* weight y)) (+ w weight)]))
                          [0 0 0] areas)]
    [(/ wx w) (/ wy w)]))

(defn- resettle
  "The spots for a later version. Everything stays where it is, unless it is now in the way of
  something larger: then it goes outwards to the first gap. What is new goes around the rest."
  [areas {:keys [outlines spots]} {:keys [gap margin] :as options}]
  (let [slack   (* 0.4 gap) ; well within the room around each thing
        placed  #js []
        changed #js []
        [stay go]
        (reduce (fn [[stay go] {:keys [id discs extent] :as a}]
                  (let [{:keys [x y] :as spot} (spots id)
                        same? (and spot (same-outline? a (outlines id)))]
                    ;; those that are the same were clear of each other already
                    (if (and spot (clear? (if same? changed placed) discs extent x y slack))
                      (let [group (placed-at a spot)]
                        (.push placed group)
                        (when-not same? (.push changed group))
                        [(conj stay a) go])
                      [stay (conj go a)])))
                [[] []] areas)]
    (loop [n (count stay) todo (seq go) here stay found (select-keys spots (map :id stay))]
      (if-let [{:keys [id discs extent r] :as a} (first todo)]
        (let [[cx cy] (if (seq here) (centre-of here found) [0 0])
              {:keys [x y]} (spots id)
              away (when x (js/Math.hypot (- x cx) (- y cy)))
              spot (cond
                     (empty? here) {:x 0 :y 0}
                     (and away (pos? away))
                     (let [ux (/ (- x cx) away) uy (/ (- y cy) away)
                           d  (first-gap placed discs extent cx cy ux uy (* margin r) away)]
                       {:x (+ cx (* d ux)) :y (+ cy (* d uy)) :side [ux uy]})
                     :else (closest-spot placed a n cx cy nil options))]
          (.push placed (placed-at a spot))
          (recur (inc n) (next todo) (conj here a) (assoc found id spot)))
        found))))

(defn- nestle
  "Packs areas together. Going by outlines instead of one circle around each area is what
  keeps the map compact. `before` is the result for an earlier version, which this one stays
  close to: a map that turns over when a file is added can't be learned. Returns
  {:discs :parts}, centred, and what the next version needs."
  [areas before {:keys [gap] :as options}]
  (let [w      (transduce (map #(* (:r %) (:r %))) + 0 areas)
        close? (and before (< (/ 1 1.5) (/ w (:packed before)) 1.5)) ; or it would be full of holes
        spots  (if close?
                 (resettle areas before options)
                 (lay-out areas (comp :side (:spots before {})) options))
        [x y]  (centre-of areas spots)
        [cx cy :as centre] (let [[ox oy :as old] (:centre before)]
                             (if (and close? (<= (js/Math.hypot (- x ox) (- y oy)) (max (* 0.4 gap) (* 0.02 (js/Math.sqrt w)))))
                               old
                               [x y]))
        discs  #js []]
    (doseq [{:keys [id] :as a} areas, d (aget (placed-at a (spots id)) 3)] (.push discs d))
    {:discs    (shifted discs (- cx) (- cy))
     :parts    (mapv (fn [{:keys [id] :as a}] (let [{:keys [x y]} (spots id)] [a (- x cx) (- y cy)])) areas)
     :outlines (into {} (map (juxt :id identity)) areas)
     :spots    spots
     :centre   centre
     :packed   (if close? (:packed before) w)}))

(defn- disc [id r parts]
  {:id id :r r :extent r :discs #js [#js [0 0 r]] :parts parts})

(defn- build-area
  "The area of `id`, given those of what belongs to it and its earlier version, if any.
  `stands-for` is how many it is drawn for."
  [id kind-size stands-for inner before {:keys [gap growth growth-max step] :as options}]
  (let [held (transduce (map #(+ (:stands-for % 1) (:held %))) + 0 inner)
        size (when kind-size
               ;; what holds a lot is a landmark, and should look like one
               (+ kind-size (min growth-max (* growth (js/Math.sqrt held)))))
        self (when size (assoc (disc id (+ size gap) nil) :size size))]
    (if (empty? inner)
      (cond-> (assoc self :held 0) stands-for (assoc :stands-for stands-for))
      (let [{single true groups false} (group-by (comp zero? :held) inner)
            ;; its own small things stay close around it, bigger areas go outside those
            [core-r core] (pack (cond->> (biggest-first single) self (cons self)))
            core          (when (seq core) (disc id (round-up (+ core-r gap) step) core))]
        (if (empty? groups)
          (assoc core :held held)
          (let [{:keys [discs parts] :as nestled}
                (nestle (vec (biggest-first (cond->> groups core (cons core)))) (:nestled before) options)]
            {:id id :held held :discs discs :parts parts :extent (extent-of discs)
             :nestled (select-keys nestled [:outlines :spots :centre :packed])
             :r (js/Math.sqrt (transduce (map #(* (aget % 2) (aget % 2))) + 0 discs))}))))))

(defn- area-key "Something a js/Map can look up: groups are vectors, made anew each time." [id]
  (if (string? id) id (str id)))

(defn- area
  "Reuses the area in `seen` unless it is among the `dirty`, all if nil. Notes each one there."
  [id ^js children {:keys [size-of stands-for] :as how} ^js seen ^js dirty options]
  (let [k   (area-key id)
        old (.get seen k)]
    (if (and old dirty (not (.has dirty k)))
      old
      (let [inner (if-let [^js ids (.get children k)]
                    (.map ids #(area % children how seen dirty options))
                    #js [])
            new   (build-area id (when-not (vector? id) (size-of id)) (stands-for id) (vec inner) old options)]
        (.set seen k new)
        new))))

(defn- somewhere-in
  "The place [id x y] of one thing in an area at `x`,`y`."
  [area x y]
  (loop [{:keys [id size parts]} area x x y y]
    (if size
      [id x y]
      (let [[a dx dy] (first parts)] (recur a (+ x dx) (+ y dy))))))

(defn- positions
  "Where all in `root` is. An area that is still the same, in the same spot, is passed over:
  `places` has what is in it. `gone` are ids that no longer exist."
  [root ^js known places gone]
  (let [stays? (fn [{:keys [id] :as area} x y]
                 (when (and known (identical? area (.get known (area-key id))))
                   (let [[id x y] (somewhere-in area x y)
                         old      (get places id)]
                     (and old (== x (:x old)) (== y (:y old))))))
        moved  #js []]
    (loop [todo (list [root 0 0]) found (transient (reduce dissoc (or places {}) gone))]
      (if-let [[{:keys [id size parts] :as area} x y] (peek todo)]
        (if (stays? area x y)
          (recur (pop todo) found)
          (recur (into (pop todo) (map (fn [[a dx dy]] [a (+ x dx) (+ y dy)])) parts)
                 (if size
                   (let [old (get places id)]
                     (if (and old (== x (:x old)) (== y (:y old)) (== size (:size old)))
                       found
                       (do (.push moved id) (assoc! found id {:x x :y y :size size}))))
                   found)))
        (let [found (persistent! found)]
          (if places (patch/from found places (into (vec gone) moved)) (patch/stem found)))))))

(def ^:private top (area-key [:all]))

(defn- children-of
  "{area-key ids}, in an order that never depends on that of the scene."
  [^js up nodes]
  (let [children (js/Map.)
        groups   (js/Map.)
        roots    #js []]
    (doseq [id (.sort (into-array (keys nodes)))]
      (if-let [home (.get up id)]
        (let [k (area-key home)]
          (when (vector? home) (.set groups k home))
          (if-let [^js ids (.get children k)] (.push ids id) (.set children k #js [id])))
        (.push roots id)))
    (.set children top (.concat roots (.map (.sort (js/Array.from (.keys groups))) #(.get groups %))))
    children))

(defn- regroup
  "The same after those in `moved` came, went or belong elsewhere. Also returns the keys of
  all areas that are different for it."
  [^js before ^js old-up ^js up nodes ^js moved]
  (let [children (js/Map. before)
        dirty    (js/Set.)
        came     (js/Map.) ; {area-key ids}
        groups   (js/Map.)
        key-of   (fn [^js up id] (let [home (.get up id)] (if home (area-key home) top)))
        mark!    (fn [^js up k] ; and all it is in
                   (loop [k k]
                     (when-not (.has dirty k)
                       (.add dirty k)
                       (when-not (= k top) (recur (key-of up k))))))]
    (.forEach moved
              (fn [id]
                (let [k (key-of up id)]
                  (when (contains? nodes id)
                    (.set came k (doto (or (.get came k) #js []) (.push id)))
                    (when (vector? (.get up id)) (.set groups k (.get up id)))))))
    (let [touched (js/Set. (.keys came))]
      (.forEach moved #(.add touched (key-of old-up %)))
      (.forEach touched
                (fn [k]
                  (when-not (= k top)
                    (let [ids (.concat (.filter (or (.get children k) #js []) #(not (.has moved %))) (or (.get came k) #js []))]
                      (if (pos? (.-length ids)) (.set children k (.sort ids)) (.delete children k))))))
      (let [[roots old-groups] ((juxt remove filter) vector? (.get children top))
            roots  (.sort (.concat (into-array (remove #(.has moved %) roots)) (or (.get came top) #js [])))]
        (doseq [g old-groups] (.set groups (area-key g) g))
        (.set children top
              (.concat roots (.map (.sort (.filter (js/Array.from (.keys groups)) #(.has children %))) #(.get groups %)))))
      ;; what is new has no area yet, and what is around it differs for it
      (.forEach touched (fn [k] (mark! up k) (mark! old-up k)))
      (.forEach moved #(when (contains? nodes %) (.add dirty %)))
      (.add dirty top))
    [children dirty]))

(defn arrange
  "Returns {:parents, :places {id {:x :y :size}}, :span, :homes, :areas}, where :homes has the
  :parents as a js/Map. `kind-size` gives the radius of a kind, which the :scale of a node multiplies. Passing the :areas of the last
  layout spares working out again what stayed the same, and keeps the rest where it was.
  `options` replace some of the `defaults`; only pass :areas that were worked out with the same ones."
  ([scene kind-size] (arrange scene kind-size nil))
  ([scene kind-size areas] (arrange scene kind-size areas nil))
  ([{:keys [nodes edges] :as scene} kind-size {:keys [layout] :as areas} options]
   (let [options (merge defaults options)
         how     {:size-of    #(let [{:keys [kind scale]} (get nodes %)] (* (kind-size kind) (or scale 1)))
                  :stands-for #(let [{:keys [bundle scale]} (get nodes %)] (when scale bundle))}
         change  (when (and (:seen areas) (seq nodes) (seq (:nodes areas))
                            (every? (fn [[kind size]] (= size (kind-size kind))) (:sizes areas)))
                   (rehome areas scene kind-size))
         finish  (fn [layout state] (assoc layout :areas (merge state {:layout layout :nodes nodes :edges edges})))]
     (cond
       (empty? nodes) {:parents {} :places {} :span 0 :homes (js/Map.)}

       (nil? change)
       (let [kinds  (kinds-of nodes)
             best   (homes-by-relation kinds edges)
             {:keys [^js up] :as found} (all-homes best kinds edges)
             children (children-of up nodes)
             ;; areas there were before still say where things were
             seen   (js/Map. (:seen areas))
             root   (area [:all] children how seen nil options)]
         (.forEach seen (fn [_ k] (when-not (or (.has kinds k) (.has children k)) (.delete seen k))))
         (finish {:parents (patch/stem (from-js up))
                  :places  (positions root nil nil nil)
                  :span    (* 2 (:extent root))
                  :homes   up}
                 (merge found {:kinds kinds :best best :children children :seen seen
                               :sizes (into {} (map (juxt identity kind-size)) (js/Set. (.values kinds)))})))

       ;; a label or a state changed, or a link that has no part in this
       (zero? (.-size ^js (:moved change)))
       (finish layout (merge areas (dissoc change :moved)))

       :else
       (let [{:keys [^js moved ^js up]} change
             [children dirty] (regroup (:children areas) (:up areas) up nodes moved)
             known  (:seen areas)
             seen   (js/Map. known)
             ids    (vec (es6-iterator-seq (.values moved)))
             gone   (filterv #(not (contains? nodes %)) ids)
             _      (.forEach dirty #(when-not (or (.has children %) (contains? nodes %)) (.delete seen %)))
             _      (doseq [id gone] (.delete seen id))
             root   (area [:all] children how seen dirty options)
             before (:parents layout)]
         (finish {:parents (patch/from (reduce (fn [m id] (if-let [home (.get up id)] (assoc m id home) (dissoc m id))) before ids)
                                       before ids)
                  :places  (positions root known (:places layout) gone)
                  :span    (* 2 (:extent root))
                  :homes   up}
                 (merge areas (dissoc change :moved) {:children children :seen seen})))))))

(defn unobstructed
  "Of labels, as [id left top right bottom] with the most important first, the ids of those
  that can stay without lying over one before them."
  [labels]
  (loop [[[id l t r b :as label] & more] labels, stay [], ids #{}]
    (cond (nil? label) ids
          (some (fn [[_ l2 t2 r2 b2]] (and (< l r2) (< l2 r) (< t b2) (< t2 b))) stay) (recur more stay ids)
          :else (recur more (conj stay label) (conj ids id)))))
