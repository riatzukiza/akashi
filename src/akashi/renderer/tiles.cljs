(ns akashi.renderer.tiles
  "A map to zoom in on, of things that are split up like i3's workspaces: those, and the
  frames of Emacs. It always fits, see zoom.cljs. What differs is in `looks`: :contents of
  what the graph knows, :selected, :commands, :facts of a window in a line, :nothing to say
  when there are none, or a function of the window that gives that, :noun, :source, the panel
  the map is in, :status of a workspace, and if things can be moved :drag,
  what a window is dragged as, and :drop! for what was dropped where."
  (:require [akashi.desktop :as desktop]
            [akashi.graphs :as graphs]
            [akashi.renderer.graph :as graph]
            [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.remote :refer [dispatch!]]
            [akashi.renderer.zoom :as zoom]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn tool [k label attrs]
  [:button.tool (merge {:aria-label label :title label} attrs) [icon k]])

;; --- the map: windows --------------------------------------------------------

(defn- said
  "One process, or one thing on the graph, in a line."
  [{:keys [kind label note] n :count}]
  [:<>
   [icon kind (get-in kinds/style [kind :color])]
   [:span.row-text label
    (when (and n (< 1 n)) [:span.count " ×" n])
    (when (seq note) [:span.count " " note])]])

(defn- arguments
  "A command line without the program, when that is what the process is called anyway."
  [label command]
  (when command
    (let [[program more] (str/split command #"\s+" 2)]
      (if (= label (last (str/split program #"/"))) more command))))

(defonce ^:private folded (r/atom #{})) ; ids of the processes whose insides are put away
(defonce ^:private tree-away? (r/atom false))

(defn- toggle [s x] (if (contains? s x) (disj s x) (conj s x)))

(defn- branch
  "A line of the tree. Click it to select that on the graph."
  [{:keys [depth link? inside folded?] {:keys [id rel label note] :as item} :item} selected shared source]
  [:div.branch {:style {:padding-left (* 14 (min 10 depth))}}
   (if (and inside (pos? inside))
     [:button.quiet.fold {:aria-expanded (not folded?) :aria-label (str "What is in " label)
                          :on-click      #(swap! folded toggle id)}
      (if folded? "▸" "▾")]
     [:span.fold])
   [:button.row {:class    [(when link? "link") (when (= id selected) "selected")]
                 :title    (str (when link? (str rel ": ")) label (when (seq note) (str "\n" note))
                                (when (and (not link?) (pos? shared)) (str "\nShared with " shared " more windows")))
                 :on-click #(dispatch! [:resource/select id source])}
    [said (if link? item (assoc item :kind :process))]
    (when folded? [:span.count (str "+" inside)])]])

(defn- close-up
  "What is in a window as a tree: what runs in it, and under each process what on the
  graph that has to do with."
  [{:keys [h]} {:keys [processes links shared] :as contents} selected commands foldable? nothing source]
  (let [away? (and foldable? @tree-away?)
        lines (when-not away?
                (zoom/tree (update contents :processes
                                   (partial map #(assoc % :note (arguments (:label %) (get commands (:id %))))))
                           @folded))
        room  (max 0 (js/Math.floor (/ (- h 36) zoom/row)))
        kept  (if (< room (count lines)) (max 0 (dec room)) (count lines))]
    [:div.close-up
     (if (and (empty? processes) (empty? links))
       [:p.muted nothing]
       [:<>
        [(if foldable? :button.quiet.tree-head :p.muted.tree-head)
         (when foldable? {:aria-expanded (not away?) :on-click #(swap! tree-away? not)})
         (str (when foldable? (if away? "▸ " "▾ "))
              (when (seq processes) (str (count processes) (if (= 1 (count processes)) " process, " " processes, ")))
              (count links) (if (= 1 (count links)) " connection" " connections"))]
        (for [{:keys [item] :as line} (take kept lines)]
          ^{:key (:id item)} [branch line selected shared source])
        (when (< kept (count lines))
          [:p.count.tree-head (str "+" (- (count lines) kept) " more")])])]))

;; --- the map: frames ---------------------------------------------------------

(defn describe [{:keys [title layout parts] :as node}]
  (let [n (count (desktop/leaves node))]
    (cond
      (nil? parts) title
      (= 1 n)      (:title (first (desktop/leaves node)))
      :else (str n " windows"
                 (case layout
                   "splith"  " side by side"
                   "splitv"  " below each other"
                   "tabbed"  " in tabs"
                   "stacked" " in a stack"
                   "")))))

(defn- touches?
  "Whether what is selected has to do with a window in `node`."
  [node {:keys [contents selected]}]
  (and selected
       (some (fn [{:keys [id buffer]}]
               (let [{:keys [processes links]} (get contents (or buffer id))]
                 (or (= selected (or buffer id)) (some #(= selected (:id %)) processes) (some #(= selected (:id %)) links))))
             (desktop/leaves node))))

(defn- looks-of [{:keys [panel urgent? focused? modified?] :as node} looks]
  [(when panel "ours") (when urgent? "urgent") (when focused? "focused") (when modified? "unsaved") (when (touches? node looks) "touched")])

(defn- handle
  "To zoom in on something by, and to drag it by if that can be."
  [{:keys [id parts class] :as node} {:keys [drag go-to!]}]
  (cond-> {:on-click   (fn [e] (.stopPropagation e) (go-to! id))
           :data-node  id
           :title      (str (describe node) (when (and class (not= class (:title node))) (str "\n" class))
                         (when (:modified? node) "\nUnsaved changes"))
           :aria-label (str "Look at " (describe node))}
    (and drag (not parts)) (assoc :draggable true
                                  :on-drag-start #(.setData (.-dataTransfer %) "text/plain" (drag node)))))

(defn- mini
  "The layout of what is below `node`, in small. Each window and container is a button
  that zooms in on it."
  [node size {:keys [here] :as looks}]
  (into [:div.mini {:style {:width (:w size) :height (:h size)}}]
        (for [{:keys [node] {:keys [x y w h]} :rect} (zoom/mini node size)]
          ^{:key (:id node)}
          [:button.box (merge (handle node looks)
                              {:class (conj (looks-of node looks) (:layout node)
                                            (when (= here (:id node)) "here"))
                               :aria-current (when (= here (:id node)) true)
                               :style {:left x :top y :width w :height h}})
           (when (and (nil? (:parts node)) (< 24 w) (< 13 h)) (:title node))])))

(defn- corner
  "How big the mini view in the corner of a graph is. It stays clear of the bar above and
  the buttons below, and is always there: it is the way to the windows."
  [{:keys [w h]}]
  (let [width (max 110 (min 260 (* 0.28 w) (* 0.7 h)))]
    {:w width :h (max 30 (min (* 0.6 width) (- h 92)))}))

(defn- frame
  "Part of a workspace: a window, or a container with too little room for each of its
  windows, which then share one graph."
  [{:keys [node rect graph?]} parent {:keys [contents selected commands focus small? facts nothing source] :as looks}]
  (let [{:keys [id parts]} node
        {:keys [x y w h]} rect
        known  (fn [{:keys [id buffer]}] (get contents (or buffer id)))
        about  (known node)
        facts  (when (and facts (not parts)) (facts node))
        top    (if facts zoom/row 0)
        close? (= id (second focus))
        known? (some known (desktop/leaves node))
        {:keys [text graph]}
        (if parts
          {(if (and graph? known? (<= 180 w) (<= 130 h)) :graph :text) {:x 0 :y 0 :w w :h h}}
          (zoom/beside rect {:graph? (and graph? known?) :close? close? :folded? @tree-away?
                             :lines  (+ (count (:processes about)) (count (:links about)) (if facts 1 0))}))
        title  [(if close? :span.frame-title :button.link.frame-title)
                (cond-> (handle node looks) close? (dissoc :on-click :aria-label :data-node))
                (describe node)]
        at     (fn [{:keys [x y w h]}] {:left x :top y :width w :height h})
        ;; of a window that says nothing, so it shows where that is among the others
        [of here] (if parts [node nil] [parent id])]
    [:div.tile {:data-node id :class (looks-of node looks) :style (at {:x x :y y :w w :h h})}
     (when text
       [:div.tile-part {:key "text" :style (at text)}
        (cond
          (or small? parts (< h 60)) [mini (if parts node {:id "alone" :layout "splith" :parts [node]})
                                      {:w (- w 2) :h (- h 2)} looks]
          :else [:<>
                 (when-not graph [:div.bar title])
                 (when facts [:p.count.tree-head.facts {:title facts} facts])
                 [close-up (update text :h - top (if graph 0 34)) about selected
                  (when close? commands) (boolean (and close? graph)) (if (fn? nothing) (nothing node) nothing) source]])])
     (when graph
       [:div.tile-part.tile-graph {:key "graph" :style (at graph)}
        [graph/about id {:title title
                         :source source
                         :many? (some? parts)
                         :over  (when (next (:parts of))
                                  [mini of (corner graph) (assoc looks :here here)])}]])]))

(defn- under
  "What the pointer is on: [workspace id], the latter may be missing."
  [^js e]
  (when-let [^js w (.closest (.-target e) "[data-workspace]")]
    (let [^js node (.closest (.-target e) "[data-node]")]
      [(.. w -dataset -workspace) (some-> node .-dataset .-node)])))

;; --- the map: workspaces, or whatever is laid out like them -----------------------------------------------------

(defn- workspace [_ _ _]
  (let [over? (r/atom false)]
    (fn [{:keys [name live? focused? visible?] :as w} {:keys [rect small? frames]} {:keys [zoom! drop! status noun] :as looks}]
      (let [{:keys [x y h] width :w} rect
            tree  (desktop/tree w)
            here  #(zoom! [name])
            looks (assoc looks :small? small?
                         :go-to! #(zoom! (if (= % (:id tree)) [name] [name %])))]
        [:section.workspace
         (cond->
          {:data-workspace name
           :class      [(when focused? "current") (when visible? "visible") (when-not live? "closed")
                        (when @over? "over")]
           :style      {:left x :top y :width width :height h}
           :aria-label (str noun name)}
           (and live? drop!)
           (assoc :on-drag-over  (fn [e] (.preventDefault e) (reset! over? true))
                  :on-drag-leave #(reset! over? false)
                  :on-drop       (fn [e]
                                   (.preventDefault e)
                                   (reset! over? false)
                                   (drop! (.getData (.-dataTransfer e) "text/plain") (under e)))))
         [:header
          [:button.link.grow {:on-click here :title (str "Look at " name)} name]
          (when (< 130 width) (status w))]
         (into [:div.screen]
               (map (fn [{:keys [node] :as f}]
                      ^{:key (:id node)} [frame f (peek (pop (into [nil] (desktop/path tree (:id node))))) looks]))
               frames)]))))

(defn crumbs
  "From all workspaces down to where you are, each a step back to there."
  [root name path zoom!]
  (let [step (fn [label focus last?]
               (if last?
                 [:h1 {:title label} label]
                 [:button.link {:title label :on-click #(zoom! focus)} label]))]
    [:nav.crumbs {:aria-label "Zoom"}
     [step root nil (nil? name)]
     (when name
       (for [[i {:keys [id] :as node}] (map-indexed vector path)]
         ^{:key id}
         [:<> [:span.count "›"]
          [step (if (zero? i) name (describe node)) (if (zero? i) [name] [name id]) (= i (dec (count path)))]]))]))

(defn measured
  "A ref that keeps the size of its element in `size`."
  [size]
  (let [watch (js/ResizeObserver.
               (fn [entries]
                 (let [^js box (.-contentRect (last entries))]
                   (reset! size {:w (.-width box) :h (.-height box)}))))]
    (fn [el] (if el (.observe watch el) (.disconnect watch)))))

;; --- the map -----------------------------------------------------------------

(defn stage
  "The map of `all`, zoomed in on `focus` as far as that exists. `wanted` is the atom that
  says where to be, [name id]. The wheel and Escape change it."
  [{:keys [wanted]}]
  (r/with-let [size   (r/atom nil)
               ref    (measured size)
               turned (atom 0)
               known  (atom nil) ; what there is, for between renders
               out!   #(swap! wanted (fn [focus] (zoom/out @known (zoom/closest @known focus))))
               wheel! (fn [^js e]
                        ;; one step per turn: a touchpad sends dozens of these
                        (let [now (js/performance.now)]
                          (when (and (not (.closest (.-target e) ".canvas, .drawer")) ; those do that themselves
                                     (< 350 (- now @turned)) (< 3 (js/Math.abs (.-deltaY e))))
                            (reset! turned now)
                            (if (pos? (.-deltaY e))
                              (out!)
                              (when-let [[name id] (under e)]
                                (reset! wanted (zoom/in @known (zoom/closest @known @wanted) name id)))))))
               key!   (fn [^js e]
                        (when (and (= "Escape" (.-key e)) (not (.closest (.-target e) "form, .drawer, input"))) (out!)))
               _      (js/window.addEventListener "keydown" key!)]
    (fn [{:keys [all focus looks empty]}]
      (reset! known all)
      [:div.stage-map {:ref ref :on-wheel wheel!}
       (if (empty? all)
         [:p.muted empty]
         (when @size
           (for [[w place] (map vector all (zoom/arrange all focus @size graphs/most))]
             ^{:key (:name w)} [workspace w place (assoc looks :focus focus :zoom! #(reset! wanted %))])))])
    (finally (js/window.removeEventListener "keydown" key!))))
