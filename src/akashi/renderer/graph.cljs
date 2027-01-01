(ns akashi.renderer.graph
  "Keeps a graphology graph for each graph view in step with its :scene and lets sigma
  draw it. Positions live only here: they are presentation, not knowledge."
  (:require ["graphology" :refer [MultiDirectedGraph]]
            ["sigma" :default Sigma]
            ["sigma/rendering" :refer [extremityArrow]]
            [akashi.graphs :as graphs]
            [akashi.patch :as patch]
            [akashi.renderer.bundles :as bundles]
            [akashi.renderer.controls :as controls]
            [akashi.renderer.force :as force]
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

(def ^:private label-size 12)
(def ^:private label-font "system-ui, sans-serif")

(def ^:private styles
  #js {:nodes #js {:x               #js {:attribute "x"}
                   :y               #js {:attribute "y"}
                   :size            #js {:attribute "size" :defaultValue 5}
                   :color           #js {:attribute "color" :defaultValue "#888"}
                   :label           #js {:attribute "label"}
                   :labelColor      "#dfe4ea"
                   :labelSize       label-size
                   :labelFont       label-font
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
  (js/Set. #js ["written by" "is a" "is about" "found by"]))

(def ^:private directed
  "Relations drawn with an arrow, because which way they point is the point."
  (js/Set. #js ["depends on" "develops with" "requires" "uses macros from" "follows" "links to"]))

(defn- emphasis
  "Which nodes stay lit: `matches` (a set of ids), else what the rules spotlight and
  the selection with its neighbours. nil when nothing is to stand out. `graph` spares
  going through all links when it already has the same ones."
  [{:keys [edges]} selected matches light ^js graph]
  (if matches
    matches
    (when (or selected light)
      (let [ends (fn [lit {:keys [from to]}] (if from (conj lit from to) lit))
            lit  (reduce #(ends %1 (get edges %2)) (or (:nodes light) #{}) (:edges light))]
        (cond
          (nil? selected) lit
          graph           (into (conj lit selected) (when (.hasNode graph selected) (.neighbors graph selected)))
          :else           (reduce-kv (fn [lit _ {:keys [from to] :as edge}]
                                       (if (or (identical? from selected) (identical? to selected)) (ends lit edge) lit))
                                     (conj lit selected) edges))))))

(defn- short-label
  "Both ends, because generated names tend to differ only at the end."
  [s]
  (if (> (count s) 28)
    (str (subs s 0 15) "…" (subs s (- (count s) 12)))
    s))

(defn- node-size
  "What you are looking for has to show from afar, so it gets a share of the whole
  map's `span` at least."
  [size span selected? lit? alone? failing?]
  (cond
    selected? (max (* 1.6 size) (* 0.009 span))
    failing?  (max (* 1.3 size) (* 0.005 span))
    ;; large enough to get its name
    alone?    (max size (* 0.008 span))
    lit?      (max size (* 0.004 span))
    :else     size))

(defn- muted
  "Most of the way to the background, but still recognizably the same color."
  [color]
  (let [parts (fn [hex] (map #(js/parseInt (subs hex % (+ 2 %)) 16) [1 3 5]))]
    (str "rgb(" (str/join "," (map #(js/Math.round (+ (* 0.35 %1) (* 0.65 %2)))
                                   (parts color) (parts "#12161d"))) ")")))

(def ^:private few "Up to this many colored nodes are enlarged to be seen from afar." 200)

(defn- node-attrs
  "`roomy?` is when each has room for its label, if it is a short one."
  [{:keys [id kind label state settled? claim? bundle]} size span selected lit severity colors roomy?]
  (let [{:keys [color]} (kinds/style kind)
        painted  (get colors id)
        failing? (= :failing severity)
        on? (or (nil? lit) (contains? lit id))]
    #js {:label  (if (and (= id selected) (not roomy?)) label (short-label label))
         :size   (node-size size span (= id selected)
                             (or (and lit (contains? lit id)) (and painted (< (count colors) few)))
                             (and lit (<= (count lit) 20) (contains? lit id))
                             failing?)
         :ring      (if (and on? (or severity claim? bundle)) "visible" "hidden")
         :ringColor (kinds/problem-color severity (if (or claim? bundle) (or painted color) "#000"))
         :color  (cond (not on?) faded claim? hollow painted painted (= :gone state) "#6b7280"
                       ;; full color again once you ask for it
                       (and (or settled? bundle) (nil? lit)) (muted color) :else color)
         :z      (cond (and on? painted) 2 on? 1 :else 0)
         :labels (cond (or (= id selected)
                             (and on? (or roomy? failing? (= :missing kind)))) "visible" on? "auto" :else "hidden")}))

(defn- edge-attrs
  "`light` is what the rules spotlight, unless a search is on. This runs for every link there
  is, so `lit`, `ends` (those of the light, if any, else the same), `claims` and `homes`, what
  belongs to what or nil when that has no part in the layout, are a js/Set or js/Map. Strings
  are the same when they are `identical?`."
  [k {:keys [from to rel origin]} ^js homes ^js claims selected ^js lit light ^js ends colors]
  (let [user?   (keyword-identical? :user origin)
        claim?  (.has claims from)
        painted (get colors k)
        extra?  (.has on-demand rel)
        on?     (or (nil? lit)
                    (and light (contains? (:edges light) k))
                    (and selected (or (identical? from selected) (identical? to selected)))
                    (when (or light (nil? selected))
                      (if extra?
                        (or (.has ends from) (.has ends to))
                        (and (.has ends from) (.has ends to)))))
        hidden? (and extra? (not (and on? (or lit painted))))]
    #js {:size  (cond (or user? painted) 0.5 claim? 0.3 :else 0.15)
         :visibility (if hidden? "hidden" "visible")
         :head  (if (.has directed rel) "arrow" "none")
         :color (cond
                  ;; the same for those between areas, which then needn't be drawn anew
                  (or hidden? (not on?)) crossing-color
                  painted painted
                  user?   user-edge-color
                  claim?  claim-color
                  lit     "#7b8796"
                  (or (nil? homes)
                      (= to (.get homes from)) (= from (.get homes to))
                      ;; the course of a conversation, which stays within one area
                      (identical? "follows" rel)) edge-color
                  :else   crossing-color)}))

(defn- redraw!
  "Has sigma take over what was written to these. In place that costs only what they are;
  otherwise it goes through the whole graph, which takes a change of order or number."
  [state ^js nodes ^js edges in-place?]
  (let [{:keys [^js sigma indexed?]} @state]
    (when (and sigma (pos? (+ (.-length nodes) (.-length edges))))
      (.refresh sigma #js {:partialGraph   #js {:nodes nodes :edges edges}
                           ;; what sigma has yet to give a place can't be redrawn in it
                           :skipIndexation (boolean (and in-place? indexed?))
                           :schedule       true}))))

(defn- write!
  "Changes attributes of one node or edge without telling sigma, which would go through the
  whole graph for each; `redraw!` tells it of all at once. Returns whether any were different."
  [^js attrs ^js new]
  (let [ks (js/Object.keys new)]
    (when (.some ks (fn [k] (not (identical? (unchecked-get attrs k) (unchecked-get new k)))))
      (js/Object.assign attrs new)
      true)))

(defn- differing
  "What is in only one of two sets, or has another value in one of two maps."
  [a b]
  (cond
    (identical? a b)          nil
    (or (map? a) (map? b))    (concat (keep (fn [[k v]] (when (not= v (get b k)) k)) a)
                                      (remove #(contains? a %) (keys b)))
    :else                     (concat (remove #(contains? b %) a) (remove #(contains? a %) b))))

;; Another one after each hot reload, after which everything is drawn anew.
(def ^:private version #js {})

(def ^:private at-once "How many links are drawn anew in one frame. Sigma takes some 5 µs for each." 4000)

(defn- restyle!
  "Has the links in `ks` look as they should by now."
  [state ks]
  (let [{:keys [^js graph drawn edge-of]} @state
        changed #js []]
    (doseq [k ks]
      (when-let [edge (.get ^js (:by-key drawn) k)]
        (when (write! (.getEdgeAttributes graph k) (edge-of k edge)) (.push changed k))))
    (redraw! state #js [] changed true)))

(defn- catch-up!
  "One frame of drawing links anew, when they are too many to wait for."
  [state]
  (let [{:keys [^js behind indexed? sigma]} @state]
    ;; before sigma has gone through the whole graph again, each part would make it do so
    (when (and sigma indexed?)
      (let [ks #js [] all (.values behind)]
        (loop []
          (when (< (.-length ks) at-once)
            (let [^js item (.next all)]
              (when-not (.-done item) (.push ks (.-value item)) (recur)))))
        (.forEach ks #(.delete behind %))
        (restyle! state ks)))
    (swap! state assoc :catching (when (and sigma (pos? (.-size behind)))
                                   (js/requestAnimationFrame #(catch-up! state))))))

(defn- js-set ^js [ids] (js/Set. (into-array ids)))

(defn- js-map
  "A copy to look many things up in. ClojureScript works out the hash of a string each time,
  and the ids of links are long."
  ^js [m]
  (let [copy (js/Map.)]
    (reduce-kv (fn [_ k v] (.set copy k v) nil) nil m)
    copy))

(defn- sync!
  "Applies the difference with what was drawn before, except for moves: returns [id x y] for
  each node that should now be elsewhere. One you dragged stays until its place changes."
  [state {:keys [nodes edges] :as scene} {:keys [places homes parents span frame]}
   {:keys [selected matches problems] {:keys [light colors]} :marks}]
  (when-not (:behind @state) (swap! state assoc :behind (js/Set.))) ; links yet to be drawn anew
  (let [{:keys [^js graph drawn]} @state
        ;; what isn't here has no neighbours to stand out among the rest, so nothing fades for it
        selected (when (contains? nodes selected) selected)
        roomy? (some? frame)
        old    (when (identical? version (:version drawn)) drawn)
        lit    (if (and old (identical? edges (:edges old)) (= selected (:selected old))
                        (identical? matches (:matches old)) (identical? light (:light old)))
                 (:lit old)
                 (emphasis scene selected matches light (when (and old (identical? edges (:edges old))) graph)))
        shine  (when-not matches light)
        chosen (when-not matches selected)
        few?   (< (count colors) few)
        ;; what decides how everything looks that is not itself different
        mode   [(nil? lit) (nil? shine) (nil? chosen) (nil? homes)]
        all-nodes? (or (nil? old) (not= (nil? lit) (nil? (:lit old))) (not= few? (:few? old))
                       (not= roomy? (:roomy? old)))
        all-edges? (or (nil? old) (not= mode (:mode old)))
        dirty  (js/Set.) ; ids of nodes to look at again
        links  (js/Set.) ; and of edges
        moves  #js []
        added? (volatile! false)
        ;; a claim's links look different, and those to where something belongs
        around! (fn [id] (when (and (not all-edges?) (.hasNode graph id)) (.forEach (.edges graph id) #(.add links %))))
        ;; these are only this one's, and kept up to date in place
        ^js by-id  (if old (:by-id old) (js-map nodes))
        ^js by-key (if old (:by-key old) (js-map edges))
        ^js claims (if old (:claims old) (js-set (keep (fn [[id node]] (when (:claim? node) id)) nodes)))
        other-nodes  (when old (patch/changed-keys (:nodes old) nodes))
        other-edges  (when old (patch/changed-keys (:edges old) edges))
        other-places (when old (patch/changed-keys (:places old) places))
        lit-js (when lit (js-set lit))
        ends   (if shine (js-set (:nodes shine)) lit-js)
        node-of (fn [id] (node-attrs (.get by-id id) (:size (get places id)) span selected lit
                                     (:severity (get problems id)) colors roomy?))
        edge-of (fn [k edge] (edge-attrs k edge homes claims chosen lit-js shine ends colors))
        drop-edge! (fn [k] (when (.hasEdge graph k) (.dropEdge graph k) (vreset! added? true)))
        drop-node! (fn [id] (when (.hasNode graph id) (.dropNode graph id) (vreset! added? true)))
        node!  (fn [id]
                 (let [{:keys [x y]} (get places id)]
                   (if (.hasNode graph id)
                     (let [[was-x was-y] (if old
                                           ((juxt :x :y) (get (:places old) id))
                                           [(.getNodeAttribute graph id "x") (.getNodeAttribute graph id "y")])]
                       (when-not (and (= x was-x) (= y was-y)) (.push moves [id x y]))
                       (.add dirty id))
                     (do (.addNode graph id (js/Object.assign (node-of id) #js {:x x :y y}))
                         (vreset! added? true)))))
        edge!  (fn [k {:keys [from to] :as edge}]
                 (if (.hasEdge graph k)
                   (.add links k)
                   (do (.addDirectedEdgeWithKey graph k from to (edge-of k edge))
                       (vreset! added? true))))]
    (if old
      (do
        (doseq [k other-edges]
          (if-let [edge (get edges k)] (.set by-key k edge) (do (.delete by-key k) (drop-edge! k))))
        (doseq [id other-nodes]
          (if-let [node (get nodes id)]
            (do (.set by-id id node)
                (when-not (= (boolean (:claim? node)) (.has claims id))
                  (if (:claim? node) (.add claims id) (.delete claims id))
                  (around! id)))
            (do (.delete by-id id) (.delete claims id) (drop-node! id))))
        (doseq [id (into (set other-nodes) other-places) :when (.has by-id id)] (node! id))
        (doseq [id (patch/changed-keys (:parents old) parents)] (around! id))
        (doseq [k other-edges :let [edge (.get by-key k)] :when edge] (edge! k edge)))
      (do
        (doseq [k (.edges graph) :when (not (.has by-key k))] (drop-edge! k))
        (doseq [id (.nodes graph) :when (not (.has by-id id))] (drop-node! id))
        (.forEach by-id (fn [_ id] (node! id)))
        (.forEach by-key (fn [edge k] (edge! k edge)))))
    (when-not all-nodes?
      (doseq [ids [(differing lit (:lit old)) (differing colors (:colors old)) (differing problems (:problems old))
                   (when (not= selected (:selected old)) [selected (:selected old)])
                   ;; these are as large as a share of the whole
                   (when (not= span (:span old)) (concat lit (keys problems) (when few? (keys colors)) [selected]))]
              id ids]
        (.add dirty id)))
    (when-not all-edges?
      (doseq [ids [(differing lit (:lit old)) (differing (:nodes shine) (:nodes (:shine old)))
                   (when (not= chosen (:chosen old)) [chosen (:chosen old)])]
              id ids]
        (around! id))
      (doseq [ks [(differing (:edges shine) (:edges (:shine old))) (differing colors (:colors old))], k ks]
        (.add links k)))
    (when @added? (swap! state assoc :indexed? false))
    (let [ids     #js [] ; of nodes that only look different
          resized #js [] ; and of those that need sorting in again
          paint!  (fn [id]
                    (when (.has by-id id)
                      (let [^js attrs (.getNodeAttributes graph id)
                            size (unchecked-get attrs "size") z (unchecked-get attrs "z")
                            label (unchecked-get attrs "label") labels (unchecked-get attrs "labels")]
                        (when (write! attrs (node-of id))
                          (.push (if (and (= size (unchecked-get attrs "size")) (= z (unchecked-get attrs "z"))
                                          (= label (unchecked-get attrs "label")) (= labels (unchecked-get attrs "labels")))
                                   ids resized)
                                 id)))))]
      (.forEach (if all-nodes? by-id dirty) (fn [_ id] (paint! id)))
      (redraw! state ids #js [] true)
      (redraw! state resized #js [] false))
    (swap! state assoc
           :edge-of edge-of
           :drawn {:version version :nodes nodes :edges edges :places places :parents parents :span span
                   :lit lit :shine shine :light light :chosen chosen :selected selected :matches matches
                   :colors colors :problems problems :few? few? :roomy? roomy? :mode mode :claims claims
                   :by-id by-id :by-key by-key})
    (when all-edges?
      (when (< (count lit) few) (doseq [id lit] (around! id))) ; you look at these first
      (.forEach by-key (fn [_ k] (.add links k))))
    (let [{:keys [sigma ^js behind catching]} @state]
      (if (or (nil? sigma) (<= (.-size links) at-once))
        (restyle! state (es6-iterator-seq (.values links)))
        (do (.forEach links #(.add behind %))
            (when-not catching
              (swap! state assoc :catching (js/requestAnimationFrame #(catch-up! state)))))))
    (vec moves)))

;; --- movement ----------------------------------------------------------------

(def ^:private reduced-motion?
  (.-matches (js/window.matchMedia "(prefers-reduced-motion: reduce)")))

(def ^:private move-ms 400)

(defn- put!
  "Moves nodes, given as [id x y]. Links follow by themselves."
  [state moves in-place?]
  (let [^js graph (:graph @state)
        ids #js []]
    (doseq [[id x y] moves :when (.hasNode graph id)]
      (js/Object.assign (.getNodeAttributes graph id) #js {:x x :y y})
      (.push ids id))
    (redraw! state ids #js [] in-place?)))

(defn- step!
  "One frame of every move under way. An idle graph asks for no frames."
  [state]
  (let [{:keys [moving]} @state
        now  (js/performance.now)
        at   (fn [{:keys [start ms]}] (min 1 (/ (- now start) ms)))
        left (into {} (remove (fn [[_ move]] (= 1 (at move)))) moving)]
    ;; what labels go by, and how far the map reaches, is only worked out at the end
    (put! state
          (map (fn [[id {:keys [x0 y0 x y] :as move}]]
                 (let [ease (- 1 (js/Math.pow (- 1 (at move)) 3))]
                   [id (+ x0 (* ease (- x x0))) (+ y0 (* ease (- y y0)))]))
               moving)
          (boolean (seq left)))
    (swap! state assoc
           :moving left
           :frame (when (seq left) (js/requestAnimationFrame #(step! state))))))

(defn- move! [state moves ms]
  (let [^js graph (:graph @state)]
    ;; so many would take a few jerks to get there, not a movement
    (if (or reduced-motion? (zero? ms) (< 5000 (count moves)))
      (do (swap! state update :moving #(reduce dissoc % (map first moves)))
          (put! state moves false))
      (let [now (js/performance.now)]
        (swap! state update :moving into
               (map (fn [[id x y]]
                      [id {:x0 (.getNodeAttribute graph id "x") :y0 (.getNodeAttribute graph id "y")
                           :x x :y y :start now :ms ms}]))
               moves)
        (when (and (seq (:moving @state)) (not (:frame @state)))
          (swap! state assoc :frame (js/requestAnimationFrame #(step! state))))))))

;; --- what just happened ------------------------------------------------------

(def ^:private pulse-color "#ffffff")
(def ^:private pulse-ms 1200)

(defn- pulse!
  "Rings a node for a moment. What it had before comes back, unless that changed meanwhile."
  [state id]
  (let [^js graph (:graph @state)
        id (or (some-> ^js (:home (:folded @state)) (.get id)) id)]
    (when (and graph (.hasNode graph id) (not= pulse-color (.getNodeAttribute graph id "ringColor")))
      (let [now    (fn [k] (.getNodeAttribute graph id k))
            before (into {} (map (juxt identity now)) ["ring" "ringColor" "size" "color" "z"])
            during {"ring" "visible" "ringColor" pulse-color "size" (* 1.6 (before "size"))
                    "color" (if (= faded (before "color")) "#c5ccd6" (before "color")) "z" 3}]
        (js/Object.assign (.getNodeAttributes graph id) (clj->js during))
        (redraw! state #js [id] #js [] true)
        (js/setTimeout (fn []
                         (when (.hasNode graph id)
                           (let [^js attrs (.getNodeAttributes graph id)]
                             (doseq [[k v] during :when (= v (now k))] (unchecked-set attrs k (before k))))
                           (redraw! state #js [id] #js [] true)))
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
    (if (and (identical? scene arranged) (:homes layout)) ; not one from before a hot reload
      layout
      (let [new (if (and (identical? scene (:scene @latest)) (:homes (:layout @latest)))
                  (:layout @latest)
                  (layout/arrange scene (comp :size kinds/style)
                                  (:areas (or layout (:layout @latest)))))]
        (reset! latest {:scene scene :layout new})
        (swap! state assoc :arranged scene :layout new)
        new))))

(def ^:private slice-ms "How long to work on a layout by links before the window gets a turn." 12)

(defn- settle!
  "Goes on with a layout by links, and has it drawn at the end."
  [state]
  (let [{:keys [run packed]} (:pulled @state)
        start (js/performance.now)]
    (force/step! run slice-ms)
    (if (force/done? run)
      (do (swap! state update :pulled assoc :run nil :timer nil :layout (force/layout packed (force/places run)))
          ((:redo @state)))
      ;; one step of a large graph takes longer than that, and then others get as much
      (swap! state assoc-in [:pulled :timer]
             (js/setTimeout #(settle! state) (min 100 (- (js/performance.now) start slice-ms)))))))

(defn- rest!
  "Leaves a layout by links as far as it is. `pull!` goes on with it."
  [state]
  (when-let [timer (:timer (:pulled @state))]
    (js/clearTimeout timer)
    (swap! state assoc-in [:pulled :timer] nil)))

(defn- with-bundles
  "The usual layout with bundles as large as what is in them asks for. The same one for the same."
  [state {:keys [nodes]} packed]
  (let [{:keys [of result]} (:swollen @state)]
    (if (and (identical? packed (first of)) (identical? nodes (second of)))
      result
      (let [new (update packed :places
                        #(reduce-kv (fn [places id node]
                                      (cond-> places
                                        (:bundle node) (update-in [id :size] (partial bundles/size node))))
                                    % nodes))]
        (swap! state assoc :swollen {:of [packed nodes] :result new})
        new))))

(defn- pull!
  "The layout of `scene` by its links, given the usual one. Until that is there, things stay
  where they were."
  [state scene packed]
  (let [{:keys [run layout] :as before} (:pulled @state)]
    (cond
      (and before (identical? packed (:packed before))) nil
      ;; only how things look is different
      (and before (force/same-pull? (:scene before) scene))
      (swap! state update :pulled assoc :scene scene :packed packed :layout (force/layout packed (force/resized (:places layout) (:places packed))))
      :else
      (let [_   (rest! state)
            new (force/start scene (:places packed) (if run (force/places run) (:places layout)) #(.has on-demand %)
                             (cond run (max 0.2 (force/alpha run)) before 0.2 :else 1))
            at  (force/places new)]
        (force/step! new 40) ; mostly that is all it takes
        (let [done? (force/done? new)]
          (swap! state assoc :pulled {:scene scene :packed packed :run (when-not done? new)
                                      :layout (force/layout packed (if done? (force/places new) at))}))))
    (let [{:keys [run timer layout]} (:pulled @state)]
      (when (and run (not timer))
        (swap! state assoc-in [:pulled :timer] (js/setTimeout #(settle! state) 0)))
      layout)))

(def ^:private label-width
  "In pixels, of a label as it is drawn."
  (let [context (delay (doto (.getContext (js/document.createElement "canvas") "2d")
                         (unchecked-set "font" (str label-size "px " label-font))))]
    (fn [text] (.-width (.measureText ^js @context (str text))))))

(def ^:private many-labels "More than this at once are left as they are." 400)

(defn- untangle!
  "Has sigma leave out names that would lie over that of something more important: what the
  pointer is on, and then whatever is larger. It only sees to it that they aren't too many."
  [^js sigma]
  (let [hovered (atom nil)
        widths  (js/Map.)
        width   (fn [text] (or (.get widths text) (let [w (label-width text)] (.set widths text w) w)))
        ^js labels (unchecked-get sigma "labelRenderer")
        compute (some-> labels (unchecked-get "computeDisplayedNodeLabels"))]
    (.on sigma "enterNode" (fn [^js e] (reset! hovered (.-node e))))
    (.on sigma "leaveNode" (fn [_] (reset! hovered nil)))
    ;; a part of sigma that isn't meant for others: without it names just overlap
    (when (fn? compute)
      (unchecked-set labels "computeDisplayedNodeLabels"
                     (fn []
                       (.call compute labels)
                       (let [^js shown (unchecked-get labels "displayedNodeLabels")]
                         (when (and shown (< 1 (.-size shown) many-labels))
                           (let [boxes (for [id (array-seq (js/Array.from shown))
                                             :let [^js data (.getNodeDisplayData sigma id)]
                                             :when data
                                             :let [^js at (.framedGraphToViewport sigma data)
                                                   size   (.scaleSize sigma (.-size data))
                                                   left   (+ (.-x at) size)]]
                                         [(if (= id @hovered) js/Infinity size)
                                          [id left (- (.-y at) (/ label-size 2)) (+ left 4 (width (unchecked-get data "label"))) (+ (.-y at) (/ label-size 2))]])
                                 stay  (layout/unobstructed (map second (sort-by (fn [[size [id]]] [(- size) id]) boxes)))]
                             (doseq [[_ [id]] boxes :when (not (stay id))] (.delete shown id))))))))))

(defn- loosen!
  "The layout with room for labels, if there are few enough. The same one for the same scene."
  [state {:keys [nodes]} layout]
  (let [{:keys [of result]} (:loosened @state)]
    (if (and (identical? layout (first of)) (identical? nodes (second of)))
      result
      (let [new (layout/loosen layout #(label-width (short-label (:label (get nodes %)))))]
        (swap! state assoc :loosened {:of [layout nodes] :result new})
        new))))

(defn- fit-to!
  "Has sigma fit `frame` to the window, or all there is when that is nil."
  [state frame]
  (let [{:keys [^js sigma ^js graph fitted]} @state]
    (when (and sigma (not= [sigma frame] fitted))
      (swap! state assoc :fitted [sigma frame])
      (.setCustomBBox sigma (clj->js frame))
      ;; it only looks at this when it goes through all nodes again
      (redraw! state (.slice (.nodes graph) 0 1) #js [] false))))

(defn- told
  "An atom with what the buttons of a graph view go by: how many bundles are :open, and how
  much is in it if that is :too-many to arrange by links."
  [state]
  (or (:told @state) (:told (swap! state assoc :told (r/atom {})))))

;; The last one folded by place, for the same reason as `latest`.
(defonce ^:private latest-gathered (atom nil))

(defn- folded-for
  "The scene with bundles, either :by links or by place. The same one for the same."
  [state scene by]
  (let [{:keys [folded] {opened by} :opened} @state
        opened (or opened #{})
        fits?  (fn [f] (and f (identical? scene (:of f)) (= opened (:opened f)) (= by (:by f))))
        before (when (= by (:by folded)) folded)]
    (cond
      (fits? folded) folded
      (= :force by)  (assoc (bundles/fold scene #(.has on-demand %) opened before) :of scene :opened opened :by by)
      (fits? @latest-gathered) @latest-gathered
      :else          (reset! latest-gathered (assoc (bundles/gather scene opened (or before @latest-gathered)) :by by)))))

(defn- fold!
  "The scene with bundles, and what stands out in terms of those."
  [state scene looks by]
  (let [folded (folded-for state scene by)
        given  (select-keys looks [:selected :matches :problems :marks])
        {:keys [of as result]} (:looked @state)
        same?  (and (identical? of folded) (every? (fn [[k v]] (identical? v (get as k))) given))
        ;; what is new only for being worked out again would have everything drawn anew
        found  (if same? result (select-keys (bundles/looks folded looks) (keys given)))
        found  (if (and (not same?) (identical? of folded))
                 (cond-> found
                   (identical? (:matches given) (:matches as)) (assoc :matches (:matches result))
                   (identical? (:light (:marks given)) (:light (:marks as))) (assoc-in [:marks :light] (:light (:marks result))))
                 found)]
    (swap! state assoc :folded folded :looked {:of folded :as given :result found})
    [(:scene folded) (merge looks found)]))

(defn- open-bundle! [state id]
  (swap! state update-in [:opened (:by (:folded @state))] (fnil conj #{}) id)
  ((:redo @state)))

(defn- fold-again! [state]
  (swap! state dissoc :opened)
  ((:redo @state)))

(defn- as-drawn
  "The scene and looks to draw, both in terms of bundles."
  [state scene {:keys [by] :as looks}]
  (let [linked (when (= :force by)
                 (if (bundles/hopeless? scene) scene (:scene (folded-for state scene :force))))
        much?  (and linked (force/too-much? linked))
        fold   (if (and linked (not much?)) :force :place)
        [scene looks] (fold! state scene looks fold)
        looks  (cond-> looks much? (dissoc :by))
        now    {:open     (count (get-in @state [:opened fold]))
                :too-many (when much? (count (:nodes linked)))}
        told (told state)]
    (when (not= now @told) (reset! told now))
    [scene looks]))

(defn- show!
  "Looks may bring a :layout of their own, and how many :move-ms things take to get there.
  Otherwise :by says what goes together: :force for what is linked."
  [state scene {:keys [layout by] :as looks}]
  (let [new (or layout
                (loosen! state scene
                         (let [packed (arrange! state scene)]
                           (if (and (= :force by) (not (force/too-much? scene)))
                             (pull! state scene (with-bundles state scene packed))
                             (do (rest! state) packed)))))]
    (swap! state assoc :shown new)
    (move! state (sync! state scene new looks) (:move-ms looks move-ms))
    (fit-to! state (:frame new))))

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
  "Brings what is lit up into view, or all of these `ids`, as close as it fits."
  [state ms & [ids]]
  (let [{:keys [^js sigma shown lit]} @state
        spots (keep (:places shown) (or ids lit))]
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
                        :ratio (-> ratio
                                       (min (if ids 4 1))
                                       ;; one by itself says more with what is near it
                                       (max (if (next spots) 0.02 0.15)))}]
        (if (or reduced-motion? (zero? ms))
          (.setState camera to)
          (.animate camera to #js {:duration ms}))))))

(defn- follow!
  "Keeps what is lit up in view until you move around yourself, and again once the view is
  `about` something else."
  [state lit about]
  (let [{:keys [shown timer] before :lit framed :framed} @state
        other? (not= about (:about @state))]
    (when other? (swap! state assoc :about about :moved? false))
    (when (or other? (not= lit before) (not (identical? shown framed)))
      (swap! state assoc :lit lit :framed shown)
      (when-not (:moved? @state)
        (some-> ^js (:sigma @state) .render)
        (frame! state (if (empty? before) 0 300))
        ;; sigma measures by where things are, so once more when they are where they go
        (js/clearTimeout timer)
        (swap! state assoc :timer
               (js/setTimeout #(when-not (:moved? @state) (frame! state 200)) (+ 50 move-ms)))))))

(defn- canvas [state _scene looks]
  (let [el     (atom nil)
        source (:source looks) ; a canvas stays in the same view
        choose (or (:choose looks) #(dispatch! [:resource/select % source]))
        ;; sigma itself only notices when the window changes size, not one graph in it
        sizes  (js/ResizeObserver.
                (fn []
                  (when-let [^js sigma (:sigma @state)]
                    (when (and @el (pos? (.-offsetWidth @el)) (pos? (.-offsetHeight @el)))
                      (.resize sigma)
                      (when-not (:moved? @state) (frame! state 0))
                      (.scheduleRender sigma)))))
        apply! (fn [[_ _ scene looks]]
                 (let [[scene looks] (if (:asleep? looks) [scene looks] (as-drawn state scene looks))]
                   (when-not (:asleep? looks) (show! state scene looks))
                   (when (:follow? looks) (follow! state (get-in looks [:marks :light :nodes]) (when (:choose looks) (:selected looks))))))
        ;; React takes down the whole window for an error that gets out
        safely (fn [f]
                 (try (f)
                      (catch :default e
                        (js/console.error e)
                        (dispatch! [:toast/error (str "The graph can't be drawn: " (ex-message e))]))))]
    (r/create-class
     {:display-name "graph-canvas"
      :component-did-mount
      (fn [this]
        (safely
         (fn []
           ;; filled in beforehand, sigma takes the graph in as a whole and not piece by piece
           (let [[_ _ scene looks] (r/argv this)
                 _     (swap! state assoc :redo (fn [] (safely #(apply! (r/argv this)))))
                 _     (apply show! state (as-drawn state scene looks))
                 sigma (Sigma. (:graph @state) @el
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
             ;; it has gone through everything by now
             (swap! state assoc :sigma sigma :indexed? true)
             (untangle! sigma)
             (.on sigma "afterProcess" #(swap! state assoc :indexed? true))
             (when (pos? (.-size ^js (:behind @state))) (catch-up! state))
             (.observe sizes @el)
             (some->> (:camera @state) (.setState (.getCamera sigma)))
             (.on sigma "clickNode" (fn [^js e]
                                     (let [id (.-node e)]
                                       (if (bundles/bundle? id) (safely #(open-bundle! state id)) (choose id)))))
             (.on sigma "clickStage" (fn [] (dispatch! [:resource/select nil source])))
             (apply! (r/argv this))))))
      :component-did-update (fn [this _] (safely #(apply! (r/argv this))))
      :component-will-unmount
      (fn [_]
        (.disconnect sizes)
        (some-> (:frame @state) js/cancelAnimationFrame)
        (some-> (:catching @state) js/cancelAnimationFrame)
        (js/clearTimeout (:timer @state))
        (rest! state)
        (when-let [^js sigma (:sigma @state)]
          (swap! state assoc :camera (.getState (.getCamera sigma)))
          (.kill sigma))
        (swap! state assoc :sigma nil :frame nil :catching nil :indexed? false))
      :reagent-render
      (fn [_ _ _] [:div.canvas {:ref             #(reset! el %)
                                :on-wheel        #(swap! state assoc :moved? true)
                                :on-pointer-down #(swap! state assoc :moved? true)}])})))

(defn- fit! [state]
  (some-> ^js (:sigma @state) .getCamera (.reset #js {:duration (if reduced-motion? 0 300)})))

(defn- too-much
  "Says why a graph that is to be arranged by links isn't."
  [state]
  (when-let [n (:too-many @(told state))]
    [:p.too-much {:role "status"}
     (str "Arranged by place: by links takes at most " (.toLocaleString force/most) " things, and here are "
          (.toLocaleString n) ". Use filters to show fewer.")]))

(defn- fold-button [state]
  (when (pos? (:open @(told state)))
    [:button {:title "Bundles you opened become one node again" :on-click #(fold-again! state)} "Fold again"]))

(defn about
  "A graph view about the windows in what has this `id` on the map of workspaces, with
  those and what they have to do with lit up. The same controls, of its own. `title` goes
  before those, and `over` in a corner of the graph. `source` is the panel it is in.
  That of documents is about the one you read: `selected` is that one, `choose` what clicking
  does, `here` and `all` what the buttons say and `name` what it is called."
  [id {:keys [title over many? source selected choose here all name]}]
  (r/with-let [state (fresh-state) ; its own: while a window moves there are two for it
               shown (atom nil)]
    (let [{:keys [rules hidden-kinds reach layout] :as controls} (<sub [:graph/controls id])
          ;; without any limit it is the same scene for every window, so they share a copy
          own?  (or choose reach (seq hidden-kinds) (some :on? rules))
          ;; the last one stays until the other arrives
          scene (or (when controls (<sub [:scene (if own? id :all)])) @shown)]
      (reset! shown scene)
      [:section.graph {:aria-label (or name (if many? "Graph around these windows" "Graph around this window"))}
       [controls/bar id {:title title}]
       [:div.stage
        [controls/drawer id]
        [:div.view
         (when scene
           [canvas state scene {:selected (if choose selected (<sub [:selected]))
                                :matches  (<sub [:lit])
                                :problems (<sub [:problems/shown])
                                :marks    (<sub [:marks id])
                                :source   source
                                :by       layout
                                :choose   choose
                                :follow?  true}])
         [too-much state]
         [pulses state]
         [:div.fit
          [fold-button state]
          [:button {:on-click #(do (swap! state assoc :moved? false) (frame! state 300))}
           (or here (if many? "These windows" "This window"))]
          [:button {:on-click #(do (swap! state assoc :moved? true) (frame! state 300 (keys (:places (:shown @state)))))}
           (or all "Whole graph")]]
         over]]])
    (finally (controls/close! id))))

(defn sample
  "Just a scene in a layout that was worked out elsewhere, without controls."
  [_ _]
  (let [state (fresh-state)]
    (fn [scene looks]
      [:div.view
       [canvas state scene (merge {:selected (<sub [:selected])} looks)]
       [:button.fit {:on-click #(fit! state)} "Fit to window"]])))

(def ^:private kept-ms "How long the whole graph stays at hand while filters are on." (* 10 60 1000))

(defn- keeper
  "Of the whole graph of one view. With so much in it, it takes seconds to get and to draw. So
  while filters are on it stays there out of sight, and coming back to it takes no time. After
  a while it goes, or views meant to be small would each hold on to everything."
  [state]
  (let [kept? (r/atom false)
        timer (atom nil)
        stop! #(do (js/clearTimeout @timer) (reset! timer nil))]
    {:kept?  kept?
     :stop!  stop!
     :shown! (fn [] (stop!) (when-not @kept? (reset! kept? true)))
     :away!  (fn []
               (when (and @kept? (nil? @timer))
                 (reset! timer (js/setTimeout
                                (fn []
                                  (reset! kept? false)
                                  (r/flush)
                                  ;; where things were and the camera stay
                                  (swap! state assoc :graph (MultiDirectedGraph.) :drawn nil :behind nil
                                         :folded nil :looked nil))
                                kept-ms))))}))

(defn- narrower
  "A function of the whole scene and what to narrow it by, that gives the same for the same."
  []
  (let [last (atom nil)]
    (fn [whole by]
      (let [{was :whole was-by :by left :left} @last]
        (if (and (identical? whole was) (= by was-by))
          left
          (let [left (if (and was (= by was-by)) (graphs/narrow whole by was left) (graphs/narrow whole by))]
            (reset! last {:whole whole :by by :left left})
            left))))))

(defn view
  "One graph view with its controls. `docked?` when it is in the main window, `only?`
  when no other is. The whole graph and what filters leave of it are drawn apart from each
  other, each with a camera of its own."
  [id place]
  (r/with-let [{:keys [kept? shown! away! stop!]} (keeper (state-of id))
               narrow (narrower)
               before (atom nil)] ; what filters left, until the whole graph is there
    (let [found  (<sub [:scene/part id]) ; nil until it is known
          whole? (= :whole found)
          by     (when (map? found) (:narrow found))
          whole  (when (or whole? by @kept?) (<sub [:scene :all]))
          part   (cond whole? (when-not whole @before)
                       by     (if whole (narrow whole by) @before)
                       :else  found)
          state  (state-of (if part [id :part] id))
          looks  {:selected (<sub [:selected])
                  :matches  (<sub [:lit])
                  :problems (<sub [:problems/shown])
                  :marks    (<sub [:marks id])
                  :source   (graphs/panel id)
                  :by       (:layout (<sub [:graph/controls id]))}]
      (reset! before part)
      (cond (and whole? whole) (shown!)
            part               (away!))
      [:section.graph {:aria-label (str "Graph " id)}
       [controls/bar id (assoc place :source (graphs/panel id) :on-close #(swap! states dissoc id [id :part]))]
       [:div.stage
        [controls/drawer id]
        [:div.view
         ;; an empty scene would throw away the layout, so these wait for the real one
         (when (and whole (or whole? @kept?))
           ^{:key :whole} [:div.layer {:class (when part "away")}
                           [canvas (state-of id) whole (assoc looks :asleep? (some? part))]])
         (when part
           ^{:key :part} [:div.layer [canvas state part looks]])
         [too-much state]
         [pulses state]
         [:div.fit
          [fold-button state]
          [:button {:on-click #(fit! state)} "Fit to window"]]]]])
    (finally (stop!))))
