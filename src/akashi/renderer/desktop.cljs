(ns akashi.renderer.desktop
  "Workspaces: a list for the sidebar, and a panel with a map of them all to zoom in on,
  down to what runs in a window. The map always fits, see zoom.cljs."
  (:require [akashi.desktop :as desktop]
            [akashi.graphs :as graphs]
            [akashi.renderer.graph :as graph]
            [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.zoom :as zoom]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn- go!
  "To it if it is on screen, or else brings it back."
  [{:keys [name live?]}]
  (dispatch! [(if live? :desktop/show :workspaces/open) name]))

(defn- name-form
  "Asks for a name. Escape or leaving it empty changes nothing."
  [{:keys [initial]} _]
  (let [text (r/atom (or initial ""))]
    (fn [{:keys [label button done]} on-name]
      [:form.inline
       {:on-submit   (fn [e]
                       (.preventDefault e)
                       (when-not (str/blank? @text) (on-name (str/trim @text)))
                       (reset! text "")
                       (when done (done)))
        :on-key-down #(when (and done (= "Escape" (.-key %))) (done))}
       [:input {:type "text" :aria-label label :placeholder label :value @text
                :auto-focus (some? initial) :max-length 60
                :on-change #(reset! text (.. % -target -value))}]
       [:button {:type "submit"} button]])))

(defn- add-form []
  (let [{:keys [i3?]} (<sub [:workspaces/list])]
    [name-form {:label  "New workspace"
                :button (if i3? "Add" "Save open panels")}
     #(dispatch! [:workspaces/add %])]))

(defn- status [{:keys [live? changed? resized? output]}]
  [:span.count (cond (not live?) "not open" changed? "changed" resized? "resized" :else output)])

;; --- in the sidebar ----------------------------------------------------------

(defn section []
  (when-let [{:keys [all i3?]} (<sub [:workspaces/list])]
    [:section
     [:h2.with-button [:span.grow "Workspaces"] [detach-button :desktop]]
     (when (seq all)
       [:ul.roots
        (for [{:keys [name focused? saved? live?] :as w} all]
          ^{:key name}
          [:li
           [:button.link.grow {:aria-current (when focused? "true")
                               :title        (if (or live? (not i3?)) (str "Go to " name) (str "Bring back " name))
                               :on-click     #(go! w)}
            name]
           (when saved? [status (assoc w :output nil)])
           [:span.count {:title "Windows"} (:count w)]])])
     (when-not i3? [add-form])]))

;; --- the panel ---------------------------------------------------------------

(def ^:private layouts
  [["splith" "Side by side"] ["splitv" "One below the other"]
   ["tabbed" "As tabs"] ["stacked" "As a stack"]])

(defn- tool [k label attrs]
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
  [{:keys [depth link? inside folded?] {:keys [id rel label note] :as item} :item} selected shared]
  [:div.branch {:style {:padding-left (* 14 (min 10 depth))}}
   (if (and inside (pos? inside))
     [:button.quiet.fold {:aria-expanded (not folded?) :aria-label (str "What is in " label)
                          :on-click      #(swap! folded toggle id)}
      (if folded? "▸" "▾")]
     [:span.fold])
   [:button.row {:class    [(when link? "link") (when (= id selected) "selected")]
                 :title    (str (when link? (str rel ": ")) label (when (seq note) (str "\n" note))
                                (when (and (not link?) (pos? shared)) (str "\nShared with " shared " more windows")))
                 :on-click #(dispatch! [:resource/select id])}
    [said (if link? item (assoc item :kind :process))]
    (when folded? [:span.count (str "+" inside)])]])

(defn- close-up
  "What is in a window as a tree: what runs in it, and under each process what on the
  graph that has to do with."
  [{:keys [h]} {:keys [processes links shared] :as contents} selected commands foldable?]
  (let [away? (and foldable? @tree-away?)
        lines (when-not away?
                (zoom/tree (update contents :processes
                                   (partial map #(assoc % :note (arguments (:label %) (get commands (:id %))))))
                           @folded))
        room  (max 0 (js/Math.floor (/ (- h 36) zoom/row)))
        kept  (if (< room (count lines)) (max 0 (dec room)) (count lines))]
    [:div.close-up
     (if (and (empty? processes) (empty? links))
       [:p.muted "Nothing on the graph yet about what runs in it. That takes about half a minute."]
       [:<>
        [(if foldable? :button.quiet.tree-head :p.muted.tree-head)
         (when foldable? {:aria-expanded (not away?) :on-click #(swap! tree-away? not)})
         (str (when foldable? (if away? "▸ " "▾ "))
              (count processes) (if (= 1 (count processes)) " process, " " processes, ")
              (count links) (if (= 1 (count links)) " connection" " connections"))]
        (for [{:keys [item] :as line} (take kept lines)]
          ^{:key (:id item)} [branch line selected shared])
        (when (< kept (count lines))
          [:p.count.tree-head (str "+" (- (count lines) kept) " more")])])]))

;; --- the map: frames ---------------------------------------------------------

(defn- describe [{:keys [title layout parts] :as node}]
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
       (some (fn [{:keys [id]}]
               (let [{:keys [processes links]} (get contents id)]
                 (or (= id selected) (some #(= selected (:id %)) processes) (some #(= selected (:id %)) links))))
             (desktop/leaves node))))

(defn- looks-of [{:keys [panel urgent? focused?] :as node} looks]
  [(when panel "ours") (when urgent? "urgent") (when focused? "focused") (when (touches? node looks) "touched")])

(defn- handle
  "To zoom in on something by, and to drag it to another workspace if it is a window."
  [{:keys [id parts class] :as node} {:keys [past? go-to!]}]
  (cond-> {:on-click   (fn [e] (.stopPropagation e) (go-to! id))
           :data-node  id
           :title      (str (describe node) (when (and class (not= class (:title node))) (str "\n" class)))
           :aria-label (str "Look at " (describe node))}
    (not (or parts past?)) (assoc :draggable true
                                  :on-drag-start #(.setData (.-dataTransfer %) "text/plain" id))))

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
  [{:keys [node rect graph?]} parent {:keys [contents selected commands focus small?] :as looks}]
  (let [{:keys [id parts]} node
        {:keys [x y w h]} rect
        about  (get contents id)
        close? (= id (second focus))
        known? (some #(get contents (:id %)) (desktop/leaves node))
        {:keys [text graph]}
        (if parts
          {(if (and graph? known? (<= 180 w) (<= 130 h)) :graph :text) {:x 0 :y 0 :w w :h h}}
          (zoom/beside rect {:graph? (and graph? known?) :close? close? :folded? @tree-away?
                             :lines  (+ (count (:processes about)) (count (:links about)))}))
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
                 [close-up (cond-> text (not graph) (update :h - 34)) about selected
                  (when close? commands) (boolean (and close? graph))]])])
     (when graph
       [:div.tile-part.tile-graph {:key "graph" :style (at graph)}
        [graph/about id {:title title
                         :many? (some? parts)
                         :over  (when (next (:parts of))
                                  [mini of (corner graph) (assoc looks :here here)])}]])]))

;; --- the map: workspaces -----------------------------------------------------

(defn- workspace [_ _ _]
  (let [over? (r/atom false)]
    (fn [{:keys [name live? focused? visible?] :as w} {:keys [rect small? frames]} {:keys [past? zoom!] :as looks}]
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
           :aria-label (str "Workspace " name)}
           (and live? (not past?))
           (assoc :on-drag-over  (fn [e] (.preventDefault e) (reset! over? true))
                  :on-drag-leave #(reset! over? false)
                  :on-drop       (fn [e]
                                   (.preventDefault e)
                                   (reset! over? false)
                                   (let [id (.getData (.-dataTransfer e) "text/plain")]
                                     (when (str/starts-with? id "window:")
                                       (dispatch! [:window/move id name]))))))
         [:header
          [:button.link.grow {:on-click here :title (str "Look at " name)} name]
          (when (< 130 width) [status w])]
         (into [:div.screen]
               (map (fn [{:keys [node] :as f}]
                      ^{:key (:id node)} [frame f (peek (pop (into [nil] (desktop/path tree (:id node))))) looks]))
               frames)]))))

;; --- the bar above it --------------------------------------------------------

(defn- crumbs
  "From all workspaces down to where you are, each a step back to there."
  [name path zoom!]
  (let [step (fn [label focus last?]
               (if last?
                 [:h1 {:title label} label]
                 [:button.link {:title label :on-click #(zoom! focus)} label]))]
    [:nav.crumbs {:aria-label "Zoom"}
     [step "Workspaces" nil (nil? name)]
     (when name
       (for [[i {:keys [id] :as node}] (map-indexed vector path)]
         ^{:key id}
         [:<> [:span.count "›"]
          [step (if (zero? i) name (describe node)) (if (zero? i) [name] [name id]) (= i (dec (count path)))]]))]))

(defn- workspace-tools [{:keys [name live? saved? changed? resized? panels?] :as w} i3? rename!]
  [:div.toolbar
   (when live? [tool :eye "Go there" {:on-click #(go! w)}])
   (when (or live? (not i3?))
     [tool :save (if saved? "Remember it as it is now" "Remember this workspace")
      {:disabled (and saved? i3? (not changed?) (not resized?)) :on-click #(dispatch! [:workspaces/save name])}])
   (when (and saved? (or changed? resized? (not live?)))
     [tool :restart (if live? "Put it back as remembered" "Bring it back")
      {:on-click #(dispatch! [:workspaces/open name])}])
   (when panels?
     [tool :dock "Put its panels back in the main window" {:on-click #(dispatch! [:workspaces/close name])}])
   [tool :edit "Rename" {:on-click rename!}]
   (when saved?
     [tool :trash "Forget it. Its windows stay" {:on-click #(dispatch! [:workspaces/forget name])}])
   [status w]])

(defn- window-tools [id floating? here names]
  [:div.toolbar
   [tool :eye "Go to this window" {:on-click #(dispatch! [:window/focus id])}]
   (when-not floating?
     [:<> (for [[layout label] layouts]
            ^{:key layout}
            [tool (keyword layout) (str label ", with the windows it shares its place with")
             {:on-click #(dispatch! [:window/layout id layout])}])])
   [tool :float (if floating? "Put it back among the others" "Let it float")
    {:on-click #(dispatch! [:window/float id])}]
   [tool :commit "Show it on the graph" {:on-click #(dispatch! [:resource/select id])}]
   [tool :trash "Close this window"
    {:class "danger" :on-click #(dispatch! [:command/run {:command/type :window/close :resource/id id}])}]
   [:select {:aria-label "Move to a workspace" :value ""
             :on-change  #(dispatch! [:window/move id (.. % -target -value)])}
    [:option {:value "" :disabled true} "Move to…"]
    (for [n names :when (not= n here)] ^{:key n} [:option {:value n} n])]])

(defn- bar [{:keys [i3? past? all]} [name id :as focus] zoom!]
  (r/with-let [renaming (r/atom nil)]
    (let [w      (desktop/by-name all name)
          window (when id (desktop/find-window [w] id))
          path   (when w (let [tree (desktop/tree w)] (if id (desktop/path tree id) [tree])))]
      [:header.bar-above
       [crumbs name path zoom!]
       (cond
         past?  [:p.muted "As it was at this point in time."]
         (and name (= name @renaming))
         ^{:key name} [name-form {:label "Name" :button "Rename" :initial name :done #(reset! renaming nil)}
                       (fn [to] (dispatch! [:workspaces/rename name to]) (zoom! nil))]
         window (if (:live? w)
                  [window-tools id (some #(= id (:id %)) (:floating w)) name (map :name all)]
                  [workspace-tools w i3? #(reset! renaming name)])
         id     nil ; a container, which i3 only changes through the windows in it
         w      [workspace-tools w i3? #(reset! renaming name)]
         :else  [add-form])])))

;; --- the panel ---------------------------------------------------------------

(defn- look-closer
  "Asks what the processes of the window zoomed in on were started with, again whenever
  there are others."
  [_ _]
  (let [ask! (fn [this]
               (let [[_ id processes] (r/argv this)] (dispatch! [:window/look id processes])))]
    (r/create-class
     {:display-name         "look-closer"
      :component-did-mount  ask!
      :component-did-update (fn [this old] (when (not= old (r/argv this)) (ask! this)))
      :reagent-render       (fn [_ _] nil)})))

(defn- measured
  "A ref that keeps the size of its element in `size`."
  [size]
  (let [watch (js/ResizeObserver.
               (fn [entries]
                 (let [^js box (.-contentRect (last entries))]
                   (reset! size {:w (.-width box) :h (.-height box)}))))]
    (fn [el] (if el (.observe watch el) (.disconnect watch)))))

(defn- under
  "What the pointer is on: [workspace id], the latter may be missing."
  [^js e]
  (when-let [^js w (.closest (.-target e) "[data-workspace]")]
    (let [^js node (.closest (.-target e) "[data-node]")]
      [(.. w -dataset -workspace) (some-> node .-dataset .-node)])))

(defn panel []
  (r/with-let [wanted (r/atom nil) ; [workspace id] zoomed in on, either may be missing
               size   (r/atom nil)
               ref    (measured size)
               turned (atom 0)
               zoom!  #(reset! wanted %)
               known  (atom nil) ; the workspaces, for between renders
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
                                (zoom! (zoom/in @known (zoom/closest @known @wanted) name id)))))))
               key!   (fn [^js e]
                        (when (and (= "Escape" (.-key e)) (not (.closest (.-target e) "form, .drawer"))) (out!)))
               _      (js/window.addEventListener "keydown" key!)]
    (when-let [{:keys [i3? past? all] :as shown} (<sub [:workspaces/map])]
      (let [_        (reset! known all)
            focus    (zoom/closest all @wanted)
            [_ id]   focus
            contents (<sub [:workspaces/contents])
            look     (<sub [:look])
            looks    {:focus    focus
                      :contents contents
                      :selected (<sub [:selected])
                      :commands (when (and id (not past?) (= id (:window look))) (:commands look))
                      :past?    past?
                      :zoom!    zoom!}
            places   (when @size (zoom/arrange all focus @size graphs/most))]
        [:aside.desktop
         [bar shown focus zoom!]
         (when (and (get contents id) (not past?)) [look-closer id (mapv :id (:processes (get contents id)))])
         [:div.stage-map {:ref ref :on-wheel wheel!}
          (cond
            (empty? all) [:p.muted (if i3? "No workspaces here." "i3 isn't running here, so a workspace only remembers which panels are open.")]
            places (for [[w place] (map vector all places)]
                     ^{:key (:name w)} [workspace w place looks]))]]))
    (finally (js/window.removeEventListener "keydown" key!))))
