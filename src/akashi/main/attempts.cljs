(ns akashi.main.attempts
  "What was tried on the cases of Race to Zero. A search that finds nothing leaves no solution,
  so without a note of it the next one can't know, and does the same again. Such notes are
  files that end in attempts.jsonl, with a line for each run of a search:

    {\"case\":\"G03-2\",\"version\":1,\"method\":\"row order annealing\",\"start\":\"random order\",\"seconds\":60,\"cost\":162,\"at\":1767132000000}

  A run whose start is \"best known\" began at the record of the time, its `record`."
  (:require [clojure.string :as str]))

(defn file? [p] (str/ends-with? p "attempts.jsonl"))

(defn runs
  "The runs in a file. The last line may be one that is still being written."
  [text]
  (for [line (str/split-lines (or text ""))
        :let [{:keys [case version cost seconds] :as run}
              (try (js->clj (js/JSON.parse line) :keywordize-keys true) (catch :default _ nil))]
        :when (and (map? run) (string? case) (number? cost))]
    (assoc run :version (or version 1) :seconds (or seconds 0))))

(def ^:private enough "Runs that must end the same before more of them seem useless." 2)

(defn- alone?
  "Whether a run got to its cost by itself. One that begins at the record can't end above it, so
  that it ends there says nothing."
  [run]
  (not= "best known" (:start run)))

(defn- verdict
  "How often runs agree says whether there is more to find. Of the row orders, the next, longer or
  better search went lower once in 56 times where runs agreed, but 17 of 40 times where few did."
  [to-beat best hits all]
  (cond
    (nil? to-beat)                               nil
    (< best to-beat)                             "found better"
    (> best to-beat)                             "fell short"
    (and (>= hits enough) (>= (* 4 hits) (* 3 all))) "levelled off"
    (<= (* 2 hits) all)                          "rarely equalled"
    :else                                        "only equalled"))

(defn- evidence
  "What the runs of one method say. Only the longest judge: short ones may all end at the same
  cost, and longer ones still go below that. And only those that got there alone, though one that
  went below the record it began at found something."
  [runs]
  (let [alone   (filter alone? runs)
        longest (reduce max (map :seconds (or (seq alone) runs)))
        judges  (filter #(>= (* 2 (:seconds %)) longest) alone)
        found   (filter #(or (alone? %) (some->> (:record %) (< (:cost %)))) runs)
        best    (reduce min (map :cost (or (seq found) runs)))]
    {:best best :longest longest :found? (boolean (seq found))
     :hits (count (filter #(= best (:cost %)) judges)) :judges (count judges)}))

(defn summary
  "What the runs for one case say, where `to-beat` is what it costs now. The method that got
  furthest speaks for all: that a weaker one missed what it found is no sign of more to find."
  [to-beat runs]
  (when (seq runs)
    (let [{:keys [best longest found? hits judges]}
          (first (sort-by (juxt (complement :found?) :best #(- (/ (:hits %) (max 1 (:judges %)))) (comp - :judges))
                          (map evidence (vals (group-by :method runs)))))]
      {:race/tried         (cond found?                         (verdict to-beat best hits judges)
                                  ;; the record they began at was broken since
                                  (and to-beat (< to-beat best)) "fell short"
                                  :else                          "only equalled")
       :race/tried-best    best
       :race/tried-hits    hits
       :race/tried-runs    judges
       :race/tried-each    longest
       :race/tried-seconds (js/Math.round (reduce + (map :seconds runs)))
       :race/tried-with    (not-empty (vec (sort (distinct (keep :method runs)))))
       :race/tried-at      (when-let [at (seq (keep :at runs))] (reduce max at))})))
