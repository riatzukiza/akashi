(ns olympiad.interpret
  "What the steps of a plan mean. That depends on who asks: `run!` does them, `explain` tells what
  they would do, and `unknown` looks for names that nothing has. Each is a map from the kind of
  step to a function, so another meaning is another map, and plans stay as they are."
  (:refer-clojure :exclude [run!])
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [olympiad.registry :as registry]))

(defn- promise? [x] (and (some? x) (fn? (.-then ^js x))))

(defn after "`f` of a value, or a promise of that when it is one." [x f] (if (promise? x) (.then x f) (f x)))

(defn in-turn
  "Like `reduce`, for an `f` that may give a promise. Waits only for those: thousands of steps that
  don't are as quick as a loop."
  [f init xs]
  (loop [so-far init xs (seq xs)]
    (if-not xs
      so-far
      (let [result (f so-far (first xs)) more (next xs)]
        (if (promise? result) (.then result #(in-turn f % more)) (recur result more))))))

(defn- reference? [x] (and (vector? x) (= 2 (count x)) (= :ref (first x)) (keyword? (second x))))

(defn- filled-in [names x]
  (cond
    (reference? x) (if (contains? names (second x)) (get names (second x)) (throw (ex-info (str "Nothing was given as " (second x)) {})))
    (map? x)       (into {} (map (fn [[k v]] [(filled-in names k) (filled-in names v)])) x)
    (vector? x)    (mapv #(filled-in names %) x)
    (set? x)       (into #{} (map #(filled-in names %)) x)
    :else          x))

(defn- mean [meaning context [op :as step]] ((get meaning op) meaning context step))
(defn- all "Of the last of the steps." [meaning context steps] (in-turn (fn [_ step] (mean meaning context step)) nil steps))

(defn- with-names [meaning context pairs]
  (in-turn (fn [context [k step]] (after (mean meaning context step) #(assoc-in context [:names k] %))) context pairs))

;; --- doing it -----------------------------------------------------------------

(defn- sleep [ms] (js/Promise. (fn [resolve] (js/setTimeout resolve ms))))

(defn- pass!
  "Does the steps once, and adds what that took to the samples."
  [meaning {:keys [samples] :as context} label subject steps]
  (-> ((:start subject))
      (.then (fn [stop] (.then (js/Promise.resolve (all meaning context steps)) (fn [_] (stop)))))
      (.then (fn [metrics] (swap! samples update label #(merge-with into % (update-vals metrics vector)))))))

(def ^:private doing
  {:do       (fn [_ {:keys [names]} [_ id & args]]
               (let [{:keys [f]} (get @registry/actions id)]
                 (when-not f (throw (ex-info (str "There is no action " id) {})))
                 (apply f (map #(filled-in names %) args))))
   :let      (fn [meaning context [_ pairs steps]] (after (with-names meaning context pairs) #(all meaning % steps)))
   :sample   (fn [meaning {:keys [self names around passes] :as context} [_ label {:keys [times warmup of] :or {times 1 warmup 0}} steps]]
               (let [subject (if of (filled-in names of) self)
                     times   (if (and passes (< 1 times)) passes times)
                     again   (fn [n f] (in-turn (fn [_ _] (f)) nil (range n)))]
                 (-> (js/Promise.resolve (again warmup #(all meaning context steps)))
                     (.then #((:begin around) label subject))
                     (.then #(again times (fn [] (pass! meaning context label subject steps))))
                     (.then #((:end around) label subject)))))
   :repeat   (fn [meaning context [_ n steps]] (in-turn (fn [_ _] (all meaning context steps)) nil (range n)))
   :parallel (fn [meaning context [_ steps]] (js/Promise.all (into-array (map #(js/Promise.resolve (mean meaning context %)) steps))))
   :until    (fn [meaning context [_ {:keys [within every] :or {within 30000 every 50}} step]]
               (let [end (+ within (js/performance.now))]
                 (letfn [(look [] (.then (js/Promise.resolve (mean meaning context step))
                                         (fn [found]
                                           (cond
                                             found                        found
                                             (< end (js/performance.now)) (throw (ex-info (str "Not within " within " ms: " (pr-str step)) {}))
                                             :else                        (.then (sleep every) look)))))]
                   (look))))
   :record   (fn [meaning {:keys [samples] :as context} [_ label metric step]]
               (after (mean meaning context step)
                      (fn [n]
                        (when-not (number? n) (throw (ex-info (str "To record " label " " metric " takes a number, not " (pr-str n)) {})))
                        (swap! samples update-in [label metric] (fnil conj []) n)
                        n)))
   :pause    (fn [_ _ [_ ms]] (sleep ms))
   :gc       (fn [_ _ _] (when (exists? js/gc) (js/gc)))})

(defn run!
  "Resolves to {label {metric [number ...]}}. `context` has :self, what is measured unless a sample
  says otherwise, and :around, what to do before and after a sample. With :passes that is how often
  to sample what is sampled more than once."
  [{:trial/keys [given perform cleanup]} context]
  (let [samples (atom {})
        context (assoc context :samples samples :names {})
        ;; what was given before one of them failed has to be cleaned up too
        reached (atom context)
        tidy    (fn [] (in-turn (fn [_ step]
                                  (-> (js/Promise.resolve) (.then #(mean doing @reached step))
                                      (.catch #(js/console.error "cleaning up:" (.-message %)))))
                                nil cleanup))]
    (-> (js/Promise.resolve)
        (.then #(in-turn (fn [_ [k step]] (after (mean doing @reached step) (fn [v] (swap! reached assoc-in [:names k] v)))) nil given))
        (.then #(all doing @reached perform))
        (.then (fn [_] (js/Promise.resolve (tidy))) (fn [e] (.then (js/Promise.resolve (tidy)) #(throw e))))
        (.then (fn [_] @samples)))))

;; --- telling about it ---------------------------------------------------------

(defn- shown [x]
  (pr-str (walk/postwalk #(if (reference? %) (symbol (name (second %))) %) x)))

(defn- indented [lines] (map #(str "  " %) lines))

(def ^:private telling
  (let [all (fn [meaning steps] (mapcat #(mean meaning nil %) steps))
        one (fn [meaning step] (str/trim (str/join " " (mean meaning nil step))))]
    {:do       (fn [_ _ [_ id & args]] [(str/join " " (cons (subs (str id) 1) (map shown args)))])
     :let      (fn [m _ [_ pairs steps]] (concat (for [[k s] pairs] (str (name k) " = " (one m s))) (all m steps)))
     :sample   (fn [m _ [_ label {:keys [times warmup of] :or {times 1 warmup 0}} steps]]
                 (cons (str "measure " label ", " times (if (= 1 times) " time" " times") (when (pos? warmup) (str " after " warmup " to warm up")) (when of (str ", of " (shown of))))
                       (indented (all m steps))))
     :repeat   (fn [m _ [_ n steps]] (cons (str n " times") (indented (all m steps))))
     :parallel (fn [m _ [_ steps]] (cons "all at once" (indented (all m steps))))
     :until    (fn [m _ [_ {:keys [within] :or {within 30000}} step]] [(str "wait, no longer than " within " ms, until " (one m step))])
     :record   (fn [m _ [_ label metric step]] [(str "note as " label " " metric ": " (one m step))])
     :pause    (fn [_ _ [_ ms]] [(str "wait " ms " ms")])
     :gc       (fn [_ _ _] ["collect garbage"])}))

(defn told-value "An expression in a bound, like `median of :again :cpu-ms`." [x]
  (cond (number? x) (str x)
        (#{:+ :- :* :/} (first x)) (str/join (str " " (name (first x)) " ") (map told-value (rest x)))
        :else (let [[s label metric] x] (str (name s) " of " label " " metric))))

(defn told-bound [[relation left right]] (str (told-value left) " " (name relation) " " (told-value right)))

(defn explain
  "Lines that say what a trial does, without doing it."
  [{:trial/keys [id doc level tags given perform cleanup expect]}]
  (concat [(str (subs (str id) 1) "  (" (name level) (when (seq tags) (str ", " (str/join " " (map name (sort tags))))) ")")]
          (when doc [(str "  " doc)])
          (when (seq given) (cons "  given" (indented (indented (for [[k step] given] (str (when (not= :_ k) (str (name k) " = ")) (str/join "; " (mean telling nil step))))))))
          (cons "  perform" (indented (indented (mapcat #(mean telling nil %) perform))))
          (when (seq cleanup) (cons "  cleanup" (indented (indented (mapcat #(mean telling nil %) cleanup)))))
          (when (seq expect) (cons "  expect" (indented (indented (map told-bound expect)))))))

;; --- looking for what isn't there ---------------------------------------------

(def ^:private looking
  (let [refs  (fn [names x] (for [r (tree-seq coll? seq x) :when (and (reference? r) (not (contains? names (second r))))] (str "nothing is given as " (name (second r)))))
        all   (fn [meaning names steps] (mapcat #(mean meaning names %) steps))
        pairs (fn [meaning names ps] (reduce (fn [[names found] [k s]] [(conj names k) (into found (mean meaning names s))]) [names []] ps))]
    {:pairs    (fn [m names ps] (pairs m names ps))
     :do       (fn [_ names [_ id & args]] (concat (when-not (contains? @registry/actions id) [(str "there is no action " id)]) (refs names (vec args))))
     :let      (fn [m names [_ ps steps]] (let [[names found] (pairs m names ps)] (concat found (all m names steps))))
     :sample   (fn [m names [_ _ options steps]] (concat (refs names options) (all m names steps)))
     :repeat   (fn [m names [_ _ steps]] (all m names steps))
     :parallel (fn [m names [_ steps]] (all m names steps))
     :until    (fn [m names [_ _ step]] (mean m names step))
     :record   (fn [m names [_ _ _ step]] (mean m names step))
     :pause    (fn [_ _ _] nil)
     :gc       (fn [_ _ _] nil)}))

(defn unknown
  "What a trial names that isn't there, as texts."
  [{:trial/keys [given perform cleanup]}]
  (let [[names found] ((:pairs looking) looking #{} given)]
    (distinct (concat found (mapcat #(mean looking names %) (concat perform cleanup))))))
