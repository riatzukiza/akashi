(ns olympiad.plan
  "What to measure, as data. A trial has steps, which an interpreter in olympiad.interpret gives
  a meaning, and says within which bounds the results have to stay. A plan is a number of trials
  and can be a file: everything in it is EDN, and code is only named, as an action."
  (:require [clojure.string :as str]
            [malli.core :as m]
            [malli.error :as me]
            #?(:clj [clojure.edn :as edn] :cljs [cljs.reader :as edn])))

(def levels
  "From a function by itself, to some of the app with what it talks to made up, to all of it."
  [:unit :integration :e2e])

(def stats #{:median :mean :min :max :p95 :sum :n})
(def relations #{:<= :< :>= :> :=})
(def arithmetic #{:+ :- :* :/})

(def Step
  [:schema
   {:registry
    {::steps [:vector [:ref ::step]]
     ::step
     [:multi {:dispatch #(when (vector? %) (first %))}
      [:do       [:cat [:= :do] :qualified-keyword [:* :any]]]
      [:let      [:tuple [:= :let] [:vector [:tuple :keyword [:ref ::step]]] [:ref ::steps]]]
      [:sample   [:tuple [:= :sample] :keyword
                  [:map {:closed true}
                   [:times {:optional true} [:int {:min 1}]]
                   [:warmup {:optional true} [:int {:min 0}]]
                   ;; what is measured, if it is not this process: a reference to what an action gave
                   [:of {:optional true} [:tuple [:= :ref] :keyword]]]
                  [:ref ::steps]]]
      [:repeat   [:tuple [:= :repeat] [:int {:min 0}] [:ref ::steps]]]
      [:parallel [:tuple [:= :parallel] [:ref ::steps]]]
      [:until    [:tuple [:= :until]
                  [:map {:closed true} [:within {:optional true} [:int {:min 1}]] [:every {:optional true} [:int {:min 1}]]]
                  [:ref ::step]]]
      [:record   [:tuple [:= :record] :keyword :keyword [:ref ::step]]]
      [:pause    [:tuple [:= :pause] [:int {:min 0}]]]
      [:gc       [:tuple [:= :gc]]]]}}
   [:ref ::step]])

(defn- value? [x]
  (or (number? x)
      (and (vector? x)
           (let [[op & more] x]
             (cond (stats op)      (and (= 2 (count more)) (every? keyword? more))
                   (arithmetic op) (and (seq more) (every? value? more)))))
      false))

(def Value
  "A number, a statistic of what was sampled, or a sum of those."
  [:fn {:error/message "should be a number, like [:median :label :cpu-ms], or a sum of those"} value?])

(def Bound [:tuple (into [:enum] (sort-by str relations)) Value Value])

(def Trial
  [:map {:closed true}
   [:trial/id :qualified-keyword]
   [:trial/doc {:optional true} :string]
   [:trial/level (into [:enum] levels)]
   [:trial/tags {:optional true} [:set :keyword]]
   [:trial/timeout-ms {:optional true} [:int {:min 1}]]
   ;; names for what these give, which all other steps can refer to
   [:trial/given {:optional true} [:vector [:tuple :keyword Step]]]
   [:trial/perform [:vector {:min 1} Step]]
   [:trial/cleanup {:optional true} [:vector Step]] ; also after a failure
   [:trial/expect [:vector Bound]]])

(def Plan
  [:map {:closed true}
   [:olympiad/format [:= 1]]
   [:plan/name {:optional true} :string]
   ;; what the command line may say as well, and then that counts
   [:plan/options {:optional true} [:map-of :keyword :any]]
   [:plan/trials [:vector Trial]]])

(defn plan [trials & [more]] (merge {:olympiad/format 1 :plan/trials (vec (sort-by :trial/id trials))} more))

;; --- what is wrong with it ----------------------------------------------------

(defn- sampled
  "{label metrics} of steps, where metrics is :any for a sample: what is measured depends on of what."
  [steps]
  (reduce (fn [found [op a b c :as step]]
            (case op
              :sample (merge (assoc found a :any) (sampled c))
              :record (update found a #(if (= :any %) % (conj (or % #{}) b)))
              (:let :repeat) (merge found (sampled b))
              :parallel (merge found (sampled a))
              :until (merge found (sampled [b]))
              (do step found)))
          {} steps))

(defn- asked-of [value]
  (when (vector? value)
    (if (stats (first value)) [(vec (rest value))] (mapcat asked-of (rest value)))))

(defn problems
  "Why a plan can't be run, as texts: its form, a name twice, or bounds for what isn't measured."
  [plan]
  (if-let [wrong (m/explain Plan plan)]
    (let [told (me/humanize wrong)]
      (or (seq (for [[i t] (map-indexed vector (:plan/trials told)) :when t]
                 (str (or (get-in plan [:plan/trials i :trial/id]) (str "trial " i)) ": " (pr-str t))))
          [(pr-str told)]))
    (let [trials (:plan/trials plan)]
      (concat
       (for [[id n] (frequencies (map :trial/id trials)) :when (< 1 n)] (str id " is there " n " times"))
       (for [{:trial/keys [id perform expect given]} trials
             :let [has (sampled (into (mapv second given) perform))]
             [label metric] (distinct (mapcat asked-of (mapcat rest expect)))
             :let [metrics (get has label)]
             :when (not (or (= :any metrics) (contains? metrics metric)))]
         (str id " expects something of " label " " metric ", which it doesn't measure"))))))

;; --- as text ------------------------------------------------------------------

(defn write
  "As EDN that a person can read and change."
  [plan]
  (let [line (fn [indent x] (str indent (pr-str x)))]
    (str "{:olympiad/format " (:olympiad/format plan)
         (str/join (for [k [:plan/name :plan/options] :when (k plan)] (str "\n " k " " (pr-str (k plan)))))
         "\n :plan/trials\n ["
         (str/join "\n\n  "
                   (for [trial (:plan/trials plan)]
                     (str "{"
                          (str/join "\n   "
                                    (for [k [:trial/id :trial/doc :trial/level :trial/tags :trial/timeout-ms
                                             :trial/given :trial/perform :trial/cleanup :trial/expect]
                                          :when (contains? trial k) :let [v (k trial)]]
                                      (if (and (vector? v) (seq v))
                                        (str k "\n   [" (str/triml (str/join "\n" (map #(line "    " %) v))) "]")
                                        (str k " " (pr-str v)))))
                          "}")))
         "]}\n")))

(defn read-text
  "Only data comes of it, whatever is in there. Throws if that isn't a plan."
  [text]
  (let [plan (edn/read-string text) wrong (problems plan)]
    (when (seq wrong) (throw (ex-info (str "That is not a plan that can be run:\n  " (str/join "\n  " wrong)) {:problems wrong})))
    plan))

;; --- choosing -----------------------------------------------------------------

(defn suite "The trials of one namespace are a suite." [{:trial/keys [id]}] (namespace id))

(defn- like?
  "Whether a name has this in it. A star stands for anything, and then it is all of the name."
  [pattern text]
  (if (str/includes? pattern "*")
    (boolean (re-matches (re-pattern (str/join ".*" (map #(str/replace % #"[.\\+?^$()\[\]{}|]" (partial str "\\")) (str/split pattern #"\*" -1)))) text))
    (str/includes? text pattern)))

(defn choose
  "The trials that all of these let through: of one of the :levels, in one of the :suites, with one
  of the :tags and none of :not-tags, with a name like one of :like and like none of :not-like,
  and among :ids. What is missing or empty lets everything through, but for :ids, where only nil does."
  [trials {:keys [suites tags not-tags like not-like ids] wanted :levels}]
  (let [full #(subs (str (:trial/id %)) 1)
        any  (fn [xs f] (or (empty? xs) (boolean (some f xs))))]
    (filterv (fn [{:trial/keys [id level] its :trial/tags :as trial}]
               (and (any wanted #(= level %))
                    (any suites #(like? % (suite trial)))
                    (any tags #(contains? its %))
                    (not-any? #(contains? its %) not-tags)
                    (any like #(like? % (full trial)))
                    (not-any? #(like? % (full trial)) not-like)
                    (or (nil? ids) (contains? ids id))))
             trials)))
