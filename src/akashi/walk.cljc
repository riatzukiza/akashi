(ns akashi.walk
  "A walkthrough: an agent opens several things beside each other on a workspace of its own, writes what
  they are about, and gets your answer. Nothing of it is in the log. Pure."
  (:require [akashi.desktop :as desktop]
            [clojure.string :as str]))

(def most-views 6)
(def guide "The window with what the agent writes, and where you answer." :walk)

(defn panel "What the window of the `n`th view is called, from 1." [n] (keyword (str "walk-" n)))
(defn panel->n [k] (some-> (re-matches #"walk-([1-6])" (name k)) second parse-long))
(defn panels [{:keys [views]}] (into #{guide} (map :n) views))

;; --- what an agent sends --------------------------------------------------------------------------

(def ^:private layouts #{"grid" "columns" "rows" "tabs"})

(defn- text? [x most] (and (string? x) (<= (count x) most)))
(defn- line? [x] (and (string? x) (not (str/blank? x)) (<= (count x) 80) (not (re-find #"[\u0000-\u001f]" x))))

(defn- view-problem [{:keys [file id part line note] :as view}]
  (cond
    (not (map? view))                          "A view is an object, such as {\"file\": \"/home/me/x/README.md\"}"
    (not= 1 (count (filter some? [file id])))  "A view has either a `file` or an `id`"
    (not (string? (or file id)))               "The `file` or `id` of a view is a text"
    (not (or (nil? part) (text? part 300)))    "`part` is the text of a heading"
    (not (or (nil? line) (pos-int? line)))     "`line` is a number from 1"
    (not (or (nil? note) (text? note 2000)))   "A `note` is a text of up to 2,000 characters"))

(defn problem
  "Why this can't be shown, for who sent it, or nil."
  [{:keys [title say choices views layout] :as step}]
  (cond
    (not (map? step))                                    "Send an object with what to `say`"
    (not (and (text? say 20000) (not (str/blank? say)))) "`say` is a text of up to 20,000 characters"
    (not (or (nil? title) (line? title)))                "`title` is a line of up to 80 characters"
    (not (or (nil? choices) (and (sequential? choices) (<= (count choices) 6) (every? line? choices))))
    "`choices` are up to six lines of up to 80 characters"
    (not (or (nil? layout) (layouts layout)))            (str "`layout` is one of " (str/join ", " (sort layouts)))
    (not (or (nil? views) (and (sequential? views) (<= (count views) most-views))))
    (str "`views` are up to " most-views)
    :else (some view-problem views)))

;; --- how it goes ----------------------------------------------------------------------------------

(defn- number-views [views] (into [] (map-indexed (fn [i v] (assoc v :n (panel (inc i))))) views))

(def ^:private most-steps "The earlier ones can be read again in the guide." 50)

(defn show
  "`walk`, or nil, with the next step in it. Without views it keeps those there are."
  [walk {:keys [title say choices views layout]}]
  (let [n (inc (:step walk 0))]
    (-> (or walk {:title "Walkthrough" :answers [] :steps []})
        (assoc :step n)
        (cond-> title  (assoc :title title)
                layout (assoc :layout layout)
                views  (assoc :views (mapv #(assoc % :step n) (number-views views))))
        (update :views #(or % []))
        (update :steps #(vec (take-last most-steps (conj % {:n n :say say :choices (vec choices)})))))))

(defn answer
  "With what you said to the step you see. It is kept until an agent takes it."
  [walk text]
  (-> walk
      (update :steps (fn [steps] (conj (pop steps) (update (peek steps) :answers (fnil conj []) text))))
      (update :answers conj {:step (:step walk) :text text})))

(defn without-view [walk k] (update walk :views (partial filterv #(not= k (:n %)))))

;; --- where the windows go -------------------------------------------------------------------------

(defn- evenly [layout parts]
  (if (next parts)
    {:layout layout :parts (vec parts) :shares (vec (repeat (count parts) (/ 100 (count parts))))}
    (first parts)))

(defn- of-views [layout leaves]
  (case (or layout (if (< 4 (count leaves)) "tabs" "grid"))
    "columns" (evenly "splith" leaves)
    "rows"    (evenly "splitv" leaves)
    "tabs"    (evenly "tabbed" leaves)
    (if (< (count leaves) 3)
      (evenly "splith" leaves)
      ;; an odd one has a column for itself
      (evenly "splith" (map #(evenly "splitv" %) (partition-all 2 leaves))))))

(defn workspace
  "Like one that is remembered, see desktop.cljc: the guide on the left, the views beside it."
  [{:keys [layout views]} name]
  (let [leaves (map #(hash-map :panel (:n %)) views)]
    {:name name :floating []
     :tiled (if (seq leaves)
              {:layout "splith" :shares [30 70] :parts [{:panel guide} (of-views layout leaves)]}
              {:panel guide})}))

(defn- ours? [{:keys [panel]}] (boolean (and panel (or (= guide panel) (panel->n panel)))))

(defn free-name
  "Of a workspace that has nothing of yours on it. `live` are those there are."
  [live]
  (some (fn [name] (when (every? ours? (desktop/windows (desktop/by-name live name))) name))
        (cons "walkthrough" (map #(str "walkthrough " %) (iterate inc 2)))))
