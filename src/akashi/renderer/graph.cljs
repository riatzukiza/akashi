(ns akashi.renderer.graph
  "Keeps a graphology graph for each graph view in step with its :scene and lets sigma
  draw it. Positions live only here: they are presentation, not knowledge."
  (:require ["graphology" :refer [MultiDirectedGraph]]
            ["sigma" :default Sigma]
            ["sigma/rendering" :refer [extremityArrow]]
            [akashi.graphs :as graphs]
            [akashi.renderer.controls :as controls]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.layout :as layout]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [clojure.string :as str]
            [reagent.core :as r]))

(def ^:private faded "#2a313b")
(def ^:private edge-color "#38424f")
(def ^:private crossing-color
  "Links between areas. They are long and many, so they wait in the background
  until you select one of their ends."
  "#1c222b")
(def ^:private user-edge-color "#cfc6ae")
(def ^:private claim-color "Of links to what nobody verified yet." "#a37c35")
(def ^:private hollow "The background, for what is only a claim: just its ring shows." "#12161c")

(def ^:private styles
  #js {:nodes #js {:x               #js {:attribute "x"}
                   :y               #js {:attribute "y"}
                   :size            #js {:attribute "size" :defaultValue 5}
                   :color           #js {:attribute "color" :defaultValue "#888"}
                   :label           #js {:attribute "label"}
                   :labelColor      "#dfe4ea"
                   :labelSize       12
                   :labelFont       "system-ui, sans-serif"
                   :zIndex          #js {:attribute "z" :defaultValue 0}
                   :cursor          "pointer"
                   ;; a ring around whatever has a problem
                   :backdropVisibility  #js {:attribute "ring" :defaultValue "hidden"}
                   :backdropColor       #js {:attribute "ringColor" :defaultValue "#000"}
                   :backdropArea        "node"
                   :backdropPadding     1.5
                   :backdropShadowBlur  0
                   :backdropShadowColor "rgba(0,0,0,0)"
                   :labelVisibility #js {:whenState "isHovered"
                                         :then "visible"
                                         :else #js {:attribute "labels" :defaultValue "auto"}}}
       :edges #js {:size  #js {:attribute "size" :defaultValue 1}
                   :color #js {:attribute "color" :defaultValue edge-color}
                   :head  #js {:attribute "head" :defaultValue "none"}
                   :visibility #js {:attribute "visibility" :defaultValue "visible"}}})

(def ^:private on-demand
  "Relations only drawn while one of their ends is selected or found: a few people
  wrote thousands of comments, all over the map, and a category has hundreds of members."
  #{"written by" "is a" "is about" "found by"})

(def ^:private directed
  "Relations drawn with an arrow, because which way they point is the point."
  #{"depends on" "develops with" "requires" "uses macros from" "follows"})

(defn- emphasis
  "Which nodes stay lit: `matches` (a set of ids), else what the rules spotlight and
  the selection with its neighbours. nil when nothing is to stand out."
  [{:keys [edges]} selected matches light]
  (if matches
    matches
    (when (or selected light)
      (into (if selected (conj (:nodes light #{}) selected) (:nodes light))
            (mapcat (fn [[k {:keys [from to]}]]
                      (when (or (contains? (:edges light) k)
                                (and selected (or (= from selected) (= to selected))))
                        [from to])))
            edges))))

(defn- short-label
  "Both ends, because generated names tend to differ only at the end."
  [s]
  (if (> (count s) 28)
    (str (subs s 0 15) "…" (subs s (- (count s) 12)))
    s))

(defn- node-size
  "What you are looking for has to show from afar, so it gets a share of the whole
  map's `span` at least."
  [size span selected? lit? failing?]
  (cond
    selected? (max (* 1.6 size) (* 0.009 span))
    failing?  (max (* 1.3 size) (* 0.005 span))
    lit?      (max size (* 0.004 span))
    :else     size))

(defn- muted
  "Most of the way to the background, but still recognizably the same color."
  [color]
  (let [parts (fn [hex] (map #(js/parseInt (subs hex % (+ 2 %)) 16) [1 3 5]))]
    (str "rgb(" (str/join "," (map #(js/Math.round (+ (* 0.35 %1) (* 0.65 %2)))
                                   (parts color) (parts "#12161d"))) ")")))

(def ^:private few "Up to this many colored nodes are enlarged to be seen from afar." 200)

(defn- node-attrs [{:keys [id kind label state settled? claim?]} size span selected lit severity colors]
  (let [{:keys [color]} (kinds/style kind)
        painted  (get colors id)
        failing? (= :failing severity)
        on? (or (nil? lit) (contains? lit id))]
    #js {:label  (if (= id selected) label (short-label label))
         :size   (node-size size span (= id selected)
                             (or (and lit (contains? lit id)) (and painted (< (count colors) few)))
                             failing?)
         :ring      (if (and on? (or severity claim?)) "visible" "hidden")
         :ringColor (kinds/problem-color severity (if claim? (or painted color) "#000"))
         :color  (cond (not on?) faded claim? hollow painted painted (= :gone state) "#6b7280"
                       ;; full color again once you ask for it
                       (and settled? (nil? lit)) (muted color) :else color)
         :z      (cond (and on? painted) 2 on? 1 :else 0)
         :labels (cond (or (= id selected)
                             (and on? (or failing? (= :missing kind)))) "visible" on? "auto" :else "hidden")}))

(defn- edge-attrs
  "`light` is what the rules spotlight, unless a search is on."
  [k {:keys [from to rel origin]} parents claim? selected lit light colors]
  (let [user? (= :user origin)
        painted (get colors k)
        ends  (if light (:nodes light) lit)
        home? (or (= to (parents from)) (= from (parents to))
                  ;; the course of a conversation, which stays within one area
                  (= "follows" rel))
        on?   (or (nil? lit)
                  (contains? (:edges light) k)
                  (and selected (or (= from selected) (= to selected)))
                  (when (or light (nil? selected))
                    (if (on-demand rel)
                      (or (contains? ends from) (contains? ends to))
                      (and (contains? ends from) (contains? ends to)))))]
    #js {:size  (cond (or user? painted) 0.5 claim? 0.3 :else 0.15)
         :visibility (if (and (on-demand rel) (not (and on? (or lit painted)))) "hidden" "visible")
         :head  (if (directed rel) "arrow" "none")
         :color (cond (not on?) "#1d232b" painted painted user? user-edge-color claim? claim-color
                      (and lit on?) "#7b8796"
                      home? edge-color :else crossing-color)}))

(defn- sync!
  "Applies the difference, except for moves: returns [id x y] for each node that
  should now be elsewhere. One you dragged stays until its place changes."
  [^js graph {:keys [nodes edges] :as scene} {:keys [places parents span]} old-places
   {:keys [selected matches problems] {:keys [light colors]} :marks}]
  (let [lit   (emphasis scene selected matches light)
        light (when-not matches light)
        moves (volatile! [])]
    (doseq [k (.edges graph) :when (not (contains? edges k))] (.dropEdge graph k))
    (doseq [k (.nodes graph) :when (not (contains? nodes k))] (.dropNode graph k))
    (doseq [[id node] nodes]
      (let [{:keys [x y size]} (places id)
            old   (old-places id)
            attrs (node-attrs node size span selected lit (:severity (get problems id)) colors)]
        (if (.hasNode graph id)
          (do (.mergeNodeAttributes graph id attrs)
              (when-not (and (= x (:x old)) (= y (:y old)))
                (vswap! moves conj [id x y])))
          (.addNode graph id (js/Object.assign attrs #js {:x x :y y})))))
    (doseq [[k {:keys [from to] :as edge}] edges]
      (let [attrs (edge-attrs k edge parents (:claim? (nodes from)) (when-not matches selected) lit light colors)]
        (if (.hasEdge graph k)
          (.mergeEdgeAttributes graph k attrs)
          (.addDirectedEdgeWithKey graph k from to attrs))))
    @moves))

;; --- movement ----------------------------------------------------------------

(def ^:private reduced-motion?
  (.-matches (js/window.matchMedia "(prefers-reduced-motion: reduce)")))

(def ^:private move-ms 400)

(defn- put! [^js graph id x y]
  (when (.hasNode graph id)
    (.mergeNodeAttributes graph id #js {:x x :y y})))

(defn- step!
  "One frame of every move under way. An idle graph asks for no frames."
  [state]
  (let [{:keys [^js graph moving]} @state
        now  (js/performance.now)
        left (into {}
                   (remove (fn [[id {:keys [x0 y0 x y start]}]]
                             (let [t    (min 1 (/ (- now start) move-ms))
                                   ease (- 1 (js/Math.pow (- 1 t) 3))]
                               (put! graph id (+ x0 (* ease (- x x0))) (+ y0 (* ease (- y y0))))
                               (= 1 t))))
                   moving)]
    (swap! state assoc
           :moving left
           :frame (when (seq left) (js/requestAnimationFrame #(step! state))))))

(defn- move! [state moves]
  (let [^js graph (:graph @state)]
    (if reduced-motion?
      (doseq [[id x y] moves] (put! graph id x y))
      (let [now (js/performance.now)]
        (swap! state update :moving into
               (map (fn [[id x y]]
                      [id {:x0 (.getNodeAttribute graph id "x") :y0 (.getNodeAttribute graph id "y")
                           :x x :y y :start now}]))
               moves)
        (when (and (seq (:moving @state)) (not (:frame @state)))
          (swap! state assoc :frame (js/requestAnimationFrame #(step! state))))))))

;; --- what just happened ------------------------------------------------------

(def ^:private pulse-color "#ffffff")
(def ^:private pulse-ms 1200)

(defn- pulse!
  "Rings a node for a moment. What it had before comes back, unless that changed meanwhile."
  [state id]
  (let [^js graph (:graph @state)]
    (when (and graph (.hasNode graph id) (not= pulse-color (.getNodeAttribute graph id "ringColor")))
      (let [now    (fn [k] (.getNodeAttribute graph id k))
            before (into {} (map (juxt identity now)) ["ring" "ringColor" "size" "color" "z"])
            during {"ring" "visible" "ringColor" pulse-color "size" (* 1.6 (before "size"))
                    "color" (if (= faded (before "color")) "#c5ccd6" (before "color")) "z" 3}]
        (.mergeNodeAttributes graph id (clj->js during))
        (js/setTimeout (fn []
                         (when (.hasNode graph id)
                           (doseq [[k v] during :when (= v (now k))] (.setNodeAttribute graph id k (before k)))))
                       pulse-ms)))))

(defn- pulses
  "Shows on the graph what is happening to things on it."
  [state]
  (r/with-let [seen (atom (js/Date.now))]
    (let [hot (<sub [:activity/hot])
          new (filter #(< @seen (val %)) hot)]
      (when (seq new)
        (reset! seen (reduce max (vals new)))
        (js/setTimeout #(doseq [[id] new] (pulse! state id)) 0))
      nil)))

;; The last one worked out: graph views about windows mostly show the very same scene.
(defonce ^:private latest (atom nil))

(defn- arrange!
  "The layout of `scene`, worked out again only when what is in it changes."
  [state scene]
  (let [{:keys [layout arranged]} @state]
    (if (identical? scene arranged)
      layout
      (let [new (if (identical? scene (:scene @latest))
                  (:layout @latest)
                  (layout/arrange scene (comp :size kinds/style)
                                  (:areas (or layout (:layout @latest)))))]
        (reset! latest {:scene scene :layout new})
        (swap! state assoc :arranged scene :layout new)
        new))))

(defn- show! [state scene looks]
  (let [old (:places (:layout @state) {})
        new (arrange! state scene)]
    (move! state (sync! (:graph @state) scene new old looks))))

;; By graph view. Outlives the component, so a hot reload keeps the layout and the camera.
(defonce ^:private states (atom {}))

(defn- fresh-state []
  (atom {:graph (MultiDirectedGraph.) :layout nil :moving {} :frame nil :sigma nil :camera nil}))

(defn- state-of [id]
  (or (@states id)
      (let [state (fresh-state)]
        (swap! states assoc id state)
        state)))

(defn- frame!
  "Brings what is lit up into view, as close as it fits."
  [state ms]
  (let [{:keys [^js sigma layout lit]} @state
        spots (keep (:places layout) lit)]
    (when (and sigma (seq spots))
      (let [edge   (fn [pick k side] (apply pick (map #(side (k %) (:size %)) spots)))
            point  (fn [x y] (.graphToFramedGraph sigma #js {:x x :y y}))
            ^js a  (point (edge min :x -) (edge min :y -))
            ^js b  (point (edge max :x +) (edge max :y +))
            ^js pa (.framedGraphToViewport sigma a)
            ^js pb (.framedGraphToViewport sigma b)
            ^js at (.getDimensions sigma)
            camera (.getCamera sigma)
            ratio  (* 1.2 (.-ratio (.getState camera))
                      (max (/ (abs (- (.-x pa) (.-x pb))) (max 1 (.-width at)))
                           (/ (abs (- (.-y pa) (.-y pb))) (max 1 (.-height at)))))
            to     #js {:x (/ (+ (.-x a) (.-x b)) 2) :y (/ (+ (.-y a) (.-y b)) 2)
                        :ratio (max 0.02 (min 1 ratio))}]
        (if (or reduced-motion? (zero? ms))
          (.setState camera to)
          (.animate camera to #js {:duration ms}))))))

(defn- follow!
  "Keeps what is lit up in view until you move around yourself."
  [state lit]
  (let [{:keys [layout timer] before :lit framed :framed} @state]
    (when-not (and (= lit before) (identical? layout framed))
      (swap! state assoc :lit lit :framed layout)
      (when-not (:moved? @state)
        (some-> ^js (:sigma @state) .refresh)
        (frame! state (if (empty? before) 0 300))
        ;; sigma measures by where things are, so once more when they are where they go
        (js/clearTimeout timer)
        (swap! state assoc :timer
               (js/setTimeout #(when-not (:moved? @state) (frame! state 200)) (+ 50 move-ms)))))))

(defn- canvas [state _scene looks]
  (let [el     (atom nil)
        source (:source looks) ; a canvas stays in the same view
        ;; sigma itself only notices when the window changes size, not one graph in it
        sizes  (js/ResizeObserver.
                (fn []
                  (when-let [^js sigma (:sigma @state)]
                    (when (and @el (pos? (.-offsetWidth @el)) (pos? (.-offsetHeight @el)))
                      (.resize sigma)
                      (when-not (:moved? @state) (frame! state 0))
                      (.scheduleRefresh sigma)))))
        apply! (fn [[_ _ scene looks]]
                 (show! state scene looks)
                 (when (:follow? looks) (follow! state (get-in looks [:marks :light :nodes]))))]
    (r/create-class
     {:display-name "graph-canvas"
      :component-did-mount
      (fn [this]
        (try
          (let [sigma (Sigma. (:graph @state) @el
                              #js {:settings #js {:enableNodeDrag             true
                                                  ;; sizes in layout units, so what was packed apart stays apart
                                                  :itemSizesReference         "positions"
                                                  :autoRescaleContent         "nodes"
                                                  :minNodeSize                1
                                                  :minEdgeThickness           0.7
                                                  :labelGridCellSize          140
                                                  :labelRenderedSizeThreshold 4
                                                  :labelDensity               0.6
                                                  :minCameraRatio             0.02
                                                  :maxCameraRatio             4}
                                   :primitives #js {:edges #js {:extremities
                                                                    #js [(extremityArrow
                                                                          #js {:lengthRatio 9 :widthRatio 7})]}}
                                   :styles   styles})]
            (swap! state assoc :sigma sigma)
            (.observe sizes @el)
            (some->> (:camera @state) (.setState (.getCamera sigma)))
            (.on sigma "clickNode" (fn [^js e] (dispatch! [:resource/select (.-node e) source])))
            (.on sigma "clickStage" (fn [] (dispatch! [:resource/select nil source])))
            (apply! (r/argv this)))
          (catch :default e
            (js/console.error e)
            (dispatch! [:toast/error (str "The graph can't be drawn: " (ex-message e))]))))
      :component-did-update (fn [this _] (apply! (r/argv this)))
      :component-will-unmount
      (fn [_]
        (.disconnect sizes)
        (some-> (:frame @state) js/cancelAnimationFrame)
        (js/clearTimeout (:timer @state))
        (when-let [^js sigma (:sigma @state)]
          (swap! state assoc :camera (.getState (.getCamera sigma)))
          (.kill sigma))
        (swap! state assoc :sigma nil :frame nil))
      :reagent-render
      (fn [_ _ _] [:div.canvas {:ref             #(reset! el %)
                                :on-wheel        #(swap! state assoc :moved? true)
                                :on-pointer-down #(swap! state assoc :moved? true)}])})))

(defn- fit! [state]
  (some-> ^js (:sigma @state) .getCamera (.reset #js {:duration (if reduced-motion? 0 300)})))

(defn about
  "A graph view about the windows in what has this `id` on the map of workspaces, with
  those and what they have to do with lit up. The same controls, of its own. `title` goes
  before those, and `over` in a corner of the graph. `source` is the panel it is in."
  [id {:keys [title over many? source]}]
  (r/with-let [state (fresh-state) ; its own: while a window moves there are two for it
               shown (atom nil)]
    (let [{:keys [rules hidden-kinds reach] :as controls} (<sub [:graph/controls id])
          ;; without any limit it is the same scene for every window, so they share a copy
          own?  (or reach (seq hidden-kinds) (some :on? rules))
          ;; the last one stays until the other arrives
          scene (or (when controls (<sub [:scene (if own? id :all)])) @shown)]
      (reset! shown scene)
      [:section.graph {:aria-label (if many? "Graph around these windows" "Graph around this window")}
       [controls/bar id {:title title}]
       [:div.stage
        [controls/drawer id]
        [:div.view
         (when scene
           [canvas state scene {:selected (<sub [:selected])
                                :matches  (<sub [:lit])
                                :problems (<sub [:problems/shown])
                                :marks    (<sub [:marks id])
                                :source   source
                                :follow?  true}])
         [pulses state]
         [:div.fit
          [:button {:on-click #(do (swap! state assoc :moved? false) (frame! state 300))}
           (if many? "These windows" "This window")]
          [:button {:on-click #(do (swap! state assoc :moved? true) (fit! state))} "Whole graph"]]
         over]]])
    (finally (controls/close! id))))

(defn view
  "One graph view with its controls. `docked?` when it is in the main window, `only?`
  when no other is."
  [id place]
  (let [state (state-of id)]
    [:section.graph {:aria-label (str "Graph " id)}
     [controls/bar id (assoc place :source (graphs/panel id) :on-close #(swap! states dissoc id))]
     [:div.stage
      [controls/drawer id]
      [:div.view
       ;; an empty scene would throw away the layout, so wait for the real one
       (when-let [scene (<sub [:scene id])]
         [canvas state scene {:selected (<sub [:selected])
                              :matches  (<sub [:lit])
                              :problems (<sub [:problems/shown])
                              :marks    (<sub [:marks id])
                              :source   (graphs/panel id)}])
       [pulses state]
       [:button.fit {:on-click #(fit! state)} "Fit to window"]]]]))
