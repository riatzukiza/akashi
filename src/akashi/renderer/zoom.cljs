(ns akashi.renderer.zoom
  "Where everything on the map of workspaces goes, in pixels. The room there is gets
  divided up completely, so nothing is ever out of view. A workspace is a tree (see
  desktop/tree), and any part of that can be zoomed in on. Whatever is too small to be
  split up is one frame, with one graph for all in it. Pure."
  (:require [akashi.desktop :as desktop]))

(def head "Height of the name of a workspace." 24)
(def ^:private strip "Height of the workspaces beside the one zoomed in on." 72)
(def ^:private gap 6)

(defn- inset [{:keys [x y w h]} n]
  {:x (+ x n) :y (+ y n) :w (max 0 (- w n n)) :h (max 0 (- h n n))})

(defn- split
  "Cuts `rect` into parts next to each other, or below each other, by weight."
  [{:keys [x y w h]} across? weights]
  (let [total  (reduce + weights)
        starts (reductions + 0 weights)]
    (mapv (fn [start weight]
            (let [from (/ start total) size (/ weight total)]
              (if across?
                {:x (+ x (* w from)) :y y :w (* w size) :h h}
                {:x x :y (+ y (* h from)) :w w :h (* h size)})))
          starts weights)))

(defn- weight [workspace] (inc (count (desktop/windows workspace))))

(defn- treemap
  "Halves the room again and again. [workspace rect] in the order they came in."
  [workspaces {:keys [w h] :as rect}]
  (if (next workspaces)
    (let [weights (map weight workspaces)
          half    (/ (reduce + weights) 2)
          n       (->> (range 1 (count workspaces))
                       (apply min-key #(abs (- half (reduce + (take % weights))))))
          parts   (split-at n workspaces)]
      (mapcat treemap parts
              (split rect (> w (* 1.2 h)) (map #(reduce + (map weight %)) parts))))
    (map vector workspaces [rect])))

(defn- part-rects
  "Where the parts of a container go. Of tabs and stacks all are shown: on screen they
  would be behind one another."
  [{:keys [layout shares parts] :as node} {:keys [w h] :as rect}]
  (let [even (map (constantly 1) parts)]
    (case layout
      ("tabbed" "stacked") (split rect (> w (* 1.5 h)) even)
      "over" (if (:tiled? node)
               (let [[above below] (split rect false [3 1])]
                 (cons above (split below true (rest even))))
               (split rect true even))
      (split rect (= "splith" layout)
             (map #(max 4 (or % (/ 100 (count parts)))) (or shares (map :share parts)))))))

;; --- frames ------------------------------------------------------------------

(def ^:private roomy "What a frame needs, or it is better part of a bigger one." {:w 320 :h 230})

(defn- room-for-each?
  "Not when most would be long and thin either: those would stay largely empty."
  [{:keys [layout]} rects]
  (let [thin? (fn [{:keys [w h]}] (< 2.2 (max (/ w h) (/ h w))))]
    (and (every? (fn [{:keys [w h]}] (and (<= (:w roomy) w) (<= (:h roomy) h))) rects)
         (or (= "over" layout) (<= (count (filter thin? rects)) (/ (count rects) 2))))))

(defn- cut
  "{:node :rect}, and with :cuts for its parts if there is room for each of them."
  [{:keys [parts] :as node} rect]
  (let [rects (when (seq parts) (part-rects node rect))]
    (cond-> {:node node :rect rect}
      (and rects (or (= 1 (count parts)) (room-for-each? node rects)))
      (assoc :cuts (mapv cut parts rects)))))

(defn- frames-of [{:keys [cuts] :as c}] (if cuts (mapcat frames-of cuts) [c]))

(defn- area [{{:keys [w h]} :rect}] (* w h))

(defn- smallest-whole
  "The smallest that would become one frame if its parts were put back together."
  [cuts]
  (->> (tree-seq :cuts :cuts {:cuts cuts})
       rest
       (filter (fn [{:keys [cuts]}] (and (next cuts) (not-any? :cuts cuts))))
       (sort-by area)
       first))

(defn- limit
  "Puts parts back together until there are at most `most` frames, if that can be."
  [cuts most]
  (if-let [whole (when (< most (count (mapcat frames-of cuts))) (smallest-whole cuts))]
    (let [id (:id (:node whole))]
      (recur (mapv (fn join [c]
                     (cond (= id (:id (:node c))) (dissoc c :cuts)
                           (:cuts c)              (update c :cuts (partial mapv join))
                           :else                  c))
                   cuts)
             most))
    cuts))

(defn closest
  "`focus`, or what is left of it when the workspace, or that part of it, is gone."
  [workspaces [name id]]
  (when-let [w (and name (desktop/by-name workspaces name))]
    (if (and id (< 1 (count (desktop/path (desktop/tree w) id)))) [name id] [name])))

(defn- step [name path]
  (if (< 1 (count path)) [name (:id (peek path))] [name]))

(defn out
  "One step up the tree."
  [workspaces [name id]]
  (when id
    (let [path (desktop/path (desktop/tree (desktop/by-name workspaces name)) id)]
      (step name (pop path)))))

(defn in
  "One step down the tree, towards what has this `id`. Without one there is nowhere to go."
  [workspaces [chosen from :as focus] name id]
  (if (not= name chosen)
    [name]
    (if-let [path (when id (desktop/path (desktop/tree (desktop/by-name workspaces name)) id))]
      (let [deep (if from (count (take-while #(not= from (:id %)) path)) 0)]
        (step name (vec (take (+ 2 deep) path))))
      focus)))

(defn arrange
  "`focus` is nil for all workspaces, [name] for one, or [name id] for a container or
  window in it. Gives for each workspace its :rect, whether it is :small, and its
  :frames, {:node :rect}, within the part under its name. No more than `most` have
  :graph?, whether they may show one."
  [workspaces [chosen id] {:keys [w h]} most]
  (let [others (remove #(= chosen (:name %)) workspaces)
        rects  (cond
                 (nil? chosen)   (treemap workspaces {:x 0 :y 0 :w w :h h})
                 (empty? others) [[(first workspaces) {:x 0 :y 0 :w w :h h}]]
                 :else
                 (let [low (min strip (/ h 4))]
                   (cons [(desktop/by-name workspaces chosen) {:x 0 :y 0 :w w :h (- h low)}]
                         (map vector others
                              (split {:x 0 :y (- h low) :w w :h low} true (map weight others))))))
        by     (into {} (map (fn [[w rect]] [(:name w) (inset rect (/ gap 2))])) rects)
        inner  (fn [name] (let [{:keys [w h]} (by name)]
                            {:x 0 :y 0 :w (max 0 (- w 8)) :h (max 0 (- h head 5))}))
        small? #(boolean (and chosen (not= chosen (:name %))))
        cuts   (into {} (map (juxt :name identity))
                     (limit (vec (for [{:keys [name] :as w} workspaces :when (not (small? w))
                                       :let [tree (desktop/tree w)]]
                                   (assoc (cut (or (when id (peek (desktop/path tree id))) tree) (inner name))
                                          :name name)))
                            most))
        shown  (into #{} (comp (map (comp :id :node)) (take most))
                     (sort-by (comp - area) (mapcat frames-of (vals cuts))))]
    (for [{:keys [name] :as w} workspaces]
      {:name name :rect (by name) :small? (small? w)
       :frames (for [{:keys [node rect]} (if-let [c (cuts name)]
                                           (frames-of c)
                                           [{:node (desktop/tree w) :rect (inner name)}])]
                 {:node node :rect (inset rect 2)
                  :graph? (boolean (and (cuts name) (shown (:id node))))})})))

(defn mini
  "All below `node` in small, containers around what is in them: [{:node :rect}]. Not
  `node` itself."
  [node {:keys [w h]}]
  (letfn [(boxes [{:keys [parts] :as node} rect]
            (mapcat (fn [{:keys [parts] :as part} rect]
                      (let [rect (inset rect 1)]
                        (cons {:node part :rect rect}
                              (when parts (boxes part (inset rect (if (< 60 (min (:w rect) (:h rect))) 5 2)))))))
                    parts (when (seq parts) (part-rects node rect))))]
    (vec (boxes node {:x 0 :y 0 :w w :h h}))))

(def row "Height of a line in the tree of a window up close." 20)

(defn beside
  "{:text :graph} rects in the frame of a window, either may be missing. `lines` is how
  long the text is, `close?` whether the window is zoomed in on."
  [{:keys [w h]} {:keys [graph? close? folded? lines]}]
  (let [all    {:x 0 :y 0 :w w :h h}
        fits?  (fn [{{:keys [w h]} :graph}] (and (<= 220 w) (<= 200 h)))
        left   (fn [text-w] {:text  (assoc all :w text-w)
                             :graph {:x text-w :y 0 :w (- w text-w) :h h}})
        above  (fn [text-h] {:text  (assoc all :h text-h)
                             :graph {:x 0 :y text-h :w w :h (- h text-h)}})]
    (cond
      (not graph?)            {:text all}
      (and close? folded?)    (if (fits? (above 28)) (above 28) {:text all})
      close?                  (or (->> [(left (max 260 (min 420 (* 0.3 w))))
                                        (above (min (+ 34 (* row (inc lines))) (* 0.5 h)))]
                                       (filter fits?)
                                       (sort-by (fn [{{:keys [w h]} :graph}] (- (min w (* 1.3 h)))))
                                       first)
                                  {:text all})
      (and (<= 700 w) (pos? lines)) (left 240)
      (and (<= 180 w) (<= 130 h)) {:graph all}
      :else                   {:text all})))

(defn tree
  "What runs in a window, each process with what it is connected to and started under it,
  as lines: [{:item :depth :link? :inside n :folded?}]. Leaves out what is inside those
  in `folded`, a set of ids."
  [{:keys [processes links]} folded]
  (let [below (group-by :parent processes)
        ;; what several have to do with goes with the first of them
        near  (group-by (comp first :from) links)
        size  (fn size [id] (reduce + (count (near id)) (map #(inc (size (:id %))) (below id))))]
    (letfn [(under [id depth]
              (concat (for [l (near id)] {:item l :depth depth :link? true})
                      (mapcat (fn [{:keys [id] :as p}]
                                (let [folded? (contains? folded id)]
                                  (cons {:item p :depth depth :inside (size id) :folded? folded?}
                                        (when-not folded? (under id (inc depth))))))
                              (below id))))]
      (vec (under nil 0)))))
