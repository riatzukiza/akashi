(ns akashi.renderer.bundles
  "Many things with a single link, all to the same one, say little each by themselves, and so do
  those with only a little more hanging from them. They become one node, a bundle, until you
  open it. Only for drawing: nothing else knows of these."
  (:require [akashi.patch :as patch]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.layout :as layout]
            [clojure.string :as str]))

(def ^:private enough "Fewer than this are left as they are." 5)
(def ^:private little "What holds more than this, itself included, is worth seeing by itself." 10)

(defn hopeless?
  "For those by links: whether a scene is so large that bundles wouldn't make it small enough to arrange by links.
  Finding them goes through all of it, each time that something changes."
  [{:keys [nodes]}]
  (< 50000 (count nodes)))

(defn bundle? [id] (and (string? id) (str/starts-with? id "bundle:")))

(defn- same [before k v] (let [old (get before k)] (if (= old v) old v)))

(defn- neighbours
  "A js/Map of id to one of those it is linked to, with #js [rel out?]. Links of a `faint?`
  relation don't count."
  [nodes edges faint?]
  (let [near  (js/Map.)
        note! (fn [id other rel out?]
                (let [^js others (or (.get near id) (let [m (js/Map.)] (.set near id m) m))
                      ^js old    (.get others other)]
                  ;; whichever comes first by name, so that the order of links is no matter
                  (when (or (nil? old) (neg? (compare [rel out?] [(aget old 0) (aget old 1)])))
                    (.set others other #js [rel out?]))))]
    (reduce-kv (fn [_ _ {:keys [from to rel]}]
                 (when-not (or (= from to) (faint? rel) (not (contains? nodes from)) (not (contains? nodes to)))
                   (note! from to rel true)
                   (note! to from rel false))
                 nil)
               nil edges)
    near))

(defn- hanging
  "A js/Map of id to the only one it hangs from: it has no other link, apart from those to what
  hangs from itself, if that is little. Goes from the outside in."
  [^js near]
  (let [up     (js/Map.)
        weight (js/Map.) ; how much each is with all that hangs from it
        left   (js/Map.) ; how many others each is linked to that don't hang from it
        queue  #js []]
    (.forEach near (fn [^js others id]
                     (.set left id (.-size others))
                     (when (== 1 (.-size others)) (.push queue id))))
    (.sort queue)
    (loop [i 0]
      (when (< i (.-length queue))
        (let [id (aget queue i) own (or (.get weight id) 1)]
          ;; the last two of a few would otherwise hang from each other
          (when (and (== 1 (.get left id)) (<= own little))
            (let [hub (first (remove #(.has up %) (es6-iterator-seq (.keys ^js (.get near id)))))
                  n   (dec (.get left hub))]
              (.set up id hub)
              (.set left hub n)
              (.set weight hub (+ own (or (.get weight hub) 1)))
              (when (== 1 n) (.push queue hub)))))
        (recur (inc i))))
    up))

(defn- bundles
  "{:groups, :home}: js/Maps of the id of each bundle to those it is made of, and of everything
  in one, which includes what hangs from those, to the outermost that it is in."
  [nodes edges faint? opened]
  (let [near   (neighbours nodes edges faint?)
        up     (hanging near)
        groups (js/Map.)
        direct (js/Map.)
        home   (js/Map.)]
    (.forEach up
              (fn [hub id]
                (let [{:keys [kind claim?]} (get nodes id)
                      ^js link (.get ^js (.get near id) hub)
                      ;; what nobody verified doesn't mix with what is known
                      k (str "bundle:" hub "|" (name kind) "|" (aget link 0) "|" (if (aget link 1) "out" "in") (when claim? "|claim"))]
                  (if-let [^js ids (.get groups k)] (.push ids id) (.set groups k #js [id])))))
    (.forEach groups (fn [^js ids k]
                       (if (or (< (.-length ids) enough) (contains? opened k))
                         (.delete groups k)
                         (.forEach ids #(.set direct % k)))))
    (.forEach up (fn [_ id]
                   (loop [at id outermost nil]
                     (if (nil? at)
                       (when outermost (.set home id outermost))
                       (recur (.get up at) (or (.get direct at) outermost))))))
    ;; those within another don't show
    (.forEach groups (fn [^js ids k] (when-not (= k (.get home (aget ids 0))) (.delete groups k))))
    {:groups groups :home home}))

(defn fold
  "{:scene, :home, :link}: the scene with its bundles, and as js/Maps the bundle that each thing
  is in and the link that each other link became part of. Those in `opened` stay open. `before`
  is the last result, whose values are used again where they are the same."
  [{:keys [nodes edges] :as scene} faint? opened before]
  (let [{:keys [^js groups ^js home]} (bundles nodes edges faint? opened)
        link   (js/Map.)
        {old-nodes :nodes old-edges :edges} (:scene before)]
    (if (zero? (.-size groups))
      {:scene scene :home home :link link}
      (let [left (volatile! (transient nodes))
            kept (volatile! (transient edges))]
        (.forEach groups
                  (fn [^js ids k]
                    (let [{:keys [kind claim?]} (get nodes (aget ids 0))
                          n (.-length ids)]
                      (vswap! left assoc! k
                              (same old-nodes k (cond-> {:id k :kind kind :bundle n
                                                         :label (str (.toLocaleString n) " " (get-in kinds/style [kind :label]))}
                                                  claim? (assoc :claim? true)))))))
        (.forEach home (fn [_ id] (vswap! left dissoc! id)))
        (reduce-kv (fn [_ k {:keys [from to rel origin]}]
                     (let [a (.get home from) b (.get home to)]
                       (when (or a b)
                         (let [from (or a from) to (or b to)
                               new  (str "bundled:" from ">" rel ">" to (when (= :user origin) ">user"))]
                           (vswap! kept dissoc! k)
                           (when-not (= from to) ; within a bundle
                             (.set link k new)
                             (vswap! kept assoc! new (same old-edges new {:from from :to to :rel rel :origin origin}))))))
                     nil)
                   nil edges)
        {:scene {:nodes (persistent! @left) :edges (persistent! @kept)} :home home :link link}))))

;; --- by place ----------------------------------------------------------------

;; There what counts is not the links but what belongs to the same thing. A message links to
;; each web page too, and still most of a ball of pages is just that. Only what makes large
;; balls folds, since this is how everything is shown unless you ask for something else.

(def ^:private many "Fewer than this in one place, of a kind, are left as they are." 500)

(defn- key-of [hub kind] (str "bundle:" hub "|" (name kind)))

(defn- balls
  "{:home, :groups, :beside}: js/Maps of each thing in a bundle to the id of that, of that to
  #js [kind how-many], and of everything to how many belong right to it. `up` is {id home}."
  [^js up ^js kinds ^js claims opened]
  (let [beside (js/Map.) ; how many belong right to each
        weight (js/Map.) ; and how many at any depth, as far as it matters
        home   (js/Map.)
        groups (js/Map.)
        light? (fn [id] (< (or (.get weight id) 0) little))]
    (.forEach up (fn [hub _] (.set beside hub (inc (or (.get beside hub) 0)))))
    (when (.some (js/Array.from (.values beside)) #(<= many %))
      (.forEach up (fn [hub _]
                     ;; what all is in is at least as heavy, so this can stop at the first
                     (loop [at hub]
                       (when (and (string? at) (light? at))
                         (.set weight at (inc (or (.get weight at) 0)))
                         (recur (.get up at))))))
      (let [found (js/Map.)] ; {hub {kind ids}}
        (.forEach up (fn [hub id]
                       (when (and (<= many (.get beside hub)) (string? hub) (light? id) (not (.has claims id)))
                         (let [^js of   (or (.get found hub) (let [m (js/Map.)] (.set found hub m) m))
                               ^js kind (.get kinds id)
                               ^js ids  (.get of (.-fqn kind))]
                           (if ids (.push ids id) (.set of (.-fqn kind) #js [id]))))))
        (.forEach found
                  (fn [^js of hub]
                    (.forEach of (fn [^js ids kind]
                                   (let [k (key-of hub kind)]
                                     (when (and (<= many (.-length ids)) (not (contains? opened k)))
                                       (.set groups k #js [(keyword kind) (.-length ids)])
                                       (.forEach ids #(.set home % k)))))))))
      (when (pos? (.-size groups))
        (let [direct (js/Map. home)]
          (.forEach up (fn [hub id]
                         (when-not (.has direct id)
                           (loop [at hub]
                             (when (and (string? at) (light? at))
                               (if-let [k (.get direct at)] (.set home id k) (recur (.get up at)))))))))))
    {:home home :groups groups :beside beside}))

(defn- balls-on!
  "Has `before`, a result of `balls`, be about what came and went since. nil, with nothing
  changed, when it may matter to more than those and the count of one bundle each."
  [{:keys [^js home ^js groups ^js beside] :as before} ^js old-up ^js up ^js old-kinds ^js kinds ^js claims ^js moved]
  (let [ids   (js/Array.from moved)
        ;; what something else belongs to can change what that counts as
        plain (fn [id] (let [came? (not (.has old-kinds id)) gone? (not (.has kinds id))
                             hub   (.get (if came? up old-up) id)
                             k     (when (string? hub) (key-of hub (.get (if came? kinds old-kinds) id)))]
                         (cond
                           (= came? gone?)                         nil
                           (or (.has beside id) (.has claims id))  nil
                           (nil? hub)                              #js [id came? nil nil]
                           (not (string? hub))                     nil
                           (.has moved hub)                        nil
                           (.has home hub)                         nil
                           (.has groups k)                         (when (or came? (.has home id)) #js [id came? hub k])
                           ;; so large that it may have a bundle to begin or to join, now or soon
                           (<= (dec many) (or (.get beside hub) 0)) nil
                           ;; what it was in holds less now, and may be little enough to join
                           (and (not came?)
                                (loop [at (.get old-up hub)]
                                  (and (some? at) (or (<= many (or (.get beside at) 0)) (recur (.get old-up at)))))) nil
                           :else                                   #js [id came? hub nil])))
        all   (.map ids plain)
        net   (js/Map.)]
    (when-not (.some all nil?)
      (.forEach all (fn [^js one] (let [k (or (aget one 3) (aget one 2))]
                                    (when k (.set net k (+ (or (.get net k) 0) (if (aget one 1) 1 -1)))))))
      (when (.every (js/Array.from (.entries net))
                    (fn [^js e] (if-let [^js group (.get groups (aget e 0))]
                                  (<= many (+ (aget group 1) (aget e 1)))
                                  (< (+ (or (.get beside (aget e 0)) 0) (aget e 1)) many))))
        (.forEach all (fn [^js one]
                        (let [id (aget one 0) came? (aget one 1) hub (aget one 2) k (aget one 3)]
                          (when hub
                            (let [n (+ (or (.get beside hub) 0) (if came? 1 -1))]
                              (if (pos? n) (.set beside hub n) (.delete beside hub))))
                          (when k
                            (if came? (.set home id k) (.delete home id))
                            (let [^js group (.get groups k)]
                              (.set groups k #js [(aget group 0) (+ (aget group 1) (if came? 1 -1))]))))))
        (select-keys before [:home :groups :beside])))))

(defn- ball-node [k ^js group]
  (let [kind (aget group 0) n (aget group 1)]
    {:id k :kind kind :bundle n :label (str (.toLocaleString n) " " (get-in kinds/style [kind :label]))
     ;; in steps, or each that arrives would have everything around it move
     :scale (js/Math.pow 1.04 (js/Math.round (/ (js/Math.log (* 1.2 (js/Math.pow n 0.3))) (js/Math.log 1.04))))}))

(defn- add-link!
  "Puts a link in `kept`, a volatile with a transient, or has it be part of one of a bundle."
  [kept touched {:keys [^js home ^js link ^js tally]} k {:keys [from to rel origin] :as edge}]
  (let [a (.get home from) b (.get home to)]
    (if-not (or a b)
      (do (vswap! kept assoc! k edge) (.push touched k))
      (let [from (or a from) to (or b to)]
        (when-not (= from to) ; within a bundle
          (let [new (str "bundled:" from ">" rel ">" to (when (= :user origin) ">user"))
                n   (or (.get tally new) 0)]
            (.set link k new)
            (.set tally new (inc n))
            (when (zero? n)
              (vswap! kept assoc! new {:from from :to to :rel rel :origin origin})
              (.push touched new))))))))

(defn- drop-link! [kept touched {:keys [^js link ^js tally]} k]
  (let [new (.get link k)
        n   (when new (dec (.get tally new)))]
    (.delete link k)
    (cond
      (nil? new) (do (vswap! kept dissoc! k) (.push touched k))
      (pos? n)   (.set tally new n)
      :else      (do (.delete tally new) (vswap! kept dissoc! new) (.push touched new)))))

(defn- claims-in [nodes]
  (let [found (js/Set.)]
    (reduce-kv (fn [_ id node] (when (:claim? node) (.add found id)) nil) nil nodes)
    found))

(defn- gather-all [{:keys [nodes edges] :as scene} {:keys [up kinds]} opened]
  (let [claims (claims-in nodes)
        {:keys [^js home ^js groups beside]} (balls up kinds claims opened)
        made   {:home home :groups groups :beside beside :claims claims :link (js/Map.) :tally (js/Map.)}]
    (if (zero? (.-size groups))
      (assoc made :scene scene)
      (let [left (volatile! (transient {})) kept (volatile! (transient {})) touched #js []]
        (reduce-kv (fn [_ id node] (when-not (.has home id) (vswap! left assoc! id node)) nil) nil nodes)
        (.forEach groups (fn [group k] (vswap! left assoc! k (ball-node k group))))
        (reduce-kv (fn [_ k edge] (add-link! kept touched made k edge) nil) nil edges)
        (assoc made :scene {:nodes (patch/stem (persistent! @left)) :edges (patch/stem (persistent! @kept))})))))

(defn- only-came-or-went?
  "Whether all that is in a bundle now and wasn't, or the other way around, is new or gone."
  [^js old ^js new was-nodes nodes]
  (let [other (fn [^js a ^js b there]
                (let [ids (.entries a)]
                  (loop []
                    (let [^js item (.next ids)]
                      (cond
                        (.-done item) true
                        (and (not (identical? (aget (.-value item) 1) (.get b (aget (.-value item) 0))))
                             (contains? there (aget (.-value item) 0))) false
                        :else (recur))))))]
    (and (other new old was-nodes) (other old new nodes))))

(defn- gather-on
  "The same from what was different `before`. nil when it takes doing it all again."
  [{:keys [nodes edges] :as scene} {:keys [up kinds ^js moved]} opened before]
  (let [{was-nodes :nodes was-edges :edges} (:of before)
        ids (patch/changed-keys was-nodes nodes)
        ks  (patch/changed-keys was-edges edges)]
    (when (and moved (< (+ (count ids) (count ks)) 5000))
      (let [claims  (js/Set. (:claims before))
            _       (doseq [id ids] (if (:claim? (get nodes id)) (.add claims id) (.delete claims id)))
            same?   (and (zero? (.-size moved)) (every? #(= (.has claims %) (.has ^js (:claims before) %)) ids))
            quick   (if same?
                      before
                      (when (every? #(= (.has claims %) (.has ^js (:claims before) %)) ids)
                        (let [{old-up :up old-kinds :kinds} (:homes before)]
                          (balls-on! before old-up up old-kinds kinds claims moved))))
            _       (when quick (vreset! (:spent before) true))
            {:keys [^js home ^js groups beside]} (or quick (balls up kinds claims opened))
            made    (assoc (select-keys before [:link :tally]) :home home :groups groups :beside beside :claims claims)]
        (cond
          (and (zero? (.-size groups)) (zero? (.-size ^js (:groups before)))) (assoc made :scene scene)
          (and (= (.-size groups) (.-size ^js (:groups before)))
               (.every (js/Array.from (.keys groups)) #(.has ^js (:groups before) %))
               (or quick (only-came-or-went? (:home before) home was-nodes nodes)))
          (let [{old-nodes :nodes old-edges :edges} (:scene before)
                left (volatile! (transient old-nodes)) kept (volatile! (transient old-edges))
                other-nodes #js [] other-edges #js []]
            (vreset! (:spent before) true)
            (doseq [id ids]
              (let [node (get nodes id)]
                (when (or (contains? old-nodes id) (and node (not (.has home id))))
                  (.push other-nodes id)
                  (if (and node (not (.has home id))) (vswap! left assoc! id node) (vswap! left dissoc! id)))))
            (.forEach groups (fn [group k]
                               (let [node (ball-node k group)]
                                 (when-not (= node (get old-nodes k))
                                   (.push other-nodes k)
                                   (vswap! left assoc! k node)))))
            (doseq [k ks]
              (when (contains? was-edges k) (drop-link! kept other-edges made k))
              (when-let [edge (get edges k)] (add-link! kept other-edges made k edge)))
            (assoc made :scene {:nodes (patch/from (persistent! @left) old-nodes (vec other-nodes))
                                :edges (patch/from (persistent! @kept) old-edges (vec other-edges))})))))))

(defn gather
  "Like `fold`, for an arrangement by place: many of a kind that belong to the same thing, and
  hold little themselves, become one. `before` is used up by this, apart from its :scene: what
  is the same in it isn't copied."
  [scene opened before]
  (let [homes  (layout/belongings scene (:homes before))
        usable (when (and before (= opened (:opened before)) (not @(:spent before))) before)]
    (assoc (or (when usable (gather-on scene homes opened usable))
               (gather-all scene homes opened))
           :homes homes :of scene :opened opened :spent (volatile! false))))

;; --- both --------------------------------------------------------------------

(defn- into-set [^js m ids] (when ids (into #{} (map #(or (.get m %) %)) ids)))

(defn- worst [a b] (if (= :failing (:severity a)) a b))

(defn looks
  "What stands out, in terms of the bundles: one stands out with anything that is in it."
  [{:keys [^js home ^js link]} {:keys [selected matches problems] {:keys [light colors]} :marks :as looks}]
  (if (zero? (.-size home))
    looks
    (let [in (fn [id] (or (.get home id) (.get link id) id))]
      (assoc looks
             :selected (in selected)
             :matches  (into-set home matches)
             :problems (reduce-kv (fn [found id problem]
                                    (if-let [k (.get home id)]
                                      (-> found (dissoc id) (update k #(if % (worst % problem) problem)))
                                      found))
                                  problems problems)
             :marks    {:light  (when light {:nodes (into-set home (:nodes light)) :edges (into-set link (:edges light))})
                        :colors (reduce-kv (fn [found id color]
                                             (let [k (in id)] (if (= k id) found (-> found (dissoc id) (assoc k color)))))
                                           colors colors)}))))

(defn size
  "Of a node that would be `usual` large: a bundle has to show how much is in it."
  [{:keys [bundle]} usual]
  (if bundle (min 45 (* 0.6 usual (js/Math.sqrt (+ 3 bundle)))) usual))
