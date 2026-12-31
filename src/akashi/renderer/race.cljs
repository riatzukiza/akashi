(ns akashi.renderer.race
  "The scoreboard of Race to Zero, and what is on its way there. Drawn the same as on the
  graph: filled with solid lines is verified, hollow with dashed lines is only a claim."
  (:require [akashi.race :as race]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn section []
  (when-let [{:keys [review local]} (<sub [:race/totals])]
    [:section
     [:h2.with-button [:span.grow "Race to Zero"] [detach-button :race]]
     [:p.muted (str review " in review" (when (pos? local) (str ", " local " only here")))]]))

(defn- select! [id] (dispatch! [:resource/select id :race]))
(defn- number [n] (if n (.toLocaleString n) "?"))
(defn- percent [x] (str "−" (.toFixed (* 100 x) 1) "%"))
(defn- ago [at] (when (and at (pos? at)) (facts/ago at (js/Date.now))))

(def ^:private standings
  {:leads   ["ok" "would take the record"]
   :second  ["busy" "another claim is as good or better"]
   :unknown ["off" "cost not known"]
   :behind  ["off" "doesn't beat the record"]})

(defn- stage [{:keys [state review]}]
  (case state
    "open"   (or review "in review")
    "staged" "only files so far"
    "on a local branch"))

;; --- a case, as a chain of records and the claims to the next -----------------

(defn- point [{:keys [x y claim? standing selected?] {:keys [id label by cost yours? at] :as s} :of}]
  [:g.point {:class     [(if claim? "claim" "verified") (when standing (name standing))
                         (when yours? "yours") (when selected? "selected")]
             :transform (str "translate(" x " " y ")") :role "button" :tab-index 0
             :aria-label (str label ", " (if claim? "unverified claim" "verified"))
             :on-click  #(select! id)
             :on-key-down #(when (= "Enter" (.-key %)) (select! id))}
   [:title (str label "\n" (if claim? (str "Unverified: " (stage s) ", " (second (standings standing))) "Verified")
                "\n" by (when at (str ", " (.toLocaleString (js/Date. at)))))]
   [:circle.reach {:r 13}]
   [:circle {:r 5.5}]
   [:text {:x 0 :y -10 :text-anchor "middle"} (number cost)]])

(defn- chain
  "The last `most` records of a case and the claims to be the next. `tall?` puts what costs less lower."
  [{:keys [steps claims reference baseline]} {:keys [most tall? selected]}]
  (let [shown  (vec (take-last most steps))
        hidden (- (count steps) (count shown))
        gap    58
        origin {:cost (if (pos? hidden) (:from (first shown)) (or reference baseline))}
        height (if tall? 150 (+ 14 (* 30 (max 1 (count claims)))))
        costs  (keep :cost (concat [origin] shown claims))
        [lo hi] [(reduce min costs) (reduce max costs)]
        at     (fn [{:keys [cost]}] (if (and tall? (< lo hi))
                                      (+ 24 (* (- height 40) (/ (- hi (or cost hi)) (- hi lo))))
                                      (/ (+ 12 height) 2)))
        xs     (fn [i] (+ 26 (* gap i)))
        spots  (into [{:x (xs 0) :y (at origin)}]
                     (map-indexed (fn [i s] {:x (xs (inc i)) :y (at s) :of s})) shown)
        end    (peek spots)
        ends   (map-indexed (fn [i c] {:x (+ (:x end) (* gap (if tall? (+ 1 (* 0.8 i)) 1.3)))
                                       :y (if tall? (at c) (+ 28 (* 30 i)))
                                       :of c :claim? true :standing (:standing c)})
                            claims)
        width  (+ 34 (reduce max (map :x (concat spots ends))))]
    [:svg.chain {:width width :height height :role "group" :aria-label "Records, and claims to the next"}
     (for [[i [a b]] (map-indexed vector (partition 2 1 spots))]
       ^{:key i} [:path.link.verified {:d (str "M" (:x a) " " (:y a) "L" (:x b) " " (:y b))}])
     (for [{:keys [x y standing of]} ends :let [mid (/ (+ (:x end) x) 2)]]
       ^{:key (:id of)} [:path.link.claim {:class (name standing)
                                           :d (str "M" (:x end) " " (:y end) "C" mid " " (:y end) " " mid " " y " " x " " y)}])
     (let [{:keys [x y]} (first spots)]
       [:g.point.start {:transform (str "translate(" x " " y ")")}
        [:title (if (pos? hidden) (str hidden " earlier records") "The reference that the race came with")]
        [:rect {:x -3.5 :y -3.5 :width 7 :height 7}]
        [:text {:x 0 :y -10 :text-anchor "middle"} (number (:cost origin))]])
     (for [{:keys [of] :as p} (concat (rest spots) ends)]
       ^{:key (:id of)} [point (assoc p :selected? (= selected (:id of)))])]))

(defn- legend []
  [:p.legend.muted
   [:svg {:width 34 :height 12} [:path.link.verified {:d "M0 6H22"}] [:g.point.verified {:transform "translate(26 6)"} [:circle {:r 5}]]]
   "verified and merged"
   [:svg {:width 34 :height 12} [:path.link.claim {:d "M0 6H22"}] [:g.point.claim {:transform "translate(26 6)"} [:circle {:r 5}]]]
   "unverified claim"])

;; --- what is on its way --------------------------------------------------------

(defn- claim-line [{:keys [id by cost pr standing yours?] :as claim} to-beat]
  (let [[tone why] (standings standing)]
    [:li
     [:button.link {:on-click #(select! id)} by (when yours? " (you)")]
     [:span.count (cond (and cost to-beat (< cost to-beat)) (str "−" (number (- to-beat cost)))
                        cost (number cost))]
     [:span {:class tone} why]
     [:span.count (stage claim)]
     (when pr [:button.link.count {:on-click #(select! (race/pr-id pr))} (str "#" pr)])
     (when-let [t (ago (:at claim))] [:span.count t])]))

(defn- contested [{:keys [cases selected]}]
  (r/with-let [behind? (r/atom false)]
    (let [live   #(filterv (fn [c] (not= :behind (:standing c))) (:claims %))
          hidden (reduce + (map #(- (count (:claims %)) (count (live %))) cases))
          rank   (fn [c] [(if (some #(= "open" (:state %)) (:claims c)) 0 1) (- (reduce max 0 (keep :at (:claims c))))])
          shown  (->> cases
                      (map #(cond-> % (not @behind?) (assoc :claims (live %))))
                      (filter (comp seq :claims))
                      (sort-by rank))]
      [:section.contested
       [:h2 "Unverified claims"]
       [legend]
       (if (empty? shown)
         [:p.muted "Nothing is waiting: every solution known here that beats a record was merged."]
         [:ul
          (for [{:keys [id label title claims to-beat] :as c} shown]
            ^{:key id}
            [:li.contest {:class (when (= id selected) "selected")}
             [:div.names [:button.link {:on-click #(select! id)} [:strong label]]
              [:div.count.row-text {:title title} title]]
             [chain c {:most 2 :selected selected}]
             [:ul.claims (for [claim claims] ^{:key (:id claim)} [claim-line claim to-beat])]])])
       (when (pos? hidden)
         [:button.quiet {:aria-pressed @behind? :on-click #(swap! behind? not)}
          (str (if @behind? "Hide" "Show") " " hidden " that no longer " (if (= 1 hidden) "beats" "beat") " the record")])])))

;; --- who and what --------------------------------------------------------------

(defn- people [people]
  [:section
   [:h2 {:title "100 points per proved step, as on the site. What it gives for assists, reproductions and bugs isn't counted here."}
    "Scoreboard"]
   [:table
    [:thead [:tr [:th "Who"] [:th "Points"] [:th "Proved"] [:th "Records held"] [:th "In review"]]]
    [:tbody
     (for [{:keys [login yours? points proved records claims last]} people]
       ^{:key login}
       [:tr {:class (when yours? "yours")}
        [:td [:button.link {:title (when-let [t (ago last)] (str "Last merged " t))
                            :on-click #(select! (str "person:" (str/lower-case login)))}
              login (when yours? " (you)")]]
        [:td (number points)] [:td (number proved)] [:td (number records)]
        [:td (if (pos? claims) [:span.claimed (str "+" claims)] "")]])]]])

(defn- recent [steps]
  [:section
   [:h2 "Latest records"]
   [:ul.latest
    (for [{:keys [id case case-id from cost by yours? at]} steps]
      ^{:key id}
      [:li
       [:button.link {:on-click #(select! case-id)} [:strong case]]
       [:button.link.count {:on-click #(select! id)} (number from) " → " (number cost)]
       [:span.grow {:class (when yours? "ok")} by]
       [:span.count (ago at)]])]])

(defn- close-up
  "The whole history of the case that is selected, or that a selected solution is about."
  [{:keys [id label title unit steps claims to-beat baseline reference optimal? saved record] :as c} selected]
  [:section.one-case
   [:header
    [:h2 [:button.link {:on-click #(select! id)} [:strong label]] " " title]
    [:p.muted
     (str/join " · " (remove nil? [unit (str "baseline " (number baseline)) (str "reference " (number reference))
                                   (when record (str "record " (number (:cost record)) " by " (:by record)))
                                   (when saved (percent saved))
                                   (when optimal? "proven optimal")
                                   (str (count steps) (if (= 1 (count steps)) " record" " records"))]))]]
   [:div.scroll [chain c {:most 200 :tall? true :selected selected}]]
   (when (seq claims)
     [:ul.claims (for [claim claims] ^{:key (:id claim)} [claim-line claim to-beat])])])

(def ^:private page 100)

(defn- standings-view [_]
  (r/with-let [k (r/atom :all) text (r/atom "") most (r/atom page)]
    (fn [{:keys [cases selected]}]
      (let [found (race/pick cases @k @text)]
        [:div.standings
         [:div.toolbar
          (for [[id label] race/filters]
            ^{:key id} [:button {:aria-pressed (= id @k) :on-click #(do (reset! k id) (reset! most page))} label])
          [:input {:type "search" :placeholder "Case, race or holder" :aria-label "Case, race or holder"
                   :value @text :on-change #(do (reset! text (.. % -target -value)) (reset! most page))}]
          [:span.count (str (count found) (if (= 1 (count found)) " case" " cases"))]]
         [:div.scroll
          [:table
           [:thead [:tr [:th "Case"] [:th "Race"] [:th "Baseline"] [:th "Reference"] [:th "Record"] [:th "Saved"] [:th "Holder"] [:th "Claim"]]]
           [:tbody
            (for [{:keys [id label title baseline reference record saved optimal? lost? claims]} (take @most found)
                  :let [{:keys [cost standing] :as claim} (first claims)]]
              ^{:key id}
              [:tr {:class [(when (= id selected) "selected") (when (:yours? record) "yours")]}
               [:td [:button.link {:on-click #(select! id)} label]]
               [:td.title {:title title} title]
               [:td (number baseline)] [:td (number reference)]
               [:td (if record [:strong (number (:cost record))] "")]
               [:td (when saved (percent saved))]
               [:td (cond optimal? [:span.done "proven optimal"]
                          record   [:<> (:by record) (when lost? [:span.warn " (you lost it)"])])]
               [:td (when claim
                      [:button.link.claimed {:class (when (= :behind standing) "off") :title (second (standings standing))
                                             :on-click #(select! (:id claim))}
                       (number cost) (when (next claims) (str " +" (dec (count claims))))])]])]]
          (when (< @most (count found))
            [:button {:on-click #(swap! most + page)} (str "Show " (min page (- (count found) @most)) " more")])]]))))

(defn- figures [{:keys [races cases proved review local optimal]}]
  [:dl.figures
   (for [[label n claim?] [["open races" races] ["open cases" cases] ["proven optimal" optimal]
                           ["verified solutions" proved] ["in review" review true] ["only here" local true]]]
     ^{:key label} [:div {:class (when claim? "claimed")} [:dd (number n)] [:dt label]])])

(defn panel []
  (r/with-let [tab (r/atom :now)]
    (let [{:keys [totals cases] :as board} (<sub [:race/board])
          selected (<sub [:selected])
          case-of  (when selected
                     (some (fn [{:keys [id steps claims] :as c}]
                             (when (or (= id selected) (some #(= selected (:id %)) steps) (some #(= selected (:id %)) claims)) c))
                           cases))]
      [:aside.desktop.race
       [:header.bar-above
        [:h1 "Race to Zero"]
        [:div.toolbar {:role "tablist"}
         (for [[k label] [[:now "Now"] [:standings "Standings"]]]
           ^{:key k} [:button {:role "tab" :aria-selected (= k @tab) :on-click #(reset! tab k)} label])]
        [:span.grow]
        (when totals [figures totals])]
       (if-not totals
         [:p.muted.nothing "Nothing yet. Add a folder with clones of race-to-zero-engine and open-algorithm-agents."]
         [:<>
          (when case-of [close-up case-of selected])
          (if (= :now @tab)
            [:div.now-in-race
             [contested {:cases cases :selected selected}]
             [:div.side [people (:people board)] [recent (:recent board)]]]
            [standings-view {:cases cases :selected (:id case-of)}])])])))
