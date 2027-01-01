(ns akashi.renderer.activity
  "What you do as it happens, on a line per source, with what led to what; and what that
  says about which parts of Spacemacs you use."
  (:require [akashi.activity :as activity]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.tiles :as tiles]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn section []
  (when-let [{:keys [on?]} (<sub [:recording])]
    [:section
     [:h2.with-button [:span.grow "Activity"] [detach-button :activity]]
     (if on?
       [:p.recording "Recording all you do"]
       [:p.muted "Not recording"])]))

(def ^:private lanes
  [[:keys "Keyboard" "#e8e8f0"] [:i3 "i3" "#c9d36a"] [:emacs "Emacs" "#b58ae8"] [:graph "Graph" "#5fb58c"]])
(def ^:private colors (into {} (map (fn [[k _ color]] [k color])) lanes))

(defn- say
  "An entry in a few words."
  [{:keys [source what command typed class desktop label] :as entry}]
  (case source
    :keys  (activity/chord entry)
    :i3    (case what
             "shortcut"  command
             "workspace" (str "workspace " desktop)
             (str (or class "a window") ({"focus" " got the focus" "new" " opened" "close" " closed"
                                          "move" " moved" "floating" " floats, or no longer"} what)))
    :emacs (if typed (str typed " typed") command)
    :graph (str (or label "Something") " " what)))

(defn- entry-id [{:keys [id window saves buffer source] :as entry}]
  (or id (when (= :i3 source) window) saves buffer (first (activity/touches entry))))

;; --- as it happens -----------------------------------------------------------

(def ^:private spans [[15000 "15 seconds"] [60000 "1 minute"] [300000 "5 minutes"]])

(defn- time-line [_]
  (r/with-let [size (r/atom nil) ref (tiles/measured size)
               now  (r/atom (js/Date.now))
               tick! #(reset! now (js/Date.now))
               ;; the browser hardly runs this while the window is out of sight
               tick (js/setInterval tick! 500)
               _    (js/document.addEventListener "visibilitychange" tick!)]
    (fn [{:keys [entries causes span lit pick!]}]
      (let [{:keys [w h]} @size
            left 74
            step (/ (or h 0) (count lanes))
            row  (into {} (map-indexed (fn [i [k]] [k (* step (+ i 0.5))])) lanes)
            x    (fn [{:keys [at]}] (+ left (* (- w left 12) (- 1 (/ (- @now at) span)))))
            seen (filter #(< (- @now span) (:at %)) (vals entries))
            by   (into {} (map (juxt :n identity)) seen)
            ;; a label only where it doesn't cover the one before it
            labelled (first (reduce (fn [[ids ends] {:keys [n source] :as e}]
                                      (let [from (x e) wide (+ 8 (* 6.2 (min 26 (count (say e)))))]
                                        (if (< (get ends source 0) from)
                                          [(conj ids n) (assoc ends source (+ from wide))]
                                          [ids ends])))
                                    [#{} {}] seen))]
        [:div.time-line {:ref ref}
         (when w
           [:svg {:width w :height h :role "img" :aria-label "What happened, by source"}
            (for [[k label color] lanes :let [y (row k)]]
              ^{:key k} [:g [:line.lane {:x1 left :x2 w :y1 y :y2 y}]
                         [:text {:x 4 :y (+ y 4) :fill color} label]])
            (for [[to from] causes, {n :from :keys [sure?]} from
                  :let [a (by n) b (by to)] :when (and a b)
                  :let [x1 (x a) y1 (row (:source a)) x2 (x b) y2 (row (:source b)) mid (/ (+ y1 y2) 2)]]
              ^{:key (str n "-" to)}
              [:path.cause {:class [(when-not sure? "guess") (when (and (lit n) (lit to)) "lit")]
                            :d (if (= y1 y2)
                                 (str "M" x1 " " y1 "Q" (/ (+ x1 x2) 2) " " (- y1 (* 0.45 step)) " " x2 " " y2)
                                 (str "M" x1 " " y1 "C" x1 " " mid " " x2 " " mid " " x2 " " y2))}])
            (for [{:keys [n source at] :as e} seen]
              ^{:key n}
              [:g.happened {:class (when (lit n) "lit") :transform (str "translate(" (x e) " " (row source) ")") :on-click #(pick! n)}
               [:title (str (say e) "\n" (.toLocaleTimeString (js/Date. at)))]
               [:circle {:r (if (lit n) 5 3.5) :fill (colors source)}]
               (when (labelled n) [:text {:x 5 :y -8} (let [s (say e)] (if (< 26 (count s)) (str (subs s 0 25) "…") s))])])])]))
    (finally (js/clearInterval tick)
             (js/document.removeEventListener "visibilitychange" tick!))))

(def ^:private line 26)

(defn- step-text [entries]
  (let [[{:keys [source]}] entries]
    (if (= :keys source)
      (str/join " " (map say entries))
      (str (say (first entries)) (when (next entries) (str " +" (dec (count entries))))))))

(defn- chain-list
  "As many of the last ones as fit, each on a line."
  [_]
  (r/with-let [size (r/atom nil) ref (tiles/measured size)]
    (fn [{:keys [entries causes chains picked pick!]}]
      [:ol.chains {:ref ref :aria-label "What led to what"}
       (if (empty? chains)
         [:li.muted "Nothing yet. Press a shortcut in i3, or use a command in Emacs."]
         (for [{:keys [n at steps]} (take (js/Math.floor (/ (:h @size 0) line)) chains)
               :let [steps (keep #(seq (keep entries %)) steps)]]
           ^{:key n}
           [:li {:class (when (= n picked) "selected")}
            [:button.quiet {:on-click #(pick! n) :title "Point it out above"} (.toLocaleTimeString (js/Date. at))]
            (for [[i [e :as step]] (map-indexed vector steps)
                  :let [{:keys [why sure?]} (peek (causes (:n e)))]]
              ^{:key i}
              [:<>
               (when (pos? i)
                 [:span.count {:title (str (if sure? "Because of " "Probably because of ") why)} (if sure? "→" "⇢?")])
               [:button.step {:style    {:border-color (colors (:source e))}
                              :title    (str/join "\n" (map say step))
                              :disabled (nil? (entry-id e))
                              :on-click #(dispatch! [:resource/select (entry-id e) :activity])}
                (step-text step)]])]))])))

(defn- now-view []
  (r/with-let [span (r/atom 60000) picked (r/atom nil)]
    (let [entries (<sub [:activity])
          {:keys [chains causes]} (<sub [:activity/chains])
          has?    (fn [{:keys [steps]}] (some #(some #{@picked} %) steps))
          chosen  (when @picked (some #(when (has? %) %) chains))
          lit     (if chosen (into #{} cat (:steps chosen)) #{})
          pick!   #(swap! picked (fn [now] (when (not= now %) %)))]
      [:div.now
       [:label.muted "Show the last "
        [:select {:value @span :on-change #(reset! span (js/parseInt (.. % -target -value)))}
         (for [[ms label] spans] ^{:key ms} [:option {:value ms} label])]]
       [time-line {:entries entries :causes causes :span @span :lit lit :pick! pick!}]
       [:h2 "What led to what"]
       [chain-list {:entries entries :causes causes :chains chains :picked (:n chosen) :pick! pick!}]])))

;; --- what is used ------------------------------------------------------------

(def ^:private states
  {"used"   ["Used" "One of its commands ran"]
   "loaded" ["Loaded only" "Part of it was loaded, but none of its commands ran. It may still do its work without any, such as checking what you type"]
   "asleep" ["Not even loaded" "Nothing of it was loaded and none of its commands ran"]})

(defn- layer-details [{:keys [name state own? asked? packages commands]}]
  (let [[label why] (states state)]
    [:div.layer-details
     [:h2 name]
     [:p label ". " why "."]
     [:p.muted (cond own?   "One of your own layers."
                     asked? "Asked for in your dotfile."
                     :else  "Not in your dotfile: another layer or the distribution brings it along.")]
     (when (seq commands)
       [:<> [:h2 "Commands"]
        [:ul (for [{:keys [name n keys]} (take 12 commands)]
               ^{:key name} [:li [:span.count (str n "× ")] name [:span.count " " (str/join ", " (take 3 keys))]])
         (when (< 12 (count commands)) [:li.count (str "+" (- (count commands) 12) " more")])]])
     [:h2 (str (count (filter :loaded? packages)) " of " (count packages) " packages loaded")]
     [:p.packages (str/join ", " (map :name (take 40 (sort-by (complement :loaded?) packages))))
      (when (< 40 (count packages)) " …")]]))

(defn- period [{:keys [since until total]}]
  (if since
    (str "Based on " total (if (= 1 total) " command" " commands") " since " (.toLocaleString (js/Date. since)) ".")
    "No commands recorded yet, so this only shows what is loaded."))

(defn- usage-view []
  (r/with-let [picked (r/atom nil)]
    (let [{:keys [layers old others] :as usage} (<sub [:usage])]
      (if-not layers
        [:p.muted "This needs an Emacs with Spacemacs and its server running. Start recording to ask it."]
        (let [by (group-by :state layers)]
          [:div.usage
           [:div.layers
            [:p.muted (period usage) " The longer you record, the more it says."]
            (for [k ["used" "loaded" "asleep"] :let [[label why] (states k) ls (by k)]]
              ^{:key k}
              [:section
               [:h2 {:title why} (str label ", " (count ls))]
               [:ul.chips
                (for [{:keys [name n own? asked?] :as l} (sort-by (juxt (comp - :n) :name) ls)]
                  ^{:key name}
                  [:li [:button {:class [k (when (= name (:name @picked)) "selected") (when-not asked? "brought")]
                                 :on-click #(reset! picked l)}
                        name (when (pos? n) [:span.count " " n]) (when own? [:span.count " yours"])]])]])]
           [:div.aside
            (when-let [l (some #(when (= (:name @picked) (:name %)) %) layers)] [layer-details l])
            [:h2 "What could go"]
            [:ul.could-go
             (for [{:keys [version dir size]} old]
               ^{:key version}
               [:li [:strong (str "Packages for Emacs " version)] (when size (str ", " (facts/size size)))
                [:p.where {:title dir} [:bdi dir]]])
             (let [n (count (filter #(and (:asked? %) (not (:own? %))) (by "asleep")))]
               [:li [:strong (str n (if (= 1 n) " layer" " layers") " in your dotfile")]
                " that nothing of was loaded. Take them out there, not from the clone."])
             [:li (str others (if (= 1 others) " layer" " layers") " in the clone that you don't use")
              [:p.muted "They do nothing, and an update would bring them back. Best left alone."]]]
            [:p.muted "Akashi only reports this and removes nothing."]]])))))

;; --- the panel ---------------------------------------------------------------

(defn panel []
  (r/with-let [tab (r/atom :now)]
    (when-let [{:keys [on? emacs?]} (<sub [:recording])]
      [:aside.desktop.activity
       [:header.bar-above
        [:h1 "Activity"]
        [:div.toolbar {:role "tablist"}
         (for [[k label] [[:now "Now"] [:usage "Spacemacs"]]]
           ^{:key k} [:button {:role "tab" :aria-selected (= k @tab) :on-click #(reset! tab k)} label])]
        [:span.grow]
        (when on?
          [:span.count (if emacs? "Emacs is connected" "Emacs isn't connected")])
        [:button.quiet {:on-click #(dispatch! [:command/run {:command/type :activity/forget-keys}])}
         "Delete recorded keys…"]
        [:button {:class (when on? "recording") :aria-pressed on? :on-click #(dispatch! [:activity/record (not on?)])}
         (if on? "Stop recording" "Start recording")]]
       (when-not on?
         [:p.warning [icon :alert] " Recording takes in every key you press in every program, passwords included, and writes that to a file only you can read. Keys are deleted after 30 days."])
       (if (= :now @tab) [now-view] [usage-view])])))
