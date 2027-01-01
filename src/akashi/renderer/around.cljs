(ns akashi.renderer.around
  "The documents around the one you read, as a graph: what links to it on its left, what it
  links to on its right, with arrows both ways if that links back, and the links among them."
  (:require [akashi.renderer.icons :refer [icon]]
            [clojure.string :as str]
            [reagent.core :as r]))

(def ^:private row 24)
(def ^:private narrowest "Of a column, or its names say nothing." 180)
(def ^:private widest 320)
(def ^:private middle "Width kept for the document itself." 240)
(def ^:private gap "Between that and the columns beside it, for the links to spread in." 56)
(def ^:private margin 12)
(def least "Width that all this takes. In less it scrolls." (+ middle (* 2 (+ narrowest gap margin))))

(defn- same [id] (str/replace id #"^pr:" "issue:"))

(defn gather
  "Every document around a page once: {:left :right} of entries, and the ids of those on the
  right that link back, which come first, as :both. What only opens in the browser is no
  document to go to, so those are only counted, as :elsewhere."
  [{:keys [id in out]}]
  (let [once    (fn [entries] (->> entries
                                   (reduce (fn [[seen all] e] (let [k (same (:id e))] (if (seen k) [seen all] [(conj seen k) (conj all e)])))
                                           [#{(same id)} []])
                                   second))
        in      (once in)
        out*    (once (filter #(and (:id %) (not (#{:web :here} (:state %)))) out))
        to      (set (map (comp same :id) out*))
        from    (set (map (comp same :id) in))
        back?   (comp from same :id)]
    {:left      (vec (remove (comp to same :id) in))
     :right     (into (filterv back? out*) (remove back?) out*)
     :both      (into #{} (comp (filter back?) (map :id)) out*)
     :elsewhere (count (distinct (keep #(when (= :web (:state %)) (:url %)) out)))}))

(defn- columns
  "How many columns each side gets of the `fit` that there is room for, when `l` and `r` are to
  go in rows of at most `rows`: no more than they need, and rather too long than too narrow."
  [l r rows fit]
  (let [need #(js/Math.ceil (/ % rows))]
    (loop [cl (need l) cr (need r)]
      (if (or (<= (+ cl cr) fit) (and (<= cl 1) (<= cr 1)))
        [cl cr]
        ;; from the one that gets the least longer by it
        (if (or (<= cr 1) (and (< 1 cl) (<= (/ l (dec cl)) (/ r (dec cr)))))
          (recur (dec cl) cr)
          (recur cl (dec cr)))))))

(defn place
  "{:height :mid :centre :spots {id {:x :y :width :side}}}, where x and y are of the end of the
  name that is turned to the document, which is itself at :mid and :centre. A side with nothing
  on it takes no room. It gets longer than `height` when there are too many."
  [{:keys [left right]} width height]
  (let [room    (- height (* 2 margin))
        l       (count left) r (count right)
        gap-of  #(if (pos? %) gap 0)
        avail   (- width middle (gap-of l) (gap-of r) (* 2 margin))
        [cl cr] (columns l r (max 1 (quot room row)) (max 1 (quot avail narrowest)))
        w       (min widest (/ avail (max 1 (+ cl cr))))
        mid     (+ (/ (- width (+ (* w (+ cl cr)) (gap-of l) (gap-of r) middle)) 2)
                   (* w cl) (gap-of l) (/ middle 2))
        rows    (fn [n cols] (if (pos? n) (js/Math.ceil (/ n cols)) 0))
        needed  (max room (* 2 row) (* row (rows l cl)) (* row (rows r cr)))
        centre  (+ margin (/ needed 2))
        beside  (fn [entries cols side dir]
                  (let [n (count entries) per (rows n cols)]
                    (for [[i {:keys [id]}] (map-indexed vector entries)
                          :let [col  (quot i per)
                                here (min per (- n (* col per)))]]
                      [id {:side  side
                           :width (- w 14)
                           :x     (+ mid (* dir (+ (/ middle 2) gap (* col w))))
                           :y     (+ centre (* row (- (rem i per) (/ (dec here) 2))))}])))]
    {:height (+ needed (* 2 margin))
     :mid    mid
     :centre centre
     :spots  (into {} (concat (beside left cl :left -1) (beside right cr :right 1)))}))

(defn- curve [x1 y1 x2 y2]
  (let [bend (/ (- x2 x1) 2)]
    (str "M" x1 " " y1 "C" (+ x1 bend) " " y1 " " (- x2 bend) " " y2 " " x2 " " y2)))

(def ^:private between "Rows are this much lower than the lines that pass between them." (/ row 2))

(defn- near-first
  "From the document to one that may be in a further column: up or down within the gap, and
  then straight on between two rows of the columns on the way."
  [x1 y1 edge x2 y2]
  (if (< (js/Math.abs (- x2 edge)) 10)
    (curve x1 y1 x2 y2)
    (let [y (+ y2 between)]
      (str (curve x1 y1 edge y) "L" (- x2 16) " " y "Q" (- x2 8) " " y " " (- x2 6) " " (+ y2 4) "L" x2 " " y2))))

(defn- far
  "The same way back, from one that may be in a further column."
  [x1 y1 edge x2 y2]
  (if (< (js/Math.abs (- x1 edge)) 10)
    (curve x1 y1 x2 y2)
    (let [y (+ y1 between)]
      (str "M" x1 " " y1 "Q" (+ x1 6) " " y " " (+ x1 16) " " y "L" edge " " y
           (str/replace (curve edge y x2 y2) #"^M[^C]*" "")))))

(defn- bow "Between two on the same side, bent toward the middle." [side x1 y1 x2 y2]
  (let [out (* (if (= :left side) 1 -1) (min 44 (+ 14 (/ (js/Math.abs (- y2 y1)) 6))))]
    (str "M" x1 " " y1 "C" (+ x1 out) " " y1 " " (+ x2 out) " " y2 " " x2 " " y2)))

(defn- links
  "[from to path] of all there is to draw. A link to the document ends at its edge."
  [{:keys [left right]} among {:keys [mid centre spots]} me]
  (let [half (/ middle 2)]
    (concat
     (for [{:keys [id]} left  :let [{:keys [x y]} (spots id)]] [id me (far x y (- mid half gap) (- mid half 3) centre)])
     (for [{:keys [id]} right :let [{:keys [x y]} (spots id)]] [me id (near-first (+ mid half) centre (+ mid half gap) (- x 3) y)])
     (for [[from to] among
           :let [a (spots from) b (spots to)]
           :when (and a b)]
       [from to (if (= (:side a) (:side b))
                  (bow (:side a) (:x a) (:y a) (:x b) (:y b))
                  (curve (:x a) (:y a) (:x b) (:y b)))]))))

(defn view
  "`draw` gives an entry its :kind to show, :color, :state, :detail to tell it
  from others of the same name, and what to say :about it. `go` is called with the one you choose."
  [_]
  (r/with-let [size  (r/atom nil)
               over  (r/atom nil)
               watch (js/ResizeObserver. (fn [^js all] (let [^js box (.-contentRect (aget all 0))]
                                                         (reset! size [(js/Math.floor (.-width box)) (js/Math.floor (.-height box))]))))
               el    (atom nil)
               watch! (fn [^js e] (when-not (identical? e @el)
                                    (when-let [old @el] (.unobserve watch old))
                                    (reset! el e)
                                    (when e (.observe watch e))))]
    (fn [{:keys [page among folder? draw go]}]
      (let [{:keys [left right both elsewhere] :as all} (gather page)
            me   (:id page)
            title (or (:title page) (:label page))
            [width height] @size]
        [:section.around {:aria-label "The documents around this one"}
         [:header
          [:span "Links here " [:span.count (+ (count left) (count both))]]
          [:span.muted (str/join " · " (remove nil? [(when (seq both) (str (count both) (if (next both) " link" " links") " both ways"))
                                                     (when (pos? elsewhere) (str "+" elsewhere (if (= 1 elsewhere) " link that opens" " links that open") " in your browser"))]))]
          [:span (if folder? "In this folder " "Links to ") [:span.count (count right)]]]
         [:div.field {:ref watch!}
          (when (and width (pos? width))
            (let [;; as if there was a scrollbar, or it would come and go
                  width  (max least (- width 12))
                  {:keys [mid centre spots] :as placed} (place all width height)
                  lines  (links all among placed me)
                  chosen (when (or (= me @over) (contains? spots @over)) @over)
                  near   (when (and chosen (not= me chosen))
                           (into #{chosen} (mapcat (fn [[a b]] (when (or (= a chosen) (= b chosen)) [a b]))) lines))]
              [:div.stage {:style {:height (:height placed) :width width}}
               [:svg {:width width :height (:height placed) :aria-hidden true}
                [:defs (for [[id class] [["around-tip" "tip"] ["around-tip-lit" "tip lit"]]]
                         ^{:key id} [:marker {:id id :viewBox "0 0 8 8" :refX 7 :refY 4 :markerWidth 7 :markerHeight 7 :orient "auto-start-reverse"}
                                     [:path {:class class :d "M0 0.5L8 4L0 7.5z"}]])]
                (doall
                  ;; the lit ones last, so on top
                  (for [[from to d] (sort-by (fn [[a b]] (boolean (and near (or (= a chosen) (= b chosen))))) lines)
                        :let [lit? (and near (or (= from chosen) (= to chosen)))
                              tip  (str "url(#" (if lit? "around-tip-lit" "around-tip") ")")]]
                    ^{:key (str from " " to)}
                    [:path.tie {:d d :marker-end tip
                                :marker-start (when (and (= me from) (both to)) tip)
                                :class (cond lit? "lit" near "dim" (or (= me from) (= me to)) nil :else "among")}]))]
               [:div.here {:key "here" :title title :style {:left mid :top centre :width middle}} title]
               (for [entry (concat left right)
                     :let [{:keys [id label title]} entry
                           {:keys [side x y width]} (spots id)
                           {:keys [kind color about state detail]} (draw entry)]]
                 ^{:key id}
                 [:button {:class          [(name side) (when state (str "to-" (name state))) (when (and near (not (near id))) "dim")]
                           :style          {:left x :top y :max-width width}
                           :title          about
                           :on-mouse-enter #(reset! over id)
                           :on-mouse-leave #(reset! over nil)
                           :on-focus       #(reset! over id)
                           :on-blur        #(reset! over nil)
                           :on-click       #(do (reset! over nil) (go entry))}
                  [icon kind color] [:span.called (or title label)] (when detail [:span.whence detail])])
               (when (and (empty? spots)) [:p.muted.none "Nothing links here, and this links to no other document."])]))]]))
    (finally (.disconnect watch))))
