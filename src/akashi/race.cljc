(ns akashi.race
  "Standings of Race to Zero, worked out from the races, cases and solutions on the graph.
  What was merged was verified. Anything else is a claim: nobody but its author checked it."
  (:require [clojure.string :as str]))

(def agents "Takes in the solutions." "race-to-zero/open-algorithm-agents")

(defn pr-id [n] (str "pr:" agents "#" n))

(def points "What the site gives for a proved step. What it gives for help isn't known here." 100)

(defn merged? [solution] (= "merged" (:race/state solution)))
(defn claim?
  "Only solutions can be: a race or a case is \"open\" too, which says something else."
  [{:race/keys [state] :resource/keys [kind]}]
  (and (= :solution kind) (contains? #{"open" "not merged" "staged"} state)))

(def ^:private of-case (juxt :race/case :race/version))

(defn- oldest-first [solutions] (sort-by (juxt :race/at :resource/id) solutions))

(defn- brief [{:race/keys [cost by at state pr yours?] :resource/keys [id label]}]
  (cond-> {:id id :label label :cost cost :by by :at at :state state}
    pr (assoc :pr pr) yours? (assoc :yours? true)))

(defn steps
  "The merged solutions that each took the record of a case, with what it was :from. One that
  was no better when it was merged isn't among them."
  [{:race/keys [reference baseline]} solutions]
  (first (reduce (fn [[found best] {:race/keys [cost] :as s}]
                   (if (and cost (or (nil? best) (< cost best)))
                     [(conj found (assoc (brief s) :from best)) cost]
                     [found best]))
                 [[] (or reference baseline)]
                 (oldest-first (filter merged? solutions)))))

(defn judge
  "What would come of each claim about a case if it holds: :leads when it would take the
  record, :second when another claim is better still, or was first with the same,
  :behind when the record is as good already, :unknown without a cost."
  [to-beat claims]
  (let [ahead? #(and (:race/cost %) (or (nil? to-beat) (< (:race/cost %) to-beat)))
        ;; one that was sent in goes before one that only you know of
        best   (first (sort-by (juxt :race/cost #(if (= "open" (:race/state %)) 0 1) :race/at :resource/id)
                               (filter ahead? claims)))]
    (for [c claims]
      (assoc c :standing (cond (nil? (:race/cost c)) :unknown
                               (= c best)            :leads
                               (ahead? c)            :second
                               :else                 :behind)))))

(defn- review-of
  "How far a pull request is, in a word."
  [{:github/keys [draft? conflicting? checks decision]}]
  (cond conflicting?                          "conflicts"
        (#{"failure" "error"} checks)         "checks failed"
        (= "changes requested" decision)      "changes requested"
        draft?                                "draft"
        (#{"pending" "expected"} checks)      "checks running"
        (= "approved" decision)               "approved"
        (= "success" checks)                  "checks passed"))

(defn- describe-case [{:race/keys [case version unit reference baseline state race] :resource/keys [id label] :as c} titles solutions pulls]
  (let [steps   (steps c solutions)
        record  (peek steps)
        to-beat (or (:cost record) reference baseline)
        claims  (->> (judge to-beat (filter claim? solutions))
                     (sort-by (juxt #(.indexOf [:leads :second :unknown :behind] (:standing %)) :race/cost :resource/id))
                     (mapv #(cond-> (assoc (brief %) :standing (:standing %))
                              (:race/pr %) (assoc :review (review-of (pulls (:race/pr %)))))))]
    {:id id :label label :case case :race race :title (titles [race version]) :unit unit
     :baseline baseline :reference reference :to-beat to-beat :steps steps :record record
     :optimal? (= "proven optimal" state)
     :saved    (when (and record reference (pos? reference)) (/ (- reference (:cost record)) reference))
     :lost?    (boolean (and (not (:yours? record)) (some #(and (merged? %) (:race/yours? %)) solutions)))
     :claims   claims}))

(defn- describe-people [cases solutions]
  (let [records (frequencies (keep (comp :by :record) cases))]
    (->> (for [[who own] (group-by :race/by solutions) :when who
               ;; those about how to search have no case, and earn nothing
               :let [proved (filter #(and (merged? %) (:race/case %)) own)]]
           {:login who :yours? (boolean (some :race/yours? own))
            :proved (count proved) :points (* points (count proved))
            :records (get records who 0) :cases (count (distinct (map of-case proved)))
            :claims (count (filter #(= "open" (:race/state %)) own))
            :last (reduce max 0 (keep :race/at (filter merged? own)))})
         (sort-by (juxt (comp - :points) (comp - :records) :login))
         vec)))

(defn board
  "Everything the panel shows. `entities` are the races, cases and solutions, `pulls` what is
  known of a pull request by its number."
  [entities pulls]
  (let [kind      (group-by :resource/kind entities)
        solutions (:solution kind)
        by-case   (group-by of-case solutions)
        titles    (into {} (map (juxt (juxt :race/race :race/version) :resource/label)) (:race kind))
        cases     (->> (:case kind)
                       (map #(describe-case % titles (by-case (of-case %)) pulls))
                       (sort-by (juxt :race :label))
                       vec)
        claims    (mapcat :claims cases)]
    (when (seq cases)
      {:totals {:races   (count (filter #(= "open" (:race/state %)) (:race kind)))
                :cases   (count (remove :optimal? cases))
                :optimal (count (filter :optimal? cases))
                :proved  (count (filter #(and (merged? %) (:race/case %)) solutions))
                :review  (count (filter #(= "open" (:state %)) claims))
                :local   (count (remove #(= "open" (:state %)) claims))}
       :people (describe-people cases solutions)
       :recent (->> (for [c cases, s (:steps c)] (assoc s :case (:label c) :case-id (:id c)))
                    (sort-by (comp - :at)) (take 40) vec)
       :cases  cases})))

(def filters
  "Which cases to list, as [key label test]."
  [[:all "All" (constantly true)]
   [:claims "With claims" (comp seq :claims)]
   [:yours "You hold" (comp :yours? :record)]
   [:lost "You lost" :lost?]
   [:unclaimed "No record yet" #(and (nil? (:record %)) (not (:optimal? %)))]
   [:optimal "Proven optimal" :optimal?]])

(defn pick
  "The cases that pass filter `k` and have all words of `text` somewhere."
  [cases k text]
  (let [passes? (some (fn [[id _ f]] (when (= k id) f)) filters)
        words   (remove str/blank? (str/split (str/lower-case text) #"\s+"))]
    (filterv (fn [{:keys [label title record] :as c}]
               (and (passes? c)
                    (let [all (str/lower-case (str label " " title " " (:by record)))]
                      (every? #(str/includes? all %) words))))
             cases)))
