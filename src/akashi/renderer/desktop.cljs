(ns akashi.renderer.desktop
  "Workspaces: a list for the sidebar, and a panel with a map of them all to zoom in on,
  down to what runs in a window. The map itself is in tiles.cljs."
  (:require [akashi.desktop :as desktop]
                        [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.ties :as ties]
            [akashi.renderer.tiles :as tiles :refer [tool]]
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

;; --- the bar above it --------------------------------------------------------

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
   [tool :commit "Show it on the graph" {:on-click #(dispatch! [:resource/select id :desktop])}]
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
       [tiles/crumbs "Workspaces" name path zoom!]
       [ties/of-view :desktop]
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

(defn panel []
  (r/with-let [wanted (r/atom nil)] ; [workspace id] zoomed in on, either may be missing
    (when-let [{:keys [i3? past? all] :as shown} (<sub [:workspaces/map])]
      (let [focus    (zoom/closest all @wanted)
            [_ id]   focus
            contents (<sub [:workspaces/contents])
            look     (<sub [:look])]
        [:aside.desktop
         [bar shown focus #(reset! wanted %)]
         (when (and (get contents id) (not past?)) [look-closer id (mapv :id (:processes (get contents id)))])
         [tiles/stage
          {:wanted wanted :all all :focus focus
           :empty  (if i3? "No workspaces here." "i3 isn't running here, so a workspace only remembers which panels are open.")
           :looks  (cond-> {:contents contents
                            :selected (<sub [:selected])
                            :commands (when (and id (not past?) (= id (:window look))) (:commands look))
                            :source   :desktop
                            :noun     "Workspace "
                            :nothing  "Nothing on the graph yet about what runs in it. That takes about half a minute."
                            :status   (fn [w] [status w])}
                     (not past?)
                     (assoc :drag  :id
                            :drop! (fn [id [name]]
                                     (when (str/starts-with? id "window:") (dispatch! [:window/move id name])))))}]]))))
