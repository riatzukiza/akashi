(ns akashi.renderer.playground
  "Sliders for all that the layout goes by, beside a part of your graph that follows
  along. It works on a copy: the graph views keep the layout they have."
  (:require [akashi.renderer.graph :as graph]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.layout :as layout]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [reagent.core :as r]))

(defn section []
  [:section
   [:h2.with-button [:span.grow "Layout"] [detach-button :layout]]
   [:p.muted "Try out how things are arranged"]])

(defn- factor [n] (str "× " (.toFixed n 2)))

(def ^:private sliders
  [{:k :gap :label "Room around things" :min 0 :max 12 :step 0.1 :say #(.toFixed % 1)
    :help "Between a folder and its files, say."}
   {:k :margin :label "Room between areas" :min 0 :max 1 :step 0.01 :say #(str (js/Math.round (* 100 %)) "%")
    :help "As a share of the size of the area."}
   {:k :growth :label "Growth" :min 0 :max 5 :step 0.05 :say factor
    :help "How much larger something gets with what it holds."}
   {:k :growth-max :label "Growth at most" :min 0 :max 200 :step 1 :say str
    :help "Where that growth ends."}
   {:k :step :label "Steps of room" :min 1.01 :max 2 :step 0.01 :say factor
    :help "Larger steps waste room, but new files move less."}
   {:k :turn :label "Turn" :min 0 :max 3.142 :step 0.001 :say #(str (.toFixed (* % (/ 180 js/Math.PI)) 1) "°")
    :help "From one area to the next. Simple fractions of a circle line up in spokes."}
   {:k :sides :label "Sides to try" :min 1 :max 64 :step 1 :say str
    :help "More of them pack tighter and take longer."}])

(def ^:private usual-ms 400)
(def ^:private enough "A part this large still follows the sliders smoothly." 1500)
(def ^:private listed 60)

;; These outlive a hot reload.
(defonce ^:private options (r/atom layout/defaults))
(defonce ^:private move-ms (r/atom usual-ms))
(defonce ^:private copy (r/atom nil))   ; {:scene :parents :parts}, held still so that only the sliders move things
(defonce ^:private chosen (r/atom nil)) ; the id of a part, or :all

(defn- take-copy! [scene]
  (let [parents (layout/parents scene)
        parts   (layout/parts parents)]
    (reset! copy {:scene scene :parents parents :parts parts})
    (when-not (or (= :all @chosen) (some #(= @chosen (:id %)) parts))
      (reset! chosen (or (some #(when (<= (:held %) enough) (:id %)) parts) :all)))))

(defn- measure [{:keys [nodes edges] :as scene} options]
  (let [start  (js/performance.now)
        {:keys [places span] :as layout} (layout/arrange scene (comp :size kinds/style) nil options)
        ms     (- (js/performance.now) start)
        length (fn [{:keys [from to]}]
                 (let [a (places from) b (places to)]
                   (js/Math.hypot (- (:x a) (:x b)) (- (:y a) (:y b)))))]
    {:layout layout
     :width  span
     :filled (if (pos? span)
               (/ (transduce (map #(* (:size %) (:size %))) + 0 (vals places)) (* 0.25 span span))
               0)
     :link   (/ (transduce (map length) + 0 (vals edges)) (max 1 (count edges)))
     :ms     ms
     :count  (count nodes)}))

;; Tracks, so that each is only worked out again when what it is about changes.
(defn- scene-shown []
  (let [{:keys [scene parents]} @copy]
    (if (= :all @chosen) scene (layout/part scene parents @chosen))))
(defn- usual [] (measure @(r/track scene-shown) layout/defaults))
(defn- tried []
  (if (= layout/defaults @options) @(r/track usual) (measure @(r/track scene-shown) @options)))

(defn- slider [{:keys [label help say usual value on-change] :as attrs}]
  [:label.setting {:class (when (not= usual value) "changed")}
   [:span label]
   [:output (say value)]
   [:input (merge {:type "range" :value value :aria-label label
                   :on-change #(on-change (js/parseFloat (.. % -target -value)))}
                  (select-keys attrs [:min :max :step]))]
   [:span.muted help]])

(defn- part-name [{:keys [nodes]} parents id]
  (let [{:keys [kind label]} (nodes (if (vector? id) (second id) id))
        home (:label (nodes (parents id)))]
    (str label
         (cond (vector? id) " and what it is linked to"
               (and home (not= home label)) (str " in " home))
         " (" (get-in kinds/style [kind :label]) ")")))

(defn- choose-part []
  (let [{:keys [scene parents parts]} @copy
        fitting (take listed (filter #(<= (:held %) enough) parts))
        ids     (vec (cons :all (map :id fitting)))]
    [:select {:value     (.indexOf ids @chosen)
              :aria-label "What to arrange"
              :on-change #(reset! chosen (nth ids (js/parseInt (.. % -target -value) 10)))}
     [:option {:value 0} (str "Everything, " (.toLocaleString (count (:nodes scene))) " (slow)")]
     (map-indexed (fn [i {:keys [id held]}]
                    ^{:key (str id)} [:option {:value (inc i)} (str (part-name scene parents id) ", " (.toLocaleString held))])
                  fitting)]))

(defn- measures [now usual]
  [:table.measures
   [:thead [:tr [:th] [:th "Now"] [:th "Usual"]]]
   [:tbody
    (for [[label k say] [["Width" :width #(.toLocaleString (js/Math.round %))]
                         ["Filled" :filled #(str (.toFixed (* 100 %) 1) "%")]
                         ["Average link" :link #(.toFixed % 1)]
                         ["Time to work out" :ms #(str (js/Math.round %) " ms")]]]
      ^{:key k} [:tr [:th label] [:td (say (k now))] [:td (say (k usual))]])]])

(defn- changed [] (into {} (remove (fn [[k v]] (= v (layout/defaults k)))) @options))

(defn- copy-settings! []
  (-> (js/navigator.clipboard.writeText (pr-str (changed)))
      (.catch #(dispatch! [:toast/error (str "Could not copy the settings: " (ex-message %))]))))

(defn- controls [now]
  [:div.drawer
   [choose-part]
   [measures now @(r/track usual)]
   [:div.settings
    (doall ; it reads the options, which has to happen while rendering
     (for [{:keys [k] :as spec} sliders]
       ^{:key k} [slider (assoc spec :usual (layout/defaults k) :value (@options k)
                                :on-change #(swap! options assoc k %))]))
    [slider {:label "Time to move" :help "How long things take to get to their new place."
             :min 0 :max 3000 :step 50 :say #(str % " ms")
             :usual usual-ms :value @move-ms :on-change #(reset! move-ms %)}]]
   [:div.actions
    [:button {:on-click #(do (reset! options layout/defaults) (reset! move-ms usual-ms))} "Back to usual"]
    [:button {:disabled (empty? (changed)) :title "As a map of what you changed" :on-click copy-settings!} "Copy settings"]
    [:button {:title    "This is a copy of your graph, which stands still meanwhile"
              :on-click #(reset! copy nil)} "Take a new copy"]]])

(defn- waiting []
  (r/with-let [taken? (atom false)]
    (when-let [scene (<sub [:scene :all])]
      (when (compare-and-set! taken? false true)
        (js/setTimeout #(take-copy! scene) 0)))
    [:p.muted "Taking a copy of your graph…"]))

(defn panel []
  [:section.playground {:aria-label "Layout"}
   (if-not @copy
     [waiting]
     (let [{:keys [layout] :as now} @(r/track tried)]
       [:<>
        [controls now]
        ^{:key (str @chosen)}
        [graph/sample @(r/track scene-shown) {:layout layout :move-ms @move-ms :source :layout}]]))])
