(ns akashi.desktop
  "i3's window tree made simple, the workspaces remembered from it, and the i3 commands
  that bring one back. A remembered workspace and an i3 workspace of the same name are
  one and the same. Pure."
  (:require [clojure.string :as str]
            [malli.core :as m]))

;; --- what is remembered ------------------------------------------------------

(def ^:private Leaf
  [:map {:closed true}
   [:panel {:optional true} :keyword]     ; one of Akashi's own windows
   [:id {:optional true} :string]         ; the very window, for as long as it is open
   [:class {:optional true} :string]      ; what to look for once it is not
   [:instance {:optional true} :string]])

(def ^:private Saved
  [:schema
   {:registry {::node [:or Leaf
                       [:map {:closed true}
                        [:layout [:enum "splith" "splitv" "tabbed" "stacked"]]
                        [:shares [:vector number?]] ; of the room there is, in percent
                        [:parts [:vector {:min 2} [:ref ::node]]]]]}}
   [:map {:closed true}
    [:name [:string {:min 1 :max 60}]]
    [:tiled [:maybe [:ref ::node]]]
    [:floating [:vector Leaf]]]])

(def valid?
  (m/validator [:and [:vector Saved]
                [:fn (fn [saved] (or (empty? saved) (apply distinct? (map :name saved))))]]))

(defn problem
  "Why a workspace can't have this name, or nil."
  [text]
  (cond
    (str/blank? text)                       "A workspace needs a name"
    (< 60 (count text))                     "That name is too long"
    (re-find #"[\u0000-\u001f]" text)       "A name has to fit on one line"
    (str/starts-with? text "__")            "i3 keeps names that start with __ for itself"))

(defn by-name [workspaces text] (some #(when (= text (:name %)) %) workspaces))

(defn put [saved workspace]
  (if (by-name saved (:name workspace))
    (mapv #(if (= (:name workspace) (:name %)) workspace %) saved)
    (conj (vec saved) workspace)))

;; --- reading the tree --------------------------------------------------------

(defn- window [->id {:keys [id window window_properties name focused urgent percent]}]
  (let [{:keys [class instance]} window_properties]
    (cond-> {:con id :xid window :id (->id window) :title (or name "")}
      class    (assoc :class class)
      instance (assoc :instance instance)
      focused  (assoc :focused? true)
      urgent   (assoc :urgent? true)
      percent  (assoc :share (* 100 percent)))))

(defn- tiled
  "Containers around a single thing say nothing, so they are left out."
  [->id {:keys [nodes layout percent] :as node}]
  (if (:window node)
    (window ->id node)
    (let [parts (into [] (keep #(tiled ->id %)) nodes)]
      (case (count parts)
        0 nil
        1 (let [part (first parts)]
            (if percent (assoc part :share (* 100 percent)) (dissoc part :share)))
        (cond-> {:layout (if (#{"splitv" "tabbed" "stacked"} layout) layout "splith") :parts parts
                 :con    (:id node)}
          percent (assoc :share (* 100 percent)))))))

(defn- windows-below [->id node]
  (if (:window node)
    [(window ->id node)]
    (mapcat #(windows-below ->id %) (concat (:nodes node) (:floating_nodes node)))))

(defn- focused? [node]
  (or (:focused node) (some focused? (concat (:nodes node) (:floating_nodes node)))))

(defn workspaces
  "Each workspace in the answer to `get_tree`, with its :tiled windows as nested
  {:layout :parts} and its :floating ones as a list. `->id` names an X window."
  [tree ->id]
  (vec (for [output (:nodes tree) :when (not= "__i3" (:name output))
             content (:nodes output) :when (= "con" (:type content))
             w (:nodes content) :when (= "workspace" (:type w))]
         {:name     (:name w)
          :output   (:name output)
          :visible? (= (:id w) (first (:focus content)))
          :focused? (boolean (focused? w))
          :tiled    (some-> (tiled ->id w) (dissoc :share))
          :floating (mapv #(dissoc % :share) (mapcat #(windows-below ->id %) (:floating_nodes w)))})))

(defn leaves [node]
  (cond (nil? node) nil
        (:parts node) (mapcat leaves (:parts node))
        :else [node]))

(defn windows [workspace] (concat (leaves (:tiled workspace)) (:floating workspace)))

(defn tree
  "A workspace as one tree in which everything has an :id: the workspace itself, the
  containers in it and the windows. Floating windows come after the rest, in a layout
  of their own, \"over\"."
  [{:keys [id name tiled floating]}]
  (letfn [(named [path {:keys [con parts] :as node}]
            (if parts
              (assoc node
                     :id    (str "con:" (or con path)) ; the past has no ids for them
                     :parts (into [] (map-indexed #(named (str path "/" %1) %2)) parts))
              node))]
    (assoc (cond
             (seq floating)  {:layout "over" :tiled? (some? tiled)
                              :parts  (into (if tiled [(named name tiled)] []) floating)}
             (:parts tiled)  (named name tiled)
             :else           {:layout "splith" :parts (if tiled [tiled] [])})
           :id (or id (str "workspace:" name)))))

(defn path
  "From `node` down to the one with this id, both included, or nil."
  [node id]
  (if (= id (:id node))
    [node]
    (some #(some->> (path % id) (cons node) vec) (:parts node))))

(defn windows-of
  "Ids of the windows in whatever has this id."
  [workspaces id]
  (some #(some->> (path (tree %) id) peek leaves (mapv :id)) workspaces))

(defn find-window [workspaces id]
  (some #(when (= id (:id %)) %) (mapcat windows workspaces)))

(defn change-windows
  "`f` applied to every window."
  [workspaces f]
  (letfn [(change [node] (if (:parts node) (update node :parts (partial mapv change)) (f node)))]
    (mapv #(-> % (update :tiled (fn [node] (some-> node change))) (update :floating (partial mapv f)))
          workspaces)))

;; --- remembering -------------------------------------------------------------

(defn- remember-window [{:keys [panel] :as w}]
  (if panel {:panel panel} (select-keys w [:id :class :instance])))

(defn- remember-node [{:keys [layout parts] :as node}]
  (if parts
    {:layout layout
     :shares (mapv #(:share % (/ 100 (count parts))) parts)
     :parts  (mapv remember-node parts)}
    (remember-window node)))

(defn remember
  "What to keep of a workspace. Titles are left out: they say what you were reading."
  [{:keys [name tiled floating]}]
  {:name name :tiled (some-> tiled remember-node) :floating (mapv remember-window floating)})

(defn of-panels
  "Without i3: which panels are open, and nothing about where."
  [name panels]
  (let [parts (mapv #(hash-map :panel %) (sort panels))]
    {:name name :floating []
     :tiled (if (< 1 (count parts))
              {:layout "splith" :parts parts :shares (vec (repeat (count parts) (/ 100 (count parts))))}
              (first parts))}))

(defn panels [workspace] (into #{} (keep :panel) (windows workspace)))

(defn- shape [node]
  (if (:parts node) (into [(:layout node)] (map shape) (:parts node)) (or (:panel node) (:id node))))

(defn same?
  "Whether a workspace is still as remembered, apart from sizes."
  [live saved]
  (let [f (juxt (comp shape :tiled) (comp set (partial map shape) :floating))]
    (= (f (remember live)) (f saved))))

(defn- sizes-differ? [a b]
  (and (:parts a) (:parts b)
       (or (and (#{"splith" "splitv"} (:layout a)) ; tabs all have the same room
                ;; i3 sets sizes in whole percents, so a little off is as remembered
                (some #(<= 2 (abs %)) (map - (:shares a) (:shares b))))
           (some true? (map sizes-differ? (:parts a) (:parts b))))))

(defn resized?
  "Whether a workspace is as remembered but for its sizes."
  [live saved]
  (boolean (and (same? live saved) (sizes-differ? (:tiled (remember live)) (:tiled saved)))))

;; --- bringing back -----------------------------------------------------------

(defn claim
  "Which open window is meant by each one remembered in `saved`, as {leaf-index window}.
  A window that is gone is replaced by another of the same program, but not by one that
  `others`, the other remembered workspaces, hold."
  [live saved others]
  (let [open   (mapcat (fn [w] (map #(assoc % :on (:name w)) (windows w))) live)
        wanted (map-indexed vector (windows saved))
        exact  (into {} (keep (fn [[i {:keys [panel id]}]]
                                (when-let [w (some #(when (if panel (= panel (:panel %)) (and id (= id (:id %)))) %)
                                                   open)]
                                  [i w])))
                     wanted)
        taken  (into #{} (keep :id) (concat (vals exact) (mapcat windows others)))]
    (first
     (reduce (fn [[found taken] [i {:keys [panel class instance]}]]
               (let [w (when-not (or panel (nil? class) (found i))
                         (->> open
                              (filter #(and (nil? (:panel %)) (not (taken (:id %)))
                                            (= [class instance] [(:class %) (:instance %)])))
                              (sort-by #(not= (:name saved) (:on %))) ; one already there first
                              first))]
                 (if w [(assoc found i w) (conj taken (:id w))] [found taken])))
             [exact taken] wanted))))

(defn- fill
  "The remembered tree with con ids for windows. What is not open is left out, and the
  others share its room. Returns [node leaves-seen]."
  [node n cons]
  (if-not (:parts node)
    [(cons n) (inc n)]
    (let [[parts n] (reduce (fn [[parts n] [part share]]
                              (let [[filled n] (fill part n cons)]
                                [(cond-> parts filled (conj [filled share])) n]))
                            [[] n] (map vector (:parts node) (:shares node)))
          total     (reduce + (map second parts))]
      [(case (count parts)
         0 nil
         1 (ffirst parts)
         {:layout (:layout node)
          :shares (mapv #(/ (* 100 (second %)) total) parts)
          :parts  (mapv first parts)})
       n])))

(defn outline
  "The layout of a workspace for the graph: containers with the ids of the windows in
  them that `keep?` accepts. Sizes are rough, as each change is an event."
  [{:keys [tiled]} keep?]
  (letfn [(rough [node]
            (if (:parts node)
              (-> node
                  (update :shares (partial mapv #(max 5 (* 5 (Math/round (double (/ % 5)))))))
                  (update :parts (partial mapv rough)))
              node))]
    (when tiled
      (some-> (fill (remember-node tiled) 0 (mapv #(when (keep? (:id %)) (:id %)) (leaves tiled)))
              first rough))))

(defn recalled
  "A remembered workspace like one that is open, to be drawn."
  [{:keys [tiled floating] :as saved}]
  (let [n    (volatile! 0)
        leaf (fn [{:keys [panel class]}]
               (cond-> {:id    (str "remembered:" (vswap! n inc))
                        :title (if panel (str "Akashi: " (str/capitalize (name panel))) (or class "A window"))}
                 panel (assoc :panel panel)
                 class (assoc :class class)))
        tree (fn tree [node] (if (:parts node) (update node :parts (partial mapv tree)) (leaf node)))]
    (assoc saved :tiled (some-> tiled tree) :floating (mapv leaf floating))))

(defn without-panel
  "For when a graph is closed: the next one may get its id."
  [saved panel]
  (let [keep? #(not= panel (:panel %))]
    (if (every? keep? (windows saved))
      saved
      (-> saved
          (update :tiled #(when % (first (fill % 0 (mapv (fn [leaf] (when (keep? leaf) leaf)) (leaves %))))))
          (update :floating (partial filterv keep?))))))

(defn quoted [text] (str "\"" (str/replace text #"[\\\"]" "\\$&") "\""))

(defn on [con & command] (str "[con_id=" con "] " (str/join " " command)))
(defn show [name] (str "workspace --no-auto-back-and-forth " (quoted name)))
(defn move [con name] (on con "move --no-auto-back-and-forth container to workspace" (quoted name)))
(defn rename [from to] (str "rename workspace " (quoted from) " to " (quoted to)))

(defn- head [node] (if (map? node) (recur (first (:parts node))) node))
(defn- depth [node] (if (map? node) (inc (depth (first (:parts node)))) 0))

(defn- build
  "Splits the first window of `node`, which is in place, and puts the first of every
  other part beside it. Each then stands for its part and is split in turn."
  [{:keys [layout parts]}]
  (let [heads (map head parts)]
    (concat
     [(on (first heads) "split" (if (= "splitv" layout) "vertical" "horizontal"))]
     (mapcat (fn [[a b]] [(on a "mark --add _akashi")
                          (on b "move container to mark _akashi")
                          (on a "unmark _akashi")])
             (partition 2 1 heads))
     (case layout
       "tabbed"  [(on (first heads) "layout tabbed")]
       "stacked" [(on (first heads) "layout stacking")]
       nil)
     (mapcat build (filter map? parts)))))

(defn- sizes
  "A part with parts of its own can only be reached from a window in it."
  [{:keys [layout shares parts]}]
  (concat
   (when-let [side (case layout "splith" "width" "splitv" "height" nil)]
     ;; setting one takes evenly from the rest, so with three or more it takes a few rounds
     (for [_ (range (if (= 2 (count parts)) 1 5))
           [part share] (map vector parts shares)
           command (concat [(on (head part) "focus")]
                           (repeat (depth part) "focus parent")
                           [(str "resize set " side " " (Math/round (double share)) " ppt")])]
       command))
   (mapcat sizes (filter map? parts))))

(def ^:private aside "akashi: arranging")

(defn arrange
  "Commands that put windows on the workspace `name` like `tree`, whose leaves are con
  ids. In two lots: i3 only resizes what it has drawn, which it does after each lot."
  [name tree floating]
  (let [cons (when tree (remove map? (tree-seq map? :parts tree)))]
    [(concat
      ;; off the workspace first, so nothing is left of how they were split before
      (mapcat (fn [con] [(on con "fullscreen disable") (on con "floating disable") (move con aside)]) cons)
      [(show name)]
      (when tree [(move (head tree) name)])
      (when (map? tree) (build tree))
      (mapcat (fn [con] [(move con name) (on con "floating enable")]) floating)
      [(show name)])
     (when (map? tree) (concat (sizes tree) [(on (head tree) "focus")]))]))

(defn gather
  "Lots of commands that bring back a remembered workspace with whatever of it is open."
  [live saved others]
  (let [cons     (update-vals (claim live saved others) :con)
        [tree n] (if (:tiled saved) (fill (:tiled saved) 0 cons) [nil 0])]
    (arrange (:name saved) tree (keep cons (range n (+ n (count (:floating saved))))))))
