(ns akashi.renderer.ties
  "Which views send what you click to which inspectors, to be changed from either side:
  above a graph, and in an inspector."
  (:require [akashi.inspectors :as inspectors]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [clojure.string :as str]))

(defn- menu
  "A button with something under it, which goes away once you do something else."
  [label title & content]
  (let [close! #(.removeAttribute ^js % "open")]
    [:details.menu
     {:on-blur     (fn [^js e]
                     (when-not (.contains (.-currentTarget e) (.-relatedTarget e)) (close! (.-currentTarget e))))
      :on-key-down (fn [^js e]
                     (when (= "Escape" (.-key e))
                       (.stopPropagation e) ; on a map that would also zoom out
                       (close! (.-currentTarget e))))}
     [:summary {:title title} label]
     ;; takes the focus, or a click between two boxes would count as elsewhere
     (into [:div.menu-content {:tab-index -1}] content)]))

(defn- tie-box [label inspector source on?]
  [:label [:input {:type "checkbox" :checked on?
                   :on-change #(dispatch! [:inspector/tie inspector source (not on?)])}]
   [:span.grow label]])

(defn of-view
  "For above a graph: the inspectors that what you click in it goes to."
  [source]
  (when-let [{:keys [all]} (<sub [:inspectors])]
    (let [tied (filter #(contains? (:from %) source) all)]
      [menu (str "Inspectors (" (count tied) ")") "Where to show what you click here"
       (when (seq all)
         [:ul
          (for [{:keys [id from held?]} all]
            ^{:key id}
            [:li [tie-box (str (inspectors/title id) (when held? ", held")) id source (contains? from source)]
             [:button.quiet {:aria-label (str "Remove " (inspectors/title id)) :title "Remove this inspector"
                             :on-click   #(dispatch! [:inspector/remove id])} "×"]])])
       [:button {:on-click #(dispatch! [:inspector/add source])} "New inspector"]])))

(defn- from-text [from sources]
  (let [names (keep (fn [[panel name]] (when (contains? from panel) name)) sources)]
    (cond (empty? names)                    "From nowhere"
          (= (count names) (count sources)) "From everywhere"
          (< 2 (count names))               (str "From " (count names) " views")
          :else                             (str "From " (str/join " and " names)))))

(defn of-inspector
  "The line at the top of an inspector: which one it is and what it shows things from."
  [id showing?]
  (when-let [{:keys [all sources]} (<sub [:inspectors])]
    (when-let [{:keys [from held?]} (some #(when (= id (:id %)) %) all)]
      [:div.ties
       [:strong (inspectors/title id)]
       [menu (from-text from sources) "Which views it shows things from"
        [:ul (for [[panel name] sources]
               ^{:key panel} [:li [tie-box name id panel (contains? from panel)]])]
        [:button {:on-click #(dispatch! [:inspector/remove id])} "Remove this inspector"]]
       [:span.grow]
       (when showing?
         [:button.quiet {:aria-pressed held? :title "Keep showing this, whatever you click elsewhere"
                         :on-click     #(dispatch! [:inspector/hold id (not held?)])}
          (if held? "Held" "Hold")])
       [detach-button (inspectors/panel id)]
       (when showing?
         [:button.quiet {:aria-label "Close" :title "Show nothing"
                         :on-click   #(dispatch! [:resource/select nil (inspectors/panel id)])} "×"])])))
