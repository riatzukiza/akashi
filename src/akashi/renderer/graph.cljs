(ns akashi.renderer.graph
  "Keeps a graphology graph in step with the :scene view and lets sigma
  draw it. Positions live only here: they are presentation, not knowledge."
  (:require ["graphology" :refer [MultiDirectedGraph]]
            ["sigma" :default Sigma]
            ["sigma/rendering" :refer [extremityArrow]]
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
  wrote thousands of comments, all over the map."
  #{"written by"})

(def ^:private directed
  "Relations drawn with an arrow, because which way they point is the point."
  #{"depends on" "develops with" "requires" "uses macros from" "follows"})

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

(defn- node-attrs [{:keys [id kind label state settled?]} size span selected lit severity]
  (let [{:keys [color]} (kinds/style kind)
        failing? (= :failing severity)
        on? (or (nil? lit) (contains? lit id))]
    #js {:label  (if (= id selected) label (short-label label))
         :size   (node-size size span (= id selected) (and lit (contains? lit id)) failing?)
         :ring      (if (and on? severity) "visible" "hidden")
         :ringColor (kinds/problem-color severity "#000")
         :color  (cond (not on?) faded (= :gone state) "#6b7280"
                       ;; full color again once you ask for it
                       (and settled? (nil? lit)) (muted color) :else color)
         :z      (if on? 1 0)
         :labels (cond (or (= id selected)
                             (and on? (or failing? (= :missing kind)))) "visible" on? "auto" :else "hidden")}))

(defn- edge-attrs [{:keys [from to rel origin]} parents selected lit]
  (let [user? (= :user origin)
        home? (or (= to (parents from)) (= from (parents to))
                  ;; the course of a conversation, which stays within one area
                  (= "follows" rel))
        on?   (or (nil? lit)
                  (cond
                    selected        (or (= from selected) (= to selected))
                    (on-demand rel) (or (lit from) (lit to))
                    :else           (and (lit from) (lit to))))]
    #js {:size  (if user? 0.5 0.15)
         :visibility (if (and (on-demand rel) (not (and lit on?))) "hidden" "visible")
         :head  (if (directed rel) "arrow" "none")
         :color (cond (not on?) "#1d232b" user? user-edge-color
                      (and lit on?) "#7b8796"
                      home? edge-color :else crossing-color)}))

(defn- sync!
  "Applies the difference, except for moves: returns [id x y] for each node that
  should now be elsewhere. One you dragged stays until its place changes."
  [^js graph {:keys [nodes edges] :as scene} {:keys [places parents span]} old-places
   selected matches problems]
  (let [lit   (emphasis scene selected matches)
        moves (volatile! [])]
    (doseq [k (.edges graph) :when (not (contains? edges k))] (.dropEdge graph k))
    (doseq [k (.nodes graph) :when (not (contains? nodes k))] (.dropNode graph k))
    (doseq [[id node] nodes]
      (let [{:keys [x y size]} (places id)
            old   (old-places id)
            attrs (node-attrs node size span selected lit (:severity (get problems id)))]
        (if (.hasNode graph id)
          (do (.mergeNodeAttributes graph id attrs)
              (when-not (and (= x (:x old)) (= y (:y old)))
                (vswap! moves conj [id x y])))
          (.addNode graph id (js/Object.assign attrs #js {:x x :y y})))))
    (doseq [[k {:keys [from to] :as edge}] edges]
      (let [attrs (edge-attrs edge parents (when-not matches selected) lit)]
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

(defn- arrange!
  "The layout of `scene`, worked out again only when what is in it changes."
  [state scene]
  (let [{:keys [layout arranged]} @state]
    (if (identical? scene arranged)
      layout
      (let [new (layout/arrange scene (comp :size kinds/style) (:areas layout))]
        (swap! state assoc :arranged scene :layout new)
        new))))

(defn- show! [state scene selected matches problems]
  (let [old (:places (:layout @state) {})
        new (arrange! state scene)]
    (move! state (sync! (:graph @state) scene new old selected matches problems))))

;; Outlives the component, so a hot reload keeps the layout and the camera.
(defonce ^:private state
  (atom {:graph (MultiDirectedGraph.) :layout nil :moving {} :frame nil :sigma nil :camera nil}))

(defn- canvas [_scene _selected _matches _problems]
  (let [el     (atom nil)
        apply! (fn [[_ scene selected matches problems]]
                 (show! state scene selected matches problems))]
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
            (some->> (:camera @state) (.setState (.getCamera sigma)))
            (.on sigma "clickNode" (fn [^js e] (dispatch! [:resource/select (.-node e)])))
            (.on sigma "clickStage" (fn [] (dispatch! [:resource/select nil])))
            (apply! (r/argv this)))
          (catch :default e
            (js/console.error e)
            (dispatch! [:toast/error (str "The graph can't be drawn: " (ex-message e))]))))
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
   ;; an empty scene would throw away the layout, so wait for the real one
   (when-let [scene (<sub [:scene])]
     [canvas scene (<sub [:selected]) (<sub [:lit]) (<sub [:problems/shown])])
   [:button.fit {:on-click fit!} "Fit to window"]])
