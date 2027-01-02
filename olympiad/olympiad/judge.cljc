(ns olympiad.judge
  "Whether what was measured is within bounds. Pure.

  Times in bounds are those of the computer that `olympiad.measure/reference-ms` is from. Another
  one is so many times as fast, its :speed, and its times are made comparable before they are
  judged. Counts and proportions are the same everywhere, so bounds on those can be tight."
  (:require [clojure.string :as str]))

(defn- at [sorted share]
  (let [place (* share (dec (count sorted))) low (long place) part (- place low)]
    (if (zero? part) (nth sorted low) (+ (* (- 1 part) (nth sorted low)) (* part (nth sorted (inc low)))))))

(defn stat
  "One of olympiad.plan/stats of some numbers, or nil if there are none."
  [which xs]
  (when-let [xs (seq (remove nil? xs))]
    (let [sorted (vec (sort xs)) sum (reduce + xs)]
      (case which
        :median (at sorted 0.5)
        :p95    (at sorted 0.95)
        :mean   (/ sum (count xs))
        :min    (first sorted)
        :max    (peek sorted)
        :sum    sum
        :n      (count xs)))))

(defn time? "Whether a metric is one that a faster computer has less of." [metric] (str/ends-with? (name metric) "-ms"))

(defn value
  "Of an expression in a bound, given {label {metric numbers}}. nil if something wasn't measured."
  [samples {:keys [speed] :or {speed 1}} expression]
  (letfn [(go [x]
            (if (number? x)
              x
              (let [[op & args] x]
                (if (#{:+ :- :* :/} op)
                  (let [vs (map go args)]
                    (when (every? some? vs) (apply (case op :+ + :- - :* * :/ /) vs)))
                  (let [[label metric] args found (stat op (get-in samples [label metric]))]
                    (if (and found (not= :n op) (time? metric)) (* ^number found speed) found))))))]
    (go expression)))

(defn- timed? [x] (and (vector? x) (if (#{:+ :- :* :/} (first x)) (boolean (some timed? (rest x))) (and (not= :n (first x)) (time? (peek x))))))

(defn judge
  "{:bound :left :right :ok?} of each bound. `slack` is by how much times may be over a fixed limit,
  for where other programs are in the way: 1.5 lets them take half as long again."
  [samples bounds {:keys [slack] :or {slack 1} :as options}]
  (vec (for [[relation left right :as bound] bounds]
         (let [give  (fn [x other upper?] (if (and x (number? other) (timed? (if upper? left right)) (not= 1 slack)) (* x slack) x))
               a     (value samples options left)
               b     (value samples options right)
               ;; only a limit in milliseconds gives way, not a proportion between what was measured
               b     (if (#{:<= :<} relation) (give b right true) b)
               a     (if (#{:>= :>} relation) (give a left false) a)]
           {:bound bound :left a :right b
            :ok?   (boolean (and a b ((case relation :<= <= :< < :>= >= :> > := ==) a b)))}))))

(defn summary
  "{label {metric {stat number}}}, with times as the reference would have them."
  [samples {:keys [speed] :or {speed 1}}]
  (update-vals samples
               (fn [metrics]
                 (into {} (for [[metric xs] metrics :when (seq xs)]
                            [metric (into {} (for [s [:median :min :max :n]
                                                   :let [v (stat s xs)]]
                                               [s (if (and (time? metric) (not= :n s)) (* ^number speed ^number v) v)]))])))))

(defn slower
  "What takes more than it did, as {:label :metric :before :now}: by more than `tolerance`, 0.25
  being a quarter, and more than what is too little to tell."
  [before now tolerance]
  (vec (for [[label metrics] now, [metric {:keys [median]}] metrics
             :let [was (get-in before [label metric :median])]
             :when (and was (> median (* was (+ 1 tolerance)))
                        (< (if (time? metric) 2 0.5) (- median was)))]
         {:label label :metric metric :before was :now median})))
