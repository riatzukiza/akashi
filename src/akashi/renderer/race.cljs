(ns akashi.renderer.race
  "The scoreboard of Race to Zero, and what is on its way there. Drawn the same as on the
  graph: filled with solid lines is verified, hollow with dashed lines is only a claim."
  (:require [akashi.race :as race]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [cljs.reader :as reader]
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
(defn- plain "A race's title without its code, which the case beside it says already." [title]
  (str/replace (str title) #"^[A-Z]+\d+(?: v\d+)? " ""))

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

(defn- cost-at [beside? cost]
  (if beside? [:text {:x 9 :y 4} (number cost)] [:text {:x 0 :y -10 :text-anchor "middle"} (number cost)]))

(defn- origin
  "Where a chain begins: `hidden` records before the first that is shown, or none."
  [{:keys [x y cost hidden beside?]}]
  [:g.point.start {:transform (str "translate(" x " " y ")")}
   [:title (if (pos? hidden) (str hidden " earlier records") "The reference that the race came with")]
   [:rect {:x -3.5 :y -3.5 :width 7 :height 7}]
   [cost-at beside? cost]])

(defn- point [{:keys [x y claim? standing selected? beside?] {:keys [id label by cost yours? at] :as s} :of}]
  [:g.point {:class     [(if claim? "claim" "verified") (when standing (name standing))
                         (when yours? "yours") (when selected? "selected")]
             :transform (str "translate(" x " " y ")") :role "button" :tab-index 0
             :aria-label (str label ", " (if claim? "unverified claim" "verified"))
             :on-click  #(select! id)
             :on-key-down #(when (= "Enter" (.-key %)) (select! id))}
   [:title (str label "\n" (if claim? (str "Unverified: " (stage s) ", " (second (standings standing))) "Verified")
                "\n" by (when at (str ", " (.toLocaleString (js/Date. at)))))]
   [:circle.reach {:r (if beside? 9 13)}]
   [:circle {:r (if beside? 4.5 5.5)}]
   [cost-at beside? cost]])

(defn- chain
  "All records of a case and the claims to be the next. What costs less is lower."
  [{:keys [steps claims reference baseline]} selected]
  (let [gap    58
        height 118
        start  (or reference baseline)
        costs  (keep identity (cons start (map :cost (concat steps claims))))
        [lo hi] [(reduce min costs) (reduce max costs)]
        at     (fn [cost] (if (< lo hi) (+ 24 (* (- height 36) (/ (- hi (or cost hi)) (- hi lo)))) (/ height 2)))
        x      #(+ 26 (* gap %))
        spots  (into [{:x (x 0) :y (at start)}]
                     (map-indexed (fn [i s] {:x (x (inc i)) :y (at (:cost s)) :of s})) steps)
        end    (peek spots)
        ends   (map-indexed (fn [i c] {:x (+ (:x end) (* gap (+ 1 (* 0.8 i)))) :y (at (:cost c))
                                       :of c :claim? true :standing (:standing c)})
                            claims)]
    [:svg.chain {:width (+ 34 (reduce max (map :x (concat spots ends)))) :height height
                 :role "group" :aria-label "Records, and claims to the next"}
     (for [[i [a b]] (map-indexed vector (partition 2 1 spots))]
       ^{:key i} [:path.link.verified {:d (str "M" (:x a) " " (:y a) "L" (:x b) " " (:y b))}])
     (for [{:keys [x y standing of]} ends :let [mid (/ (+ (:x end) x) 2)]]
       ^{:key (:id of)} [:path.link.claim {:class (name standing)
                                           :d (str "M" (:x end) " " (:y end) "C" mid " " (:y end) " " mid " " y " " x " " y)}])
     [origin (assoc (first spots) :cost start :hidden 0)]
     (for [{:keys [of] :as p} (concat (rest spots) ends)]
       ^{:key (:id of)} [point (assoc p :selected? (= selected (:id of)))])]))

(def ^:private row "How high a line with a claim is, in the style too." 26)

(defn- track
  "The last two records of a case, and the claims to be the next below each other. `digits` is how
  long costs are written, the same for all cases, so that they line up."
  [{:keys [steps claims reference baseline]} {:keys [digits selected]}]
  (let [shown  (vec (take-last 2 steps))
        hidden (- (count steps) (count shown))
        text   (+ 11 (* 7 digits)) ; from the middle of a point to the end of its cost
        x      #(+ 6 (* (+ text 22) %))
        y      (/ (* row (count claims)) 2)
        spots  (map-indexed (fn [i s] {:x (x (+ i (- 2 (count shown)))) :y y :of s :beside? true})
                            (cons {:cost (if (pos? hidden) (:from (first shown)) (or reference baseline))} shown))
        from   (+ text (:x (last spots)))
        ends   (map-indexed (fn [i c] {:x (x 3) :y (* row (+ 0.5 i)) :of c :claim? true :beside? true :standing (:standing c)}) claims)]
    [:svg.chain {:width (+ text (x 3)) :height (* row (count claims)) :role "group" :aria-label "Records, and claims to the next"}
     (for [[i [a b]] (map-indexed vector (partition 2 1 spots))]
       ^{:key i} [:path.link.verified {:d (str "M" (+ text (:x a)) " " y "H" (- (:x b) 7))}])
     (for [{to :y :keys [x standing of]} ends :let [x (- x 7) mid (/ (+ from x) 2)]]
       ^{:key (:id of)} [:path.link.claim {:class (name standing) :d (str "M" from " " y "C" mid " " y " " mid " " to " " x " " to)}])
     [origin (assoc (first spots) :cost (:cost (:of (first spots))) :hidden hidden)]
     (for [{:keys [of] :as p} (concat (rest spots) ends)]
       ^{:key (:id of)} [point (assoc p :selected? (= selected (:id of)))])]))

(defn- legend []
  [:span.legend.count
   [:svg {:width 28 :height 12} [:path.link.verified {:d "M0 6H17"}] [:g.point.verified {:transform "translate(21 6)"} [:circle {:r 4.5}]]]
   "merged"
   [:svg {:width 28 :height 12} [:path.link.claim {:d "M0 6H17"}] [:g.point.claim {:transform "translate(21 6)"} [:circle {:r 4.5}]]]
   "only a claim"])

;; --- what is on its way --------------------------------------------------------

(defn- claim-line
  "Who claims what, and how far it is. Most claims would take the record, so only `full?` says so."
  [{:keys [id by cost pr standing yours?] :as claim} to-beat full?]
  (let [[tone why] (standings standing)]
    [:li
     [:span.less {:class tone :title why}
      (cond (and cost to-beat (< cost to-beat)) (str "−" (number (- to-beat cost)))
            cost (number cost))]
     [:button.link.who {:on-click #(select! id)} by (when yours? " (you)")]
     (when (or full? (not= :leads standing)) [:span.why {:class tone :title why} why])
     [:span.count.stage (stage claim)]
     [:span.count.pr (when pr [:button.link.count {:on-click #(select! (race/pr-id pr))} (str "#" pr)])]
     [:span.count.age (ago (:at claim))]]))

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
       [:div.head
        [:h2 "Unverified claims"]
        [legend]
        (when (pos? hidden)
          [:button.quiet {:aria-pressed @behind? :on-click #(swap! behind? not) :title "Claims that no longer beat the record"}
           (str (if @behind? "Hide " "Show ") hidden " overtaken")])]
       (if (empty? shown)
         [:p.muted "Nothing is waiting: every solution known here that beats a record was merged."]
         (let [digits (reduce max 1 (for [{:keys [steps claims reference baseline]} shown
                                          n (concat [reference baseline] (mapcat (juxt :from :cost) (take-last 2 steps)) (map :cost claims)) :when n]
                                      (count (number n))))]
           [:ul
            (for [{:keys [id label title claims to-beat] :as c} shown]
              ^{:key id}
              [:li.contest {:class (when (= id selected) "selected")}
               [:button.link {:on-click #(select! id)} [:strong label]]
               [:span.count.row-text.title {:title title} (plain title)]
               [track c {:digits digits :selected selected}]
               [:ul.claims (for [claim claims] ^{:key (:id claim)} [claim-line claim to-beat])]])]))])))

;; --- who and what --------------------------------------------------------------

(defn- people [people]
  [:section
   [:h2 {:title "100 points per proved step, as on the site. What it gives for assists, reproductions and bugs isn't counted here."}
    "Scoreboard"]
   [:table
    [:thead [:tr [:th "Who"] [:th "Points"] [:th "Proved"] [:th "Records held"] [:th "In review"]]]
    [:tbody
     (for [{:keys [login id yours? points proved records claims last]} people
           :let [about {:title (when-let [t (ago last)] (str "Last merged " t))}]]
       ^{:key login}
       [:tr {:class (when yours? "yours")}
        [:td [(if id :button.link :span) (cond-> about id (assoc :on-click #(select! id)))
              login (when yours? " (you)")]]
        [:td (number points)] [:td (number proved)] [:td (number records)]
        [:td (if (pos? claims) [:span.claimed (str "+" claims)] "")]])]]])

(defn- spent [seconds] (if (< seconds 90) (str seconds " s") (str (js/Math.round (/ seconds 60)) " min")))

(defn- tried-short [{:keys [verdict best hits runs]}]
  (case verdict
    "found better" (str "search found " (number best))
    "fell short"   (str "search only got to " (number best))
    (str hits " of " runs " runs got to the record")))

(defn- tried-text [{:keys [verdict best hits runs each seconds]}]
  (str (case verdict
         "found better"  (str "search found " (number best) " in " hits " of " runs " runs of " (spent each))
         "fell short"    (str "search only got to " (number best))
         "levelled off"  (str hits " of " runs " runs of " (spent each) " ended at the record")
         (str hits " of " runs " runs of " (spent each) " got to the record, none below"))
       ", " (spent seconds) " in all"))

(def ^:private chances
  "How often such a case fell within five hours, at seven moments in the first day and a half."
  {"good"   ["ok" "good chance" "Nobody beat its reference, though most cases of its kind were beaten. One in three of those fell within 5 hours."]
   "fair"   ["busy" "fair chance" "Large for its kind, or never beaten where that is rare. One in eight of those fell within 5 hours."]
   "slight" ["off" "slight chance" "Small, and beaten before. One in 35 of those fell within 5 hours."]
   "hardly" ["off" "hardly a chance" "Its record was found by going through all there is, or has the plan of a record elsewhere. One in 100 of those fell within 5 hours."]})

(defn- chance-of [{:keys [chance known to-beat]}]
  (cond (nil? known)      (chances chance)
        (< known to-beat) ["ok" (str known " is known") "The best cost that anyone found for this, in the races or not"]
        :else             ["off" "no better known" "It is at the best cost that anyone found for this, in the races or not"]))

(def ^:private few "Lines to begin with." 40)
(def ^:private fewer "Of those, what a narrow panel shows." 8)

(defn- prospects [_ _]
  (r/with-let [all? (r/atom false)]
    (fn [found open]
      [:section
       [:div.head
        [:h2 {:title "The most promising first, by what the history of the races says and by what was tried already. Cases that are the same but for names, prices or limits are one line, and so are those of one race that promise the same."}
         "Where to look next"]
        [:span.count (str (number open) " open cases in " (number (count found)) " lines")]]
       [:ul.transfers
        (for [[i {:keys [id label title tried worked busy? others sisters taken structure effort chance] :as c}]
              (map-indexed vector (take (if @all? 100 few) found))
              :let [[tone text why] (if (and (= 0 effort) (not= "good" chance))
                                       (if (= "fell short" (:verdict tried))
                                         ["ok" "search better" "A search didn't get to the record. The next, longer or better one went below it 7 of 24 times."]
                                         ["ok" "more to find" "Few runs of a search agreed on the best cost. The next, longer or better one went below it 17 of 40 times."])
                                       (chance-of c))]]
          ^{:key id}
          [:li {:class (when (and (<= fewer i) (not @all?)) "extra")}
           [:div
            [:button.link {:on-click #(select! id)} [:strong label]]
            (for [{:keys [id label]} sisters]
              ^{:key id} [:button.link {:title label :on-click #(select! id)} [:strong (or (second (re-find #"(-\d+)(?: v\d+)?$" label)) label)]])
            [:span.row-text.grow {:title title} (if (seq sisters) (plain title) (or structure (plain title)))]
            (if taken
              [:button.link.count {:on-click #(select! (:id taken))}
               (str (if (:yours? taken) "yours" (:by taken)) (if (= "open" (:state taken)) " in review" " only here"))]
              (if busy?
                [:span.busy {:title "A file named after it changed, or a search of it was noted, in the last half hour. See who it is before you start too."} "being worked on"]
                [:span {:class tone :title why} text]))]
           (when (or tried worked (seq others))
             [:p.muted.row-text
              (when tried [:span {:title (tried-text tried)} (tried-short tried)])
              (when (and tried worked) " · ")
              (when worked
                [:span {:title (str "Files named after it changed in " (:in worked) " since its record was set. What came of that isn't noted.")}
                 (str "worked on " (ago (:at worked)) " ago in " (str/replace (:in worked) #"^work/" ""))])
              (when (and (or tried worked) (seq others)) " · ")
              (when (seq others)
                [:<> "also "
                 (for [[i {:keys [id label]}] (map-indexed vector (take 6 others))]
                   ^{:key id} [:<> (when (pos? i) ", ") [:button.link {:on-click #(select! id)} label]])
                 (when (< 6 (count others)) (str " and " (- (count others) 6) " more"))])])])]
       (when (< fewer (count found))
         [:button.quiet {:class (when (<= (count found) few) "if-narrow") :aria-pressed @all? :on-click #(swap! all? not)}
          (if @all? "Show fewer" (str "Show " (min 100 (count found))))])])))

(def ^:private why-short
  {"same problem as" "same problem" "variant of" "other limits or prices" "same tensor as" "same tensor"
   "same shape as" "same shape" "same plan as" "same plan" "resembles" "similar plan"})

(def ^:private why
  {"same problem as" "same problem"
   "variant of"      "same problem, other limits or prices"
   "same tensor as"  "same but for which side is the output"
   "same shape as"   "same shape of problem"
   "same plan as"    "had the same plan before"
   "resembles"       "had a similar plan"})

(defn- transfers [_]
  (r/with-let [all? (r/atom false)]
    (fn [found]
      [:section
       [:h2 {:title "Cases that a case like them does better than, or has improved on since. A hint of where to look: nobody tried it. The plan is somebody's, so say whose: the races give no points for one that is only copied to the same problem."}
        "Worth trying elsewhere"]
       (if (empty? found)
         [:p.muted "Nothing now: no case like another has fallen behind it."]
         [:ul.transfers
          (for [{:keys [to from to-label from-label gain ahead here was cost at by others] kinship :why} (if @all? found (take 8 found))]
            ^{:key to}
            [:li
             [:div {:title (str (why kinship) (when by (str ", by " by)) (when (pos? others) (str ", and " others (if (= 1 others) " other case" " other cases") " too")))}
              [:button.link {:on-click #(select! to)} [:strong to-label]]
              [:span.count "from"]
              [:button.link {:on-click #(select! from)} from-label]
              (cond gain  [:span.ok (str "saves " (number gain))]
                    ahead [:span.count (str (number cost) ", not " (number here))]
                    :else [:span.count (str (number was) " → " (number cost) " since")])
              [:span.muted.row-text.grow (str/join " · " (remove nil? [by (why-short kinship)]))]
              [:span.count (ago at)]]])])
       (when (< 8 (count found))
         [:button.quiet {:aria-pressed @all? :on-click #(swap! all? not)}
          (if @all? "Show fewer" (str "Show all " (count found)))])])))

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
  [{:keys [id label title unit kind topic structure steps claims to-beat baseline reference optimal? saved record tried] :as c} selected {:keys [ways]}]
  [:section.one-case
   [:header
    [:h2 [:button.link {:on-click #(select! id)} [:strong label]] " " (plain title)]
    [:p.muted {:title unit}
     (str/join " · " (remove nil? [kind topic structure (some-> unit (str/split #" \(") first) (str "baseline " (number baseline)) (str "reference " (number reference))
                                   (when record (str "record " (number (:cost record)) " by " (:by record)))
                                   (when saved (percent saved))
                                   (when optimal? "proven optimal")
                                   (str (count steps) (if (= 1 (count steps)) " record" " records"))
                                   (when tried (tried-text tried))]))]]
   (when (seq ways)
     [:p.muted {:title "Of all records of this kind whose notes say how. Those that fell since may have been first tries."}
      "Records of this kind came from " (str/join ", " (for [{:keys [method n fell]} (take 4 ways)] (str method " (" n (when (pos? fell) (str ", " fell " fell")) ")")))])
   (when (or (seq steps) (seq claims)) [:div.scroll [chain c selected]])
   (when (seq claims)
     [:ul.claims (for [claim claims] ^{:key (:id claim)} [claim-line claim to-beat true])])])

(def ^:private page 100)

(defn- class-picker
  "`only` is an atom with the class to show alone, as [:kind or :topic, which]."
  [classes only]
  [:select {:aria-label "Kind of problem, or what it is about" :value (pr-str @only)
            :on-change #(reset! only (reader/read-string (.. % -target -value)))}
   [:option {:value "nil"} "All problems"]
   (for [[sort title] [[:kind "Kind"] [:topic "About"]]]
     ^{:key sort}
     [:optgroup {:label title}
      (for [{:keys [class cases]} (sort-by :class (classes sort))]
        ^{:key class} [:option {:value (pr-str [sort class])} (str class " (" cases ")")])])])

(defn- standings-view [_]
  (r/with-let [k (r/atom :all) text (r/atom "") most (r/atom page)]
    (fn [{:keys [cases selected classes only]}]
      (let [found (race/pick cases @k @text @only)]
        [:div.standings
         [:div.toolbar
          (for [[id label] race/filters]
            ^{:key id} [:button {:aria-pressed (= id @k) :on-click #(do (reset! k id) (reset! most page))} label])
          [class-picker classes only]
          [:input {:type "search" :placeholder "Find" :title "Case, race, holder or kind" :aria-label "Case, race, holder or kind"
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
               [:td.title {:title title} (plain title)]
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

(defn- move [{:keys [n by]}]
  (when n [:span {:class (when (< n 5) "count") :title (str "In the middle of " n (if (= 1 n) " record" " records"))} (str "−" by "%")]))

(defn- classes-view
  "How each class is doing, and what has worked there. `show!` is told which one to list."
  [_]
  (r/with-let [sort (r/atom :kind)]
    (fn [{:keys [classes show!]}]
      [:div.standings.classes
       [:div.toolbar
        (for [[k label] [[:kind "Kind of problem"] [:topic "What it is about"]]]
          ^{:key k} [:button {:aria-pressed (= k @sort) :on-click #(reset! sort k)} label])
        [:span.count (let [all (classes @sort)] (str (reduce + (map :told all)) " of " (reduce + (map :steps all)) " records say how they were found"))]]
       [:div.scroll
        [:table
         [:thead [:tr [:th (if (= :kind @sort) "Kind" "About")]
                  [:th {:title "Cases that can still be improved"} "Open"]
                  [:th {:title "Open cases whose reference nobody has beaten"} "No record"]
                  [:th {:title "Records that you hold"} "Yours"]
                  [:th {:title "When a record fell last"} "Last"]
                  [:th {:title "How much a new plan took off the record before, in the middle"} "New plan"]
                  [:th {:title "How much a plan took off that kept at least half of the one before, in the middle"} "Reworked"]
                  [:th {:title "What the notes of its records say, and how many. The bar is the part of these that still stands."} "Found by " [:span.count "and what still stands"]]]]
         [:tbody
          (for [{:keys [class open fresh yours moves ways] at :last} (classes @sort)]
            ^{:key class}
            [:tr {:class (when (zero? open) "over")}
             [:td [:button.link {:title "Show its cases" :on-click #(show! [@sort class])} class]]
             [:td (number open)]
             [:td (when (pos? fresh) [:strong {:class (when (= fresh open) "ok")} (number fresh)])]
             [:td (when (pos? yours) (number yours))]
             [:td.count (ago at)]
             [:td [move (moves "new plan")]] [:td [move (moves "reworked")]]
             [:td.ways {:title (str/join "\n" (for [{:keys [method n fell]} ways]
                                                 (str n (if (= 1 n) " record" " records") " by " method ", " (- n fell) " still " (if (= 1 (- n fell)) "stands" "stand"))))}
              [:div
               (for [{:keys [method n fell]} ways]
                 ^{:key method}
                 [:span.way method " " [:span.count n]
                  [:i [:b {:style {:width (str (js/Math.round (* 100 (/ (- n fell) n))) "%")}}]]])]]])]]]])))

(defn- figures [{:keys [races cases proved review local optimal]}]
  [:dl.figures
   (for [[label n why claim?] [["races" races "Races that are open"] ["open" cases "Cases that can still be improved"]
                               ["optimal" optimal "Cases whose record is proven optimal"] ["verified" proved "Solutions that were verified and merged"]
                               ["in review" review "Claims in an open pull request" true] ["only here" local "Claims that are only on this computer" true]]]
     ^{:key label} [:div {:class (when claim? "claimed") :title why} [:dd (number n)] [:dt label]])])

(defn panel []
  (r/with-let [tab (r/atom :now) only (r/atom nil)]
    (let [{:keys [totals cases classes] :as board} (<sub [:race/board])
          selected (<sub [:selected])
          case-of  (when selected
                     (some (fn [{:keys [id steps claims passed] :as c}]
                             (when (or (= id selected) (some #(= selected (:id %)) steps) (some #(= selected (:id %)) claims) (some #{selected} passed)) c))
                           cases))]
      [:aside.desktop.race
       [:header.bar-above
        [:h1 "Race to Zero"]
        [:div.toolbar {:role "tablist"}
         (for [[k label] [[:now "Now"] [:standings "Standings"] [:classes "Kinds"]]]
           ^{:key k} [:button {:role "tab" :aria-selected (= k @tab) :on-click #(reset! tab k)} label])]
        [:span.grow]
        (when totals [figures totals])]
       (if-not totals
         [:p.muted.nothing "Nothing yet. Add a folder with clones of race-to-zero-engine and open-algorithm-agents."]
         [:<>
          (when case-of [close-up case-of selected (some #(when (= (:kind case-of) (:class %)) %) (:kind classes))])
          (case @tab
            :now
            [:div.now-in-race
             [contested {:cases cases :selected selected}]
             [:div.next [prospects (:prospects board) (:cases totals)]]
             [:div.rest [transfers (:transfers board)] [people (:people board)] [recent (:recent board)]]]
            :standings
            [standings-view {:cases cases :selected (:id case-of) :classes classes :only only}]
            :classes
            [classes-view {:classes classes :show! #(do (reset! only %) (reset! tab :standings))}])])])))
