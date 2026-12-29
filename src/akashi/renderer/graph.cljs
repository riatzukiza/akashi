(ns akashi.renderer.graph
  "Keeps a graphology graph in step with the :scene subscription and lets sigma
  draw it. Positions live only here: they are presentation, not knowledge."
  (:require ["graphology" :refer [MultiDirectedGraph]]
            ["graphology-layout-forceatlas2" :as fa2]
            ["sigma" :default Sigma]
            ["sigma/rendering" :refer [extremityArrow]]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(def kind-style
  {:directory {:color "#d9a441" :size 7   :label "Folders"}
   :file      {:color "#8d8468" :size 4   :label "Files"}
   :process   {:color "#e0705a" :size 5   :label "Processes"}
   :repo      {:color "#5fb58c" :size 11  :label "Repositories"}
   :branch    {:color "#8fd0ae" :size 7   :label "Branches"}
   :commit    {:color "#4d7f69" :size 4   :label "Commits"}
   :container {:color "#5aa2e0" :size 9   :label "Containers"}
   :image     {:color "#476f99" :size 6   :label "Images"}
   :missing   {:color "#d46ab8" :size 10  :label "Missing folders"}
   :project   {:color "#a88bea" :size 11  :label "Projects"}
   :package   {:color "#8672b8" :size 5   :label "Packages"}
   :namespace {:color "#58b9b3" :size 6   :label "Namespaces"}
   :github-repo  {:color "#e8e8f0" :size 12 :label "GitHub repositories"}
   :issue        {:color "#74c365" :size 6  :label "Issues"}
   :pull-request {:color "#c77be0" :size 7  :label "Pull requests"}
   :comment      {:color "#7d8796" :size 3  :label "Comments"}
   :review       {:color "#b59a5c" :size 5  :label "Reviews"}
   :workflow     {:color "#4f8df0" :size 8  :label "Workflows"}
   :run          {:color "#3f65a6" :size 4  :label "Workflow runs"}
   :runner       {:color "#3cc4e0" :size 8  :label "Runners"}
   :alert        {:color "#ff7a3d" :size 8  :label "Security alerts"}
   :note      {:color "#f2ede1" :size 8   :label "Notes"}})

(def ^:private faded "#2a313b")
(def ^:private edge-color "#38424f")
(def ^:private user-edge-color "#cfc6ae")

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
                   :backdropPadding     4
                   :backdropShadowBlur  0
                   :backdropShadowColor "rgba(0,0,0,0)"
                   :labelVisibility #js {:whenState "isHovered"
                                         :then "visible"
                                         :else #js {:attribute "labels" :defaultValue "auto"}}}
       :edges #js {:size  #js {:attribute "size" :defaultValue 1}
                   :color #js {:attribute "color" :defaultValue edge-color}
                   :head  #js {:attribute "head" :defaultValue "none"}}})

(def ^:private directed
  "Relations drawn with an arrow, because which way they point is the point."
  #{"depends on" "develops with" "requires" "uses macros from"})

(defn- emphasis
  "Which nodes stay lit: `matches` (a set of ids), else the selection and its neighbours."
  [{:keys [edges]} selected matches]
  (cond
    matches  matches
    selected (into #{selected}
                   (mapcat (fn [{:keys [from to]}]
                             (when (or (= from selected) (= to selected)) [from to])))
                   (vals edges))))

(defn- short-label
  "Both ends, because generated names tend to differ only at the end."
  [s]
  (if (> (count s) 28)
    (str (subs s 0 15) "…" (subs s (- (count s) 12)))
    s))

(def problem-color {:failing "#ff4b4b" :stopped "#c98a2b"})

(defn- node-attrs [{:keys [id kind label state]} selected lit severity]
  (let [{:keys [color size]} (kind-style kind)
        failing? (= :failing severity)
        on? (or (nil? lit) (contains? lit id))]
    #js {:label  (if (= id selected) label (short-label label))
         :size   (cond (= id selected) (* 1.6 size) failing? (* 1.3 size) :else size)
         :ring      (if (and on? severity) "visible" "hidden")
         :ringColor (problem-color severity "#000")
         :color  (cond (not on?) faded (= :gone state) "#6b7280" :else color)
         :z      (if on? 1 0)
         :labels (cond (or (= id selected)
                             (and on? (or failing? (= :missing kind)))) "visible" on? "auto" :else "hidden")}))

(defn- edge-attrs [{:keys [from to rel origin]} selected lit]
  (let [user? (= :user origin)
        on?   (or (nil? lit)
                  (if selected
                    (or (= from selected) (= to selected))
                    (and (lit from) (lit to))))]
    #js {:size  (if user? 2.5 1)
         :head  (if (directed rel) "arrow" "none")
         :color (cond (not on?) "#1d232b" user? user-edge-color
                      (and lit on?) "#7b8796" :else edge-color)}))

(defn- place
  "Start beside an already placed neighbour, so arrivals do not fly across."
  [^js graph neighbours id]
  (let [near   (first (filter #(.hasNode graph %) (neighbours id)))
        spread (if near 2 (* 10 (js/Math.sqrt (inc (.-order graph)))))
        jitter #(* spread (- (js/Math.random) 0.5))]
    #js {:x (+ (if near (.getNodeAttribute graph near "x") 0) (jitter))
         :y (+ (if near (.getNodeAttribute graph near "y") 0) (jitter))}))

(defn- sync!
  "Applies the difference. Returns how many nodes and edges came or went."
  [^js graph {:keys [nodes edges] :as scene} selected matches problems]
  (let [lit        (emphasis scene selected matches)
        neighbours (reduce (fn [m {:keys [from to]}]
                             (-> m (update from conj to) (update to conj from)))
                           {} (vals edges))
        changes    (volatile! 0)]
    (doseq [k (.edges graph) :when (not (contains? edges k))]
      (vswap! changes inc)
      (.dropEdge graph k))
    (doseq [k (.nodes graph) :when (not (contains? nodes k))]
      (vswap! changes inc)
      (.dropNode graph k))
    (doseq [[id node] nodes]
      (let [attrs (node-attrs node selected lit (:severity (problems id)))]
        (if (.hasNode graph id)
          (.mergeNodeAttributes graph id attrs)
          (do (vswap! changes inc)
              (.addNode graph id (js/Object.assign attrs (place graph neighbours id)))))))
    (doseq [[k {:keys [from to] :as edge}] edges]
      (let [attrs (edge-attrs edge (when-not matches selected) lit)]
        (if (.hasEdge graph k)
          (.mergeEdgeAttributes graph k attrs)
          (do (vswap! changes inc)
              (.addDirectedEdgeWithKey graph k from to attrs)))))
    @changes))

;; --- layout ------------------------------------------------------------------

(def ^:private reduced-motion?
  (.-matches (js/window.matchMedia "(prefers-reduced-motion: reduce)")))

(defn- iterate-layout! [^js graph n]
  (fa2/assign graph
              #js {:iterations n
                   :settings   #js {:barnesHutOptimize (> (.-order graph) 1000)
                                    ;; strong gravity grows with distance. Without it, groups
                                    ;; linked to nothing drift off and shrink all the rest.
                                    :strongGravityMode true
                                    :gravity           0.3
                                    :scalingRatio      8
                                    :slowDown          (+ 1 (js/Math.log (inc (.-order graph))))}}))

(def ^:private frame-budget-ms 8)

(defn- layout!
  "Runs for a number of steps after a change, then stops: an idle graph should
  cost nothing and hold still while you read it."
  [state changes]
  (let [^js graph (:graph @state)
        steps     (min 800 (* 12 changes))]
    (when (and (pos? changes) (> (.-order graph) 1))
      (if reduced-motion?
        (iterate-layout! graph steps)
        (do
          (swap! state update :steps max steps)
          (when-not (:frame @state)
            (letfn [(tick []
                      (let [start (js/performance.now)]
                        (loop [left (:steps @state)]
                          (if (and (pos? left) (> (.-order graph) 1)
                                   (< (- (js/performance.now) start) frame-budget-ms))
                            (do (iterate-layout! graph 1) (recur (dec left)))
                            (swap! state assoc
                                   :steps left
                                   :frame (when (and (pos? left) (> (.-order graph) 1))
                                            (js/requestAnimationFrame tick)))))))]
              (swap! state assoc :frame (js/requestAnimationFrame tick)))))))))

;; Outlives the component, so a hot reload keeps the layout and the camera.
(defonce ^:private state
  (atom {:graph (MultiDirectedGraph.) :steps 0 :frame nil :sigma nil :camera nil}))

(defn- canvas [_scene _selected _matches _problems]
  (let [el     (atom nil)
        apply! (fn [[_ scene selected matches problems]]
                 (layout! state (sync! (:graph @state) scene selected matches problems)))]
    (r/create-class
     {:display-name "graph-canvas"
      :component-did-mount
      (fn [this]
        (try
          (let [sigma (Sigma. (:graph @state) @el
                              #js {:settings #js {:enableNodeDrag             true
                                                  ;; sizes in pixels, however far the layout spreads
                                                  :itemSizesReference         "screen"
                                                  :labelGridCellSize          140
                                                  :labelRenderedSizeThreshold 4
                                                  :labelDensity               0.6
                                                  :minCameraRatio             0.02
                                                  :maxCameraRatio             4}
                                   :primitives #js {:edges #js {:extremities
                                                                    #js [(extremityArrow
                                                                          #js {:lengthRatio 6 :widthRatio 5})]}}
                                   :styles   styles})]
            (swap! state assoc :sigma sigma)
            (some->> (:camera @state) (.setState (.getCamera sigma)))
            (.on sigma "clickNode" (fn [^js e] (rf/dispatch [:resource/select (.-node e)])))
            (.on sigma "clickStage" (fn [] (rf/dispatch [:resource/select nil])))
            (apply! (r/argv this)))
          (catch :default e
            (js/console.error e)
            (rf/dispatch [:toast/error (str "The graph can't be drawn: " (ex-message e))]))))
      :component-did-update (fn [this _] (apply! (r/argv this)))
      :component-will-unmount
      (fn [_]
        (some-> (:frame @state) js/cancelAnimationFrame)
        (when-let [^js sigma (:sigma @state)]
          (swap! state assoc :camera (.getState (.getCamera sigma)))
          (.kill sigma))
        (swap! state assoc :sigma nil :frame nil))
      :reagent-render
      (fn [_ _ _ _] [:div.canvas {:ref #(reset! el %)}])})))

(defn- fit! []
  (some-> ^js (:sigma @state) .getCamera (.reset #js {:duration (if reduced-motion? 0 300)})))

(defn view []
  [:div.graph
   [canvas @(rf/subscribe [:scene]) @(rf/subscribe [:selected]) @(rf/subscribe [:lit])
    @(rf/subscribe [:problems])]
   [:button.fit {:on-click fit!} "Fit to window"]])
