(ns akashi.renderer.zoom
  "Where everything on the map of workspaces goes, in pixels. The room there is gets
  divided up completely, so nothing is ever out of view. Zooming in gives one workspace,
  or one window, more of it. Pure."
  (:require [akashi.desktop :as desktop]))

(def head "Height of the name of a workspace." 24)
(def ^:private strip "Height of the workspaces beside the one zoomed in on." 72)
(def ^:private gap 6)
(def ^:private lines "Heights a line in a window may have, the biggest that fits first." [32 28 25 22 20 18])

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

(defn- shares [{:keys [shares parts]}]
  (map #(max 4 (or % (/ 100 (count parts)))) (or shares (map :share parts))))

(defn- place
  "[[window rect] ...] and the frames around tabs and stacks, of which all windows are
  shown: on screen they would be behind one another."
  [{:keys [layout parts] :as node} rect]
  (cond
    (nil? node)  nil
    (nil? parts) [{:window node :rect (inset rect 2)}]
    :else
    (let [behind? (#{"tabbed" "stacked"} layout)
          room    (if behind? (inset rect (if (< (:h rect) 60) 1 4)) rect)]
      (cond->> (mapcat place parts
                       (if behind?
                         (split room (> (:w room) (* 1.5 (:h room))) (map (constantly 1) parts))
                         (split room (= "splith" layout) (shares node))))
        behind? (cons {:frame layout :rect (inset rect 2)})))))

(defn- windows-in [{:keys [tiled floating]} {:keys [w h]}]
  (let [room  {:x 0 :y 0 :w w :h h}
        [above below] (if (and tiled (seq floating)) (split room false [3 1]) [room room])]
    (concat (place tiled above)
            (when (seq floating)
              (map #(assoc % :floating? true)
                   (mapcat (fn [w rect] (place w rect)) floating
                           (split below true (map (constantly 1) floating))))))))

(defn- magnify
  "So that the window `id` takes up all of the workspace, and the others move out of it."
  [placed id {:keys [w h]}]
  (if-let [{:keys [rect]} (some #(when (= id (:id (:window %))) %) placed)]
    (let [sx (/ w (max 1 (:w rect))) sy (/ h (max 1 (:h rect)))]
      (map (fn [p]
             (-> p
                 (update :rect (fn [r] {:x (* sx (- (:x r) (:x rect))) :y (* sy (- (:y r) (:y rect)))
                                        :w (* sx (:w r)) :h (* sy (:h r))}))
                 (assoc :away? (not= id (:id (:window p))))))
           placed))
    placed))

(defn closest
  "`focus`, or what is left of it when the window or workspace is gone."
  [workspaces [name id]]
  (when-let [w (and name (desktop/by-name workspaces name))]
    (if (and id (some #(= id (:id %)) (desktop/windows w))) [name id] [name])))

(defn arrange
  "`focus` is nil for all workspaces, [name] for one, or [name window-id]. Gives for each
  workspace its :rect, whether it is :small, and its :placed windows and frames, whose
  rects are within the part under its name."
  [workspaces [chosen id] {:keys [w h]}]
  (let [room   {:x 0 :y 0 :w w :h h}
        others (remove #(= chosen (:name %)) workspaces)
        rects  (cond
                 (nil? chosen)     (treemap workspaces room)
                 (empty? others) [[(first workspaces) room]]
                 :else
                 (let [low (min strip (/ h 4))]
                   (cons [(desktop/by-name workspaces chosen) {:x 0 :y 0 :w w :h (- h low)}]
                         (map vector others
                              (split {:x 0 :y (- h low) :w w :h low} true (map weight others))))))
        by     (into {} (map (fn [[w rect]] [(:name w) (inset rect (/ gap 2))])) rects)]
    (for [{:keys [name] :as workspace} workspaces
          :let [rect  (by name)
                inner {:w (max 0 (- (:w rect) 8)) :h (max 0 (- (:h rect) head 5))}
                small? (boolean (and chosen (not= chosen name)))]]
      {:name name :rect rect :small? small?
       :placed (cond-> (windows-in workspace inner)
                 (and id (not small?)) (magnify id inner))})))

(defn- share-out
  "[processes links more] to show in `room` places. Neither crowds out the other, and the
  last place says how many are left."
  [room processes links]
  (if (<= (+ processes links) room)
    [processes links 0]
    (let [room (max 0 (dec room))
          l    (min links (max (js/Math.floor (/ room 2)) (- room processes)))
          p    (min processes (- room l))]
      [p l (- (+ processes links) p l)])))

(defn fit
  "How to show a window's processes and links under its title: :cols columns of :rows
  lines, each :line high, as big as they can be. :more is how many there is no room for."
  [{:keys [w h]} processes links]
  (let [grid (fn [line]
               {:line line
                :rows (max 0 (js/Math.floor (/ (- h 12 line) line)))
                :cols (max 1 (js/Math.floor (/ w (* 9 line))))})
        all  (+ processes links)
        {:keys [rows cols] :as best} (or (some #(let [{:keys [rows cols] :as g} (grid %)]
                                                  ;; one column reads best, more only when it has to be
                                                  (when (and (<= all (* rows cols)) (or (= 1 cols) (<= 90 (/ w cols)))) g))
                                               (if (< w 110) (take-last 2 lines) lines))
                                         (grid (peek lines)))
        [p l more] (share-out (* rows cols) processes links)]
    (assoc best :processes p :links l :more more)))

(defn diagram
  "What runs in a window as a tree, with what each process is connected to beside it:
  {:line :nodes [{:item :link? :x :y :w}] :edges [{:from [x y] :to [x y] :link?}] :more}."
  [{:keys [w h]} {:keys [processes links]}]
  (let [most   (max 1 (count processes) (count links))
        line   (max 22 (min 46 (js/Math.floor (/ h most))))
        rows   (max 1 (js/Math.floor (/ h line)))
        kept   #(if (< rows (count %)) (take (dec rows) %) %) ; the last row says how many more
        ps     (kept processes)
        ls     (kept links)
        used   (* line (min rows most))
        top    (/ (- h used) 2)
        left   (if (seq ls) (* 0.6 w) w)
        right  (* 0.7 w)
        indent (min (* 0.7 line) (/ left 12))
        box    (- line 6)
        nodes  (map-indexed (fn [i {:keys [depth] :as p}]
                              (let [x (* indent (min 8 depth))]
                                {:item p :x x :y (+ top (* i line)) :w (- left x) :h box}))
                            ps)
        by     (into {} (map (juxt (comp :id :item) identity)) nodes)
        mid    #(+ (:y %) (/ box 2))
        ;; next to where they come from, as far as that leaves no crossings
        row    (zipmap (map :id ps) (range))
        ls     (sort-by (fn [{:keys [from]}] (apply min 1000 (keep row from))) ls)
        step   (/ used (max 1 (count ls)))
        beside (map-indexed (fn [i l] {:item l :link? true :x right :w (- w right) :h box
                                       :y (+ top (* i step) (/ (- step line) 2))})
                            ls)]
    {:line  line
     :nodes (vec (concat nodes beside))
     :edges (vec (concat
                  (for [n nodes :let [parent (by (:parent (:item n)))] :when parent]
                    {:from [(+ (:x parent) (/ indent 2)) (+ (:y parent) box)] :to [(:x n) (mid n)]})
                  (for [n beside, id (:from (:item n)) :let [p (by id)] :when p]
                    {:link? true :from [left (mid p)] :to [right (mid n)]})))
     :more  (- (+ (count processes) (count links)) (count ps) (count ls))
     :end   {:x (if (< rows (count processes)) 0 right) :y (+ top (* line (dec rows)))}}))
