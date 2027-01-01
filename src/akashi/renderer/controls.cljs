(ns akashi.renderer.controls
  "The controls each graph view has of its own: its name, the kinds it shows, and rules
  that filter or highlight what a DataScript query finds."
  (:require [akashi.graphs :as graphs]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.parts :refer [detach-button dot]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.ties :as ties]
            [clojure.string :as str]
            [reagent.core :as r]))

(defonce ^:private open (r/atom #{})) ; ids of the graph views with their filters open

(defn- toggle [s x] (if (contains? s x) (disj s x) (conj s x)))

(defn close! [id] (swap! open disj id))

(defn- draft-field
  "Text that counts once you leave the field or press Enter, not while half typed.
  Shift+Enter starts a new line where there is room for one."
  [_ _ _]
  (let [draft (r/atom nil)]
    (fn [tag {:keys [value] :as attrs} on-done]
      (let [done! #(when-let [text @draft]
                     (when (not= text value) (on-done text))
                     (reset! draft nil))]
        [tag (assoc attrs
                    :value       (or @draft value)
                    :on-change   #(reset! draft (.. % -target -value))
                    :on-blur     done!
                    :on-key-down (fn [^js e]
                                   (case (.-key e)
                                     "Enter"  (when-not (.-shiftKey e) (.preventDefault e) (done!))
                                     "Escape" (reset! draft nil)
                                     nil)))]))))

;; --- rules -------------------------------------------------------------------

(def ^:private does
  [[:only "Show only"] [:hide "Hide"] [:light "Spotlight"] [:color "Color"]])

(defn- amount [n what] (str (.toLocaleString n) " " what (when (not= 1 n) "s")))

(defn- outcome [{:keys [query on?]} {:keys [error nodes edges] :as found}]
  (cond
    (not on?)          nil
    error              [:p.problem {:role "alert"} error]
    (or nodes edges)   [:p.muted (str/join ", " (remove nil? [(when nodes (amount nodes "node"))
                                                              (when edges (amount edges "link"))]))]
    (str/blank? query) [:p.muted "Type a name, or a query in brackets."]
    ;; the answer is not here yet, or there is none to give
    (graphs/mentions? query '?selected) [:p.muted "Waiting for you to select something."]))

(defn- next-color [color]
  (let [i (.indexOf (to-array graphs/colors) color)]
    (nth graphs/colors (mod (inc i) (count graphs/colors)))))

(defn- rule-view [graph {:keys [id query color on?] what :does :as rule} found]
  (let [change! #(dispatch! [:rule/change graph id %])]
    [:li.rule {:class (when-not on? "idle")}
     [:div.rule-head
      [:input {:type "checkbox" :checked on? :aria-label "Use this rule"
               :on-change #(change! {:on? (not on?)})}]
      [:select {:value (name what) :aria-label "What to do with what it finds"
                :on-change #(change! {:does (keyword (.. % -target -value))})}
       (for [[k label] does] ^{:key k} [:option {:value (name k)} label])]
      (when (= :color what)
        [:button.swatch {:style {:background color} :aria-label "Next color" :title "Next color"
                         :on-click #(change! {:color (next-color color)})}])
      [:span.grow]
      [:button.quiet {:aria-label "Remove rule" :title "Remove rule"
                      :on-click #(dispatch! [:rule/remove graph id])} "×"]]
     [draft-field :textarea {:value query :rows (min 8 (max 1 (count (str/split query #"\n" -1))))
                             :spell-check false :aria-label "What to find"
                             :placeholder "readme, or [?node :resource/kind :file]"}
      #(change! {:query %})]
     [outcome rule found]]))

(defn- add-rule [graph]
  [:select {:value "" :aria-label "Add a rule"
            :on-change #(let [i (js/parseInt (.. % -target -value) 10)
                              [_ what query] (get graphs/examples i)]
                          (dispatch! [:rule/add graph (if query {:does what :query query} {})]))}
   [:option {:value "" :disabled true} "Add a rule…"]
   [:option {:value -1} "Empty rule"]
   (map-indexed (fn [i [label]] ^{:key i} [:option {:value i} label]) graphs/examples)])

(defn- vocabulary [graph]
  (let [{:keys [attrs relations]} (<sub [:graph/vocabulary])
        add! (fn [query] #(dispatch! [:rule/add graph {:query query}]))]
    [:<>
     [:p "A query is a list of Datalog clauses that DataScript answers. Call what you are looking for "
      [:code "?node"] ", or " [:code "?edge"] " for links. " [:code "?selected"]
      " is what you have selected, and " [:code "?now"] " the time shown, in ms."]
     [:h2 "Rules you can use"]
     [:ul (for [[text what] [["(has ?node :file/path \"src\")" "text matches a pattern"]
                             ["(recent ?node :file/modified 24)" "in the last 24 hours"]
                             ["(near ?a ?b)" "linked, either way"]
                             ["(close ?selected ?node)" "up to two links away, but not by way of people, repositories, categories or the history of a file"]
                             ["(plain ?x)" "not a person, repository or category; ?x must be known by then"]
                             ["(link ?edge ?from \"on\" ?to)" "one link"]
                             ["(inside ?node ?folder)" "at any depth"]
                             ["(needs ?a ?b)" "dependencies, all the way"]
                             ["(needed-by ?a ?b)" "the other way around"]
                             ["(finished ?node)" "branches that still end where a merged pull request from them did"]
                             ["(held-up-by ?pr ?node)" "open pull requests that can't be merged before this one, all the way up"]
                             ["(helper ?node)" "processes that run the same program as what started them"]
                             ["(same-work ?a ?b)" "a guess: pull requests in different repositories from branches with the same name, if it has a \"/\""]]]
            ^{:key text} [:li [:div [:code text] " " [:span.muted what]]])] ; whole, on as many lines as it takes
     [:h2 "Attributes, with an example. Click to find what has one"]
     [:ul (for [{:keys [attr count example]} attrs]
            ^{:key attr}
            [:li [:button.link {:on-click (add! (str "[?node " attr " ?value]"))} [:code (str attr)]]
             [:span.example {:title example} example] [:span.count count]])]
     [:h2 "Relations. Click to find their links"]
     [:ul (for [[rel n] relations]
            ^{:key rel}
            [:li [:button.link.grow {:on-click (add! (str "(link ?edge ?from " (pr-str rel) " ?to)"))} rel]
             [:span.count n]])]]))

(defn- help [_]
  (let [open? (r/atom false)]
    (fn [graph]
      [:details.ask {:on-toggle #(reset! open? (.. ^js % -currentTarget -open))}
       [:summary "What you can ask"]
       (when @open? [vocabulary graph])])))

(defn- rules [graph rules]
  (let [found (<sub [:graph/found graph])]
    [:section
     [:h2 "Filter and highlight"]
     [:div.rules
      (when (seq rules)
        [:ul.rules (for [{:keys [id] :as rule} rules]
                     ^{:key id} [rule-view graph rule (get found id)])])
      [add-rule graph]
      [help graph]]]))

;; --- kinds -------------------------------------------------------------------

(defn- kinds-shown [graph hidden]
  (let [few    ({"documents" :documents/kinds "discord" :discord/kinds} graph) ; these have only a few kinds to begin with
        counts (<sub [(or few :kind-counts)])]
    [:section
     [:h2 "Show"]
     [:div.actions
      (for [[label shown] (when-not few kinds/presets)
            :let [others (remove shown kinds/order)
                  only?  (= hidden (set others))]]
        ^{:key label}
        [:button {:aria-pressed only?
                  :on-click     #(dispatch! [:graph/hide graph (when-not only? others)])}
         (if only? "Show everything" label)])]
     [:ul.kinds
      (for [k kinds/order :when (or (not few) (contains? counts k))]
        ^{:key k}
        [:li
         [:label
          [:input {:type      "checkbox"
                   :checked   (not (hidden k))
                   :on-change #(dispatch! [:graph/toggle-kind graph k])}]
          [dot k]
          [:span.grow (get-in kinds/style [k :label])]
          [:span.count (get counts k 0)]]])]]))

;; --- together ----------------------------------------------------------------

(defn drawer [id]
  (when (@open id)
    (when-let [graph (<sub [:graph/controls id])]
      [:div.drawer
       [rules id (:rules graph)]
       [kinds-shown id (:hidden-kinds graph)]])))

(defn bar [id {:keys [docked? only? on-close title source]}]
  (when-let [{:keys [hidden-kinds] :as graph} (<sub [:graph/controls id])]
    (let [active (+ (count (filter :on? (:rules graph))) (if (seq hidden-kinds) 1 0))]
      [:div.bar
       (if (string? id) ; about something on the map of workspaces, which has a name already
         title
         [draft-field :input {:type "text" :value (:name graph) :aria-label "Name of this graph"}
          #(dispatch! [:graph/rename id %])])
       [:button {:aria-expanded (contains? @open id) :on-click #(swap! open toggle id)}
        (str "Filters" (when (pos? active) (str " (" active ")")))]
       (when (contains? graph :reach)
         [:select.reach {:value     (or (:reach graph) "")
                         :title     "How far from here to show things"
                         :aria-label "How far from here to show things"
                         :on-change #(dispatch! [:graph/reach id (parse-long (.. % -target -value))])}
          (for [n graphs/reaches]
            ^{:key n} [:option {:value n} (str n (if (= 1 n) " link" " links") " away")])
          [:option {:value ""} "Everything"]])
       [:select.reach {:value      (name (:layout graph :packed))
                       :title      "How to arrange things"
                       :aria-label "How to arrange things"
                       :on-change  #(dispatch! [:graph/layout id (keyword (.. % -target -value))])}
        [:option {:value "packed"} "By place"]
        [:option {:value "force"} "By links"]]
       (when source [ties/of-view source]) ; on a map that is above all of them
       [:span.grow]
       (when docked?
         [:<>
          (when (< (count (<sub [:graphs])) graphs/most)
            [:button.quiet {:aria-label "Add another graph like this one" :title "Add another graph like this one"
                            :on-click   #(dispatch! [:graph/add id])} "+"])
          (when-not only?
            [:<>
             [detach-button (graphs/panel id)]
             [:button.quiet {:aria-label "Close this graph" :title "Close this graph"
                             :on-click   #(do (on-close) (dispatch! [:graph/close id]))} "×"]])])])))
