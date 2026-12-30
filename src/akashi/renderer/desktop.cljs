(ns akashi.renderer.desktop
  "Workspaces: a list for the sidebar, and a panel with a map of each to arrange them by."
  (:require [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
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

(defn- tile [picked {:keys [id title class panel urgent? focused?]}]
  [:button.tile {:class         [(when panel "ours") (when urgent? "urgent") (when focused? "focused")]
                 :aria-pressed  (= id @picked)
                 :title         (str title (when class (str "\n" class)))
                 :draggable     true
                 :on-drag-start #(.setData (.-dataTransfer %) "text/plain" id)
                 :on-double-click #(dispatch! [:window/focus id])
                 :on-click      #(swap! picked (fn [now] (when (not= now id) id)))}
   title])

(defn- area
  "A container as a box with its parts laid out as they are on screen."
  [picked {:keys [layout parts share] :as node}]
  [:div.area {:style {:flex-grow (or share 1)}}
   (if parts
     (into [:div.parts {:class layout :title (str (second (some #(when (= layout (first %)) %) layouts)))}]
           (map (fn [part] ^{:key (or (:id part) (pr-str (map :id (tree-seq :parts :parts part))))}
                  [area picked part]))
           parts)
     [tile picked node])])

(defn- window-tools [id floating? here names]
  [:div.window-tools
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
     {:class "danger" :on-click #(dispatch! [:command/run {:command/type :window/close :resource/id id}])}]]
   [:select {:aria-label "Move to a workspace" :value ""
             :on-change  #(dispatch! [:window/move id (.. % -target -value)])}
    [:option {:value "" :disabled true} "Move to…"]
    (for [n names :when (not= n here)] ^{:key n} [:option {:value n} n])]])

(defn- screen
  "The map of one workspace. Windows can be dropped on it."
  [picked name names]
  (r/with-let [over? (r/atom false)]
    (let [{:keys [tiled floating]} (get (<sub [:workspaces/windows]) name)
          float? (some #(= @picked (:id %)) floating)
          here?  (or float? (some #(= @picked (:id %)) (tree-seq :parts :parts tiled)))]
      [:<>
       [:div.screen {:class         (when @over? "over")
                     :on-drag-over  (fn [e] (.preventDefault e) (reset! over? true))
                     :on-drag-leave #(reset! over? false)
                     :on-drop       (fn [e]
                                      (.preventDefault e)
                                      (reset! over? false)
                                      (let [id (.getData (.-dataTransfer e) "text/plain")]
                                        (when (str/starts-with? id "window:")
                                          (dispatch! [:window/move id name]))))}
        (if tiled [area picked tiled] [:p.muted "Nothing here"])]
       (when (seq floating)
         [:div.floating (for [w floating] ^{:key (:id w)} [tile picked w])])
       (when (and @picked here?) [window-tools @picked float? name names])])))

(defn- workspace [_ _ _ _]
  (let [renaming? (r/atom false)]
    (fn [picked {:keys [name live? saved? changed? resized? focused? panels?] :as w} names i3?]
      [:section.workspace {:class (when focused? "current") :aria-label (str "Workspace " name)}
       (if @renaming?
         [name-form {:label "Name" :button "Rename" :initial name :done #(reset! renaming? false)}
          #(dispatch! [:workspaces/rename name %])]
         [:header
          [:button.link.grow {:title (if live? "Go there" "Bring it back") :on-click #(go! w)}
           name]
          [status w]
          (when (or live? (not i3?))
            [tool :save (if saved? "Remember it as it is now" "Remember this workspace")
             {:disabled (and saved? i3? (not changed?) (not resized?)) :on-click #(dispatch! [:workspaces/save name])}])
          (when (and saved? (or changed? resized? (not live?)))
            [tool :restart (if live? "Put it back as remembered" "Bring it back")
             {:on-click #(dispatch! [:workspaces/open name])}])
          (when panels?
            [tool :dock "Put its panels back in the main window" {:on-click #(dispatch! [:workspaces/close name])}])
          [tool :edit "Rename" {:on-click #(reset! renaming? true)}]
          (when saved?
            [tool :trash "Forget it. Its windows stay" {:on-click #(dispatch! [:workspaces/forget name])}])])
       (when live? [screen picked name names])])))

(defn desktop []
  (r/with-let [picked (r/atom nil)]
    (when-let [{:keys [i3? all]} (<sub [:workspaces/list])]
      [:aside.desktop
       [:header [:h1 "Workspaces"]]
       (when-not i3?
         [:p.muted "i3 isn't running here, so a workspace only remembers which panels are open."])
       (for [{:keys [name] :as w} all]
         ^{:key name} [workspace picked w (map :name all) i3?])
       [add-form]])))
