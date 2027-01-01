(ns akashi.renderer.bundles
  "Many things with a single link, all to the same one, say little each by themselves, and so do
  those with only a little more hanging from them. They become one node, a bundle, until you open it. Only for drawing: nothing else knows of these."
  (:require [akashi.renderer.kinds :as kinds]
            [clojure.string :as str]))

(def ^:private enough "Fewer than this are left as they are." 5)
(def ^:private little "What holds more than this, itself included, is worth seeing by itself." 10)

(defn hopeless?
  "Whether a scene is so large that bundles wouldn't make it small enough to arrange by links.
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
