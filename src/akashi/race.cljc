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

(defn- brief [{:race/keys [cost by at state pr yours? step lowered methods] :resource/keys [id label]}]
  (cond-> {:id id :label label :cost cost :by by :at at :state state}
    pr (assoc :pr pr) yours? (assoc :yours? true)
    step (assoc :step step) lowered (assoc :lowered lowered) methods (assoc :methods methods)))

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

(defn- tried
  "What came of searching a case, if a note of that was kept."
  [{:race/keys [tried tried-best tried-hits tried-runs tried-each tried-seconds tried-with tried-at]}]
  (when tried
    {:verdict tried :best tried-best :hits tried-hits :runs tried-runs :each tried-each
     :seconds tried-seconds :with tried-with :at tried-at}))

(defn- describe-case [{:race/keys [case version unit checker kind topic structure terms reference baseline state race chance known busy? worked-at worked-in] :resource/keys [id label] :as c} titles solutions pulls]
  (let [steps   (steps c solutions)
        record  (peek steps)
        to-beat (or (:cost record) reference baseline)
        claims  (->> (judge to-beat (filter claim? solutions))
                     (sort-by (juxt #(.indexOf [:leads :second :unknown :behind] (:standing %)) :race/cost :resource/id))
                     (mapv #(cond-> (assoc (brief %) :standing (:standing %))
                              (:race/pr %) (assoc :review (review-of (pulls (:race/pr %)))))))]
    {:id id :label label :case case :race race :title (titles [race version]) :unit unit
     :checker checker :kind kind :topic topic :structure structure :terms terms
     :baseline baseline :reference reference :to-beat to-beat :steps steps :record record
     :optimal? (= "proven optimal" state)
     :chance   chance :known known :tried (tried c) :busy? (boolean busy?)
     ;; before the record it may be what led to it
     :worked   (when (and worked-at (< (:at record 0) worked-at)) {:at worked-at :in worked-in})
     :saved    (when (and record reference (pos? reference)) (/ (- reference (:cost record)) reference))
     :lost?    (boolean (and (not (:yours? record)) (some #(and (merged? %) (:race/yours? %)) solutions)))
     :claims   claims
     ;; merged, but no better than what was there by then
     :passed   (let [took (into #{} (map :id) steps)]
                 (into [] (comp (filter merged?) (map :resource/id) (remove took)) solutions))}))

(defn- describe-people [cases solutions people]
  (let [records (frequencies (keep (comp :by :record) cases))]
    (->> (for [[who own] (group-by :race/by solutions) :when who
               ;; those about how to search have no case, and earn nothing
               :let [proved (filter #(and (merged? %) (:race/case %)) own)]]
           {:login who :id (get people who) :yours? (boolean (some :race/yours? own))
            :proved (count proved) :points (* points (count proved))
            :records (get records who 0) :cases (count (distinct (map of-case proved)))
            :claims (count (filter #(= "open" (:race/state %)) own))
            :last (reduce max 0 (keep :race/at (filter merged? own)))})
         (sort-by (juxt (comp - :points) (comp - :records) :login))
         vec)))

(def kinships
  "The links that say two cases or solutions are alike, the closest first."
  ["same problem as" "variant of" "same tensor as" "same shape as" "same plan as" "resembles"])

(defn- same-measure?
  "Whether costs of two cases can be compared. Even for the same problem, races may count
  different things."
  [a b]
  (and (:unit a) (:reference a) (apply = (map (juxt :unit :baseline :reference) [a b]))))

(defn- fits?
  "Whether a plan for case `a` could be one for `b`. A circuit may count on a×b being b×a,
  which the bilinear races don't allow. The other way around is fine. An order of rows is
  of no use where they read in another order: tried on four cases, it cost more than what was there."
  [why a b]
  (not (or (and (= "ArithmeticCircuit" (:checker a)) (= "BilinearTensor" (:checker b)))
           (and (= "same shape as" why) (= "PermutationCache" (:checker a) (:checker b)) (not= (:terms a) (:terms b))))))

(defn- improved-since
  "The records of case `a` that came after the one of `b`, if `a` had one before that too:
  otherwise it may just have been solved later, not better."
  [a b]
  (when-let [at (:at (:record b))]
    (let [[before after] (split-with #(<= (:at %) at) (:steps a))]
      (when (seq before) (seq after)))))

(defn- first-of
  "Gives one id for all that are alike by `rels`, also when that is through others: links only
  lead to the first of a kind."
  [links rels]
  (let [next (reduce (fn [m [a b]] (-> m (update a (fnil conj #{}) b) (update b (fnil conj #{}) a)))
                     {} (for [[a rel b] links :when (rels rel)] [a b]))
        up   (reduce (fn [up id]
                       (if (up id)
                         up
                         (loop [seen #{id} todo [id]]
                           (if-let [at (peek todo)]
                             (let [more (remove seen (next at))] (recur (into seen more) (into (pop todo) more)))
                             (into up (map #(vector % id)) seen)))))
                     {} (sort (keys next)))]
    #(get up % %)))

(defn transfers
  "Cases that may gain from what improved a case like them, as {:to :from :why :gain :steps}, one
  for each, the most promising first. `links` are [id kinship id] of cases and solutions, and
  `case-of` gives the id of the case that a solution is for. :gain is only there when the plan
  should take the record as it is, and :ahead when costs of the same shape can be compared; all others are a hint of where to look."
  [cases links case-of]
  (let [by-id   (into {} (map (juxt :id identity)) cases)
        on-case #(if (by-id %) % (case-of %))
        rank    #(.indexOf kinships %)
        problem (first-of links #{"same problem as"})
        kernel  (first-of links #{"same problem as" "variant of"})
        tensor  (first-of links #{"same problem as" "same tensor as"})
        shape   (first-of links #{"same problem as" "variant of" "same tensor as" "same shape as"})
        plan    (first-of links #{"same plan as"})
        similar (into #{} (for [[a rel b] links :when (= "resembles" rel)] #{a b}))
        ;; the one has already what the other could give
        level?  (fn [a b] (or (= (plan a) (plan b)) (contains? similar #{a b})))
        alike   (concat (for [[_ group] (group-by shape (map :id cases)), a group, b group :when (not= a b)]
                          [a (cond (= (problem a) (problem b)) "same problem as"
                                   (= (kernel a) (kernel b))   "variant of"
                                   (= (tensor a) (tensor b))   "same tensor as"
                                   :else                       "same shape as") b])
                        (for [[_ group] (group-by plan (distinct (mapcat (fn [[a rel b]] (when (= "same plan as" rel) [a b])) links)))
                              a group, b group]
                          [(on-case a) "same plan as" (on-case b)])
                        (for [[a rel b] links :when (= "resembles" rel), pair [[a b] [b a]]]
                          [(on-case (first pair)) rel (on-case (second pair))]))
        found   (for [[[a b] ties] (group-by (juxt first last) alike)
                      :let [from (by-id a) to (by-id b) why (first (sort-by rank (map second ties)))]
                      :when (and from to (not= a b) (fits? why from to) (:record from) (not (:optimal? to))
                                 (not (and (:record to) (level? (:id (:record from)) (:id (:record to))))))
                      :let [gain  (when (and (= "same problem as" why) (same-measure? from to))
                                    (- (:to-beat to) (:cost (:record from))))
                            ;; the order that rows are to end up in may still differ
                            ahead (when (and (:unit from) (= (:unit from) (:unit to))
                                               (or (= "same tensor as" why)
                                                   (and (= "same shape as" why) (:terms from) (= (:terms from) (:terms to)))))
                                    (- (:to-beat to) (:cost (:record from))))
                            steps (improved-since from to)]
                      ;; with costs that can be compared there is nothing to guess
                      :when (if-let [less (or gain ahead)] (pos? less) steps)]
                  (cond-> {:to b :from a :why why :steps (count steps)
                           :by (:by (:record from)) :was (:from (first steps)) :cost (:cost (:record from)) :at (:at (:record from))}
                    ahead (assoc :ahead ahead :here (:to-beat to))
                    gain  (assoc :gain gain)))
        order   (juxt #(cond (:gain %) 0 (:ahead %) 1 :else 2) #(- (:gain % 0)) #(- (/ (:ahead % 0) (:here % 1))) (comp rank :why) (comp - :at) :from)]
    (->> (group-by :to found)
         (map (fn [[to found]]
                (let [[best & others] (sort-by order found)]
                  (assoc best :others (count others) :to-label (:label (by-id to))
                         :from-label (:label (by-id (:from best))) :since (:at (:record (by-id to)))))))
         (sort-by (juxt order :to))
         vec)))

(defn- middle [xs] (when (seq xs) (nth (sort xs) (quot (count xs) 2))))

(defn classes
  "How the cases of each class are doing, by `k`, which is :kind or :topic, the largest first.
  :fresh are those whose reference nobody has beaten. :moves say by how many percent records fell
  that weren't the first, in the middle, for a new plan and for one that was reworked. :ways say
  how records were found, how many that way and how many of these fell since. Only :told of all
  :steps say how."
  [cases k]
  (->> (group-by k cases)
       (keep (fn [[class cases]]
               (when class
                 (let [open  (remove :optimal? cases)
                       steps (mapcat :steps cases)
                       by    (group-by :step steps)
                       falls (for [{:keys [steps]} cases
                                   [s after] (map vector steps (concat (rest steps) [nil]))
                                   m         (:methods s)]
                               [m (if after 1 0)])]
                   {:class class :cases (count cases) :open (count open) :fresh (count (remove :record open))
                    :yours (count (filter (comp :yours? :record) cases))
                    :steps (count steps) :told (count (filter :methods steps)) :last (reduce max 0 (keep :at steps))
                    :moves (into {} (for [step ["new plan" "reworked"] :let [found (keep :lowered (by step))] :when (seq found)]
                                      [step {:n (count found) :by (middle found)}]))
                    :ways  (->> (group-by first falls)
                                (map (fn [[m found]] {:method m :n (count found) :fell (reduce + (map second found))}))
                                (sort-by (juxt (comp - :n) :method))
                                vec)}))))
       (sort-by (juxt (comp - :open) :class))
       vec))

(defn- effort
  "How much there is against working on a case: 0 for a good chance that nobody took, or where
  a search has shown that it isn't through: it ended lower only now and then, or not even at
  what someone else found."
  [{:keys [chance tried]}]
  (let [{:keys [verdict hits runs]} tried]
    (if (or (= "fell short" verdict)
            (and (#{"found better" "rarely equalled"} verdict) hits (<= (* 2 hits) runs)))
      0
      (+ (get {"good" 0 "fair" 1 "hardly" 3} chance 2)
         (get {"levelled off" 2 "only equalled" 1} verdict 0)))))

(defn prospects
  "What to work on, the most promising first. Cases that are the same problem in all but names,
  prices or limits are one: whatever works on the case that is named is worth trying on `:others`.
  What somebody has a better solution for already is `:taken`, and comes last, after what is
  `:busy?` because someone works on it right now, whoever that is. Cases of one race
  that promise the same are a line too, with the rest as `:sisters`: who beats one mostly beats the
  others right after."
  [cases links]
  (let [kind (first-of links #{"same problem as" "variant of" "same tensor as" "same shape as"})]
    (->> (group-by (comp kind :id) (remove :optimal? cases))
         (map (fn [[_ group]]
                (let [claim   (fn [c] (first (filter #(= :leads (:standing %)) (:claims c))))
                      [c & others] (sort-by (juxt #(if (claim %) 1 0) effort :label) group)
                      taken   (claim c)]
                  (cond-> (assoc (select-keys c [:race :id :label :title :chance :known :tried :worked :to-beat :structure])
                                 :effort (effort c)
                                 :busy? (boolean (some :busy? group))
                                 :others (mapv #(select-keys % [:id :label]) others))
                    taken (assoc :taken (select-keys taken [:id :by :state :yours?]))))))
         (group-by (juxt :race :title :effort :busy? (comp (juxt :by :state) :taken) :known))
         (map (fn [[_ lines]]
                (let [[c & sisters] (sort-by :label lines)
                      own (into #{} (map :id) lines)]
                  (assoc c :sisters (mapv #(select-keys % [:id :label]) sisters)
                         :others (into [] (comp (mapcat :others) (remove (comp own :id)) (distinct)) lines)))))
         ;; what is known to be possible comes before what is only likely
         (sort-by (juxt #(cond (:taken %) 2 (:busy? %) 1 :else 0) :effort #(if (:known %) 0 1) (comp - count :others) :label))
         vec)))

(defn board
  "Everything the panel shows. `entities` are the races, cases and solutions, `pulls` what is
  known of a pull request by its number, `links` which of the entities are alike, and `people` the
  ids of those who are on the graph, by what solutions call them."
  [entities pulls links & [people]]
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
       :people (describe-people cases solutions people)
       :recent (->> (for [c cases, s (:steps c)] (assoc s :case (:label c) :case-id (:id c)))
                    (sort-by (comp - :at)) (take 40) vec)
       :transfers (let [id-of   (into {} (map (juxt of-case :resource/id)) (:case kind))
                        case-of (into {} (map (juxt :resource/id (comp id-of of-case))) solutions)]
                    (transfers cases links case-of))
       :prospects (prospects cases links)
       :classes {:kind (classes cases :kind) :topic (classes cases :topic)}
       :cases  cases})))

(def filters
  "Which cases to list, as [key label test]."
  [[:all "All" (constantly true)]
   [:claims "With claims" (comp seq :claims)]
   [:yours "You hold" (comp :yours? :record)]
   [:lost "You lost" :lost?]
   [:untried "Not tried here" #(not (or (:tried %) (:worked %) (:optimal? %)))]
   [:busy "Being worked on" :busy?]
   [:unclaimed "No record yet" #(and (nil? (:record %)) (not (:optimal? %)))]
   [:optimal "Proven optimal" :optimal?]])

(defn pick
  "The cases that pass filter `k`, are of one class if that is given, as [:kind or :topic, which],
  and have all words of `text` somewhere."
  [cases k text & [[sort class]]]
  (let [passes? (some (fn [[id _ f]] (when (= k id) f)) filters)
        words   (remove str/blank? (str/split (str/lower-case text) #"\s+"))]
    (filterv (fn [{:keys [label title record kind topic structure] :as c}]
               (and (passes? c)
                    (or (nil? class) (= class (get c sort)))
                    (let [all (str/lower-case (str/join " " [label title (:by record) kind topic structure]))]
                      (every? #(str/includes? all %) words))))
             cases)))
