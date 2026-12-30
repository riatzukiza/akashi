(ns akashi.renderer.desktop
  "Workspaces: a list for the sidebar, and a panel with a map of them all to zoom in on,
  down to what runs in a window. The map always fits, see zoom.cljs."
  (:require [akashi.desktop :as desktop]
            [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.kinds :as kinds]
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

(defn section [detach-button]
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

(defn- as-process [p] (assoc p :kind :process))

(defn- inside
  "As much as there is room for of what is in a window, as big as it fits."
  [size {:keys [processes links]} {:keys [line rows cols more] p :processes l :links} selected]
  (when (pos? rows)
    [:div.inside {:style {:grid-template-rows    (str "repeat(" rows ", " line "px)")
                          :grid-template-columns (str "repeat(" cols ", minmax(0, 1fr))")}}
     (for [{:keys [id depth] :as item} (concat (map as-process (take p processes)) (take l links))]
       ^{:key id}
       [:span.row {:class (when (= id selected) "selected")
                   :style {:padding-inline-start (str (* 0.5 line (min 5 (or depth 0))) "px")}}
        [said item]])
     (when (pos? more) [:span.row.count (str "+" more)])]))

(defn- arguments
  "A command line without the program, when that is what the process is called anyway."
  [label command]
  (when command
    (let [[program more] (str/split command #"\s+" 2)]
      (if (= label (last (str/split program #"/"))) more command))))

(defn- close-up
  "A window from up close: the tree of what runs in it, and lines to what on the graph
  that has to do with. Click any of it to see it there."
  [{:keys [w h]} {:keys [processes links shared] :as contents} selected commands]
  (let [size  {:w (- w 28) :h (- h 20)}
        {:keys [line nodes edges more end]} (zoom/diagram size contents)]
    [:div.close-up {:style {:font-size (str (max 11.5 (min 15 (* 0.36 line))) "px")}}
     (if (and (empty? processes) (empty? links))
       [:p.muted "Nothing on the graph yet about what runs in it. That takes about half a minute."]
       [:<>
        [:svg {:width (:w size) :height (:h size) :aria-hidden true}
         (for [{[x1 y1] :from [x2 y2] :to :keys [link?]} edges
               :let [half (/ (+ x1 x2) 2)]]
           ^{:key (str x1 "," y1 "," x2 "," y2)}
           [:path {:class (when link? "link")
                   :d     (if link?
                            (str "M" x1 " " y1 "C" half " " y1 " " half " " y2 " " x2 " " y2)
                            (str "M" x1 " " y1 "V" y2 "H" x2))}])]
        (for [{:keys [link? x y w h] {:keys [id rel label] :as item} :item} nodes
              :let [item (if link? item (assoc (as-process item) :note (arguments label (get commands id))))]]
          ^{:key id}
          [:button.node {:class    [(when link? "link") (when (= id selected) "selected")]
                         :style    {:left x :top y :width w :height h}
                         :title    (str (when link? (str rel ": ")) label (when (:note item) (str "\n" (:note item)))
                                        (when (and (not link?) (pos? shared)) (str "\nShared with " shared " more windows")))
                         :on-click #(dispatch! [:resource/select id])}
           [said item]])
        (when (pos? more)
          [:span.count.rest {:style {:left (:x end) :top (:y end)}} (str "+" more " more")])])]))

(defn- tile
  [{:keys [window rect floating? away?]} {:keys [contents selected commands close? small? past? zoom-in!]}]
  (let [{:keys [id title class panel urgent? focused?]} window
        {:keys [x y w h]} rect
        about    (get contents id)
        touches? (and selected (or (= id selected)
                                   (some #(= selected (:id %)) (concat (:processes about) (:links about)))))
        ;; tall and thin, as on a full workspace: the same thing, but sideways
        turned?  (and (< w 80) (> h (* 2 w)))
        area     (if turned? {:w h :h w} {:w w :h h})
        plan     (when-not (or small? away? close?)
                   (zoom/fit {:w (- (:w area) 14) :h (:h area)} (count (:processes about)) (count (:links about))))]
    [:div.tile
     (cond->
      {:data-window id
       :class       [(when panel "ours") (when urgent? "urgent") (when focused? "focused")
                     (when floating? "afloat") (when touches? "touched")]
       :style       {:left x :top y :width w :height h}
       :title       (when-not close? (str title (when (and class (not= class title)) (str "
" class))))
       :aria-hidden (when away? true)}
       (not (or close? away?)) (assoc :role "button" :tab-index 0 :aria-label (str "Look at " title)
                                      :on-click    (fn [e] (.stopPropagation e) (zoom-in! id))
                                      :on-key-down #(when (= "Enter" (.-key %)) (.stopPropagation %) (zoom-in! id)))
       (not (or close? past?)) (assoc :draggable true
                                      :on-drag-start #(.setData (.-dataTransfer %) "text/plain" id)))
     (cond
       close?                    [close-up rect about selected commands]
       (and (< 18 w) (< 14 h))
       [:div.tile-text {:class [(when turned? "turned") (when small? "small")]
                        :style (cond-> {:inline-size (:w area) :block-size (:h area)}
                                 plan (assoc "--line" (str (:line plan) "px")))}
        [:div.tile-title title]
        (when plan [inside area about plan selected])])]))

(defn- frame [{:keys [rect frame]}]
  (let [{:keys [x y w h]} rect]
    [:div.frame {:class frame :style {:left x :top y :width w :height h}}]))

;; --- the map: workspaces -----------------------------------------------------

(defn- workspace [_ _ _]
  (let [over? (r/atom false)]
    (fn [{:keys [name live? focused? visible?] :as w} {:keys [rect small? placed]}
         {:keys [level past? zoom!] :as looks}]
      (let [{:keys [x y h] width :w} rect
            here    #(zoom! [name])
            open?   (and level (not small?))]
        [:section.workspace
         (cond->
          {:data-workspace name
           :class      [(when focused? "current") (when visible? "visible") (when-not live? "closed")
                        (when @over? "over")]
           :style      {:left x :top y :width width :height h}
           :aria-label (str "Workspace " name)}
           (not open?) (assoc :on-click here)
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
          [:button.link.grow {:on-click (fn [e] (.stopPropagation e) (here)) :title (str "Look at " name)} name]
          (when (< 130 width) [status w])]
         (into [:div.screen]
               (map (fn [{:keys [window] :as p}]
                      (if window
                        ^{:key (:id window)}
                        [tile p (assoc looks :small? small? :close? (and (= 2 level) (not small?))
                                       :zoom-in! (if open? #(zoom! [name %]) here))]
                        ^{:key (str "frame" (:rect p))} [frame p])))
               placed)]))))

;; --- the bar above it --------------------------------------------------------

(defn- crumbs [focus title zoom!]
  (let [[name id] focus]
    [:nav.crumbs {:aria-label "Zoom"}
     (if name
       [:button.link {:on-click #(zoom! nil)} "Workspaces"]
       [:h1 "Workspaces"])
     (when name
       [:<> [:span.count "›"]
        (if id [:button.link {:on-click #(zoom! [name])} name] [:h1 name])])
     (when id [:<> [:span.count "›"] [:h1.grow {:title title} title]])]))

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
          window (when id (desktop/find-window [w] id))]
      [:header.bar-above
       [crumbs focus (:title window) zoom!]
       (cond
         past?  [:p.muted "As it was at this point in time."]
         (and name (= name @renaming))
         ^{:key name} [name-form {:label "Name" :button "Rename" :initial name :done #(reset! renaming nil)}
                       (fn [to] (dispatch! [:workspaces/rename name to]) (zoom! nil))]
         window (if (:live? w)
                  [window-tools id (some #(= id (:id %)) (:floating w)) name (map :name all)]
                  [workspace-tools w i3? #(reset! renaming name)])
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
  "What the pointer is on, as a focus."
  [^js e]
  (when-let [^js w (.closest (.-target e) "[data-workspace]")]
    (let [^js tile (.closest (.-target e) "[data-window]")]
      (cond-> [(.. w -dataset -workspace)] tile (conj (.. tile -dataset -window))))))

(defn panel []
  (r/with-let [wanted (r/atom nil) ; [workspace window-id] zoomed in on, either may be missing
               size   (r/atom nil)
               ref    (measured size)
               turned (atom 0)
               zoom!  #(reset! wanted %)
               out!   #(swap! wanted (fn [focus] (when (next focus) (pop focus))))
               wheel! (fn [^js e]
                        ;; one step per turn: a touchpad sends dozens of these
                        (let [now (js/performance.now)]
                          (when (and (< 350 (- now @turned)) (< 3 (js/Math.abs (.-deltaY e))))
                            (reset! turned now)
                            (if (pos? (.-deltaY e))
                              (out!)
                              (when-let [[name id] (under e)]
                                (zoom! (if (and id (= name (first @wanted))) [name id] [name])))))))
               key!   (fn [^js e]
                        (when (and (= "Escape" (.-key e)) (not (.closest (.-target e) "form"))) (out!)))
               _      (js/window.addEventListener "keydown" key!)]
    (when-let [{:keys [i3? past? all] :as shown} (<sub [:workspaces/map])]
      (let [focus    (zoom/closest all @wanted)
            [_ id]   focus
            contents (<sub [:workspaces/contents])
            look     (<sub [:look])
            looks    {:level    (count focus)
                      :contents contents
                      :selected (<sub [:selected])
                      :commands (when (and id (not past?) (= id (:window look))) (:commands look))
                      :past?    past?
                      :zoom!    zoom!}
            places   (when @size (zoom/arrange all focus @size))]
        [:aside.desktop
         [bar shown focus zoom!]
         (when (and id (not past?)) [look-closer id (mapv :id (:processes (get contents id)))])
         [:div.stage-map {:ref ref :on-wheel wheel!}
          (cond
            (empty? all) [:p.muted (if i3? "No workspaces here." "i3 isn't running here, so a workspace only remembers which panels are open.")]
            places (for [[w place] (map vector all places)]
                     ^{:key (:name w)} [workspace w place (update looks :level #(when (pos? %) %))]))]]))
    (finally (js/window.removeEventListener "keydown" key!))))
