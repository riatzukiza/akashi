(ns akashi.renderer.walk
  "What an agent shows you: the guide, with what it writes and where you answer, and a window for each thing it is
  about. What it writes is only ever text: HTML and pictures in it aren't shown, and its links lead nowhere."
  (:require [akashi.renderer.documents :as documents]
            [akashi.renderer.panels :as panels]
            [akashi.renderer.prose :as prose]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn- said [text]
  (:content (prose/render text {:entry (constantly nil) :go (fn [_]) :html (fn [html] [:span html]) :picture (fn [_ text] [:span text])})))

(defn- reply []
  (r/with-let [text  (r/atom "")
               send! (fn [] (when-not (str/blank? @text) (dispatch! [:walk/answer (str/trim @text)]) (reset! text "")))]
    [:form.reply {:on-submit (fn [^js e] (.preventDefault e) (send!))}
     [:textarea {:rows 3 :aria-label "Your answer" :placeholder "Write to the agent (Ctrl+Enter sends)" :max-length 20000
                 :value       @text
                 :on-change   #(reset! text (.. % -target -value))
                 :on-key-down (fn [^js e] (when (and (= "Enter" (.-key e)) (or (.-ctrlKey e) (.-metaKey e))) (.preventDefault e) (send!)))}]
     [:button.primary {:type "submit" :disabled (str/blank? @text)} "Send"]]))

(defn- answers [all]
  (for [[n text] (map-indexed vector all)] ^{:key n} [:p.answer [:span.muted "You: "] text]))

(defn guide []
  (let [{:keys [title steps views listens?] :as walk} (<sub [:walk/guide])
        {:keys [n say choices] given :answers} (peek (vec steps))
        before (butlast steps)]
    (if-not walk
      [:aside.walk [:p.muted "This walkthrough has ended."]]
      [:aside.walk {:aria-label title}
       [:header [:h1.grow title] [:button.quiet {:on-click #(dispatch! [:walk/end])} "End"]]
       [:div.said {:tab-index 0}
        (when (seq before)
          [:details.before [:summary (str "Before this (" (count before) ")")]
           (for [{:keys [n say] given :answers} before] ^{:key n} [:section [said say] (answers given)])])
        ^{:key n} [:section {:aria-live "polite"} [said say] (answers given)]
        (when (seq views)
          [:section
           [:h2 "Beside this"]
           [:ul (for [{:keys [n label note]} views]
                  ^{:key n} [:li [:button.row {:on-click #(dispatch! [:walk/go n])}
                                  [:span.row-text label (when note [:span.place note])]]])]])]
       [:footer
        (when (and (seq choices) (empty? given))
          [:div.choices (for [c choices] ^{:key c} [:button {:on-click #(dispatch! [:walk/answer c])} c])])
        [reply]
        [:p.muted {:role "status"} (if listens? "The agent waits for your answer." "The agent is at work. It gets what you write when it looks again.")]]])))

(defn view [panel]
  (let [{:keys [label note page part visit] :as shown} (<sub [:walk/view panel])]
    (if-not shown
      [:aside.walk [:p.muted "Nothing is shown here now."]]
      [:aside.documents.walk-view {:aria-label label}
       [:header.bar-above
        [:div.name.grow [:strong label] " " [:span.muted (:folder page)]]
        (when (and page (not (str/starts-with? (:id page) "copy:")))
          [:button.quiet {:on-click #(dispatch! [:document/open (:id page) part])} "Open in Documents"])]
       (when note [:p.from-agent note])
       [:div.linked
        [:article {:aria-label label}
         (if page
           ^{:key (:id page)} [documents/middle (assoc shown :why "an agent shows it. Open it in Documents to change it")]
           ^{:key (str (:id shown) visit)} [panels/look shown])]]])))
