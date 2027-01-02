(ns olympiad.dsl
  "Trials that read like code, and are data: `deftrial` makes a map of olympiad.plan of what is in
  it, and nothing of that runs by being written. What does run are actions, made with `defaction`.

    (defaction poll \"Asks git once.\" [] (git/poll!))

    (deftrial nothing-new
      \"Finding that nothing changed costs next to nothing.\"
      {:level :integration :tags #{:git}}
      (given [clones (world/clones {:repos 20})]
        (poll))
      (perform
        (sample :again {:times 10} (poll)))
      (cleanup (world/remove clones))
      (expect (<= (median :again :cpu-ms) 40)))"
  (:require [clojure.string :as str]
            [cljs.analyzer.api :as ana]
            [olympiad.plan :as plan]))

(defn- refuse [form & why] (throw (ex-info (str (str/join why) ": " (pr-str form)) {:form form})))

(def ^:private own "What steps are called that are no action." '#{let sample repeat parallel until record pause gc})

(defmacro defaction
  "A function that plans can name, as :its-namespace/name. It may give a promise. What it takes
  and gives should be data, apart from what is only handed to another action."
  [name & more]
  (let [[doc [args & body]] (if (string? (first more)) [(first more) (rest more)] ["" more])]
    (when (own name) (refuse name "Steps of that name mean something else"))
    `(do (defn ~(vary-meta name assoc :olympiad/action true) ~doc ~args ~@body)
         (olympiad.registry/action! ~(keyword (str *ns*) (str name)) {:f ~name :doc ~doc :args '~args}))))

(defn- data
  "An argument: what it says, with names of what was given as references."
  [names form]
  (cond
    (symbol? form) (if (contains? names form) [:ref (keyword form)] (refuse form "Not the name of anything that was given"))
    (map? form)    (into {} (map (fn [[k v]] [(data names k) (data names v)])) form)
    (vector? form) (mapv #(data names %) form)
    (set? form)    (into #{} (map #(data names %)) form)
    (seq? form)    (refuse form "An argument is data; give the result of an action a name instead")
    :else          form))

(defn- action-id [env form]
  (let [found (ana/resolve env (first form))]
    (when-not (get-in found [:meta :olympiad/action]) (refuse form "Not a step, nor an action made with defaction"))
    (keyword (str (:ns found)) (name (:name found)))))

(declare steps)

(defn- bindings [env names pairs]
  (when-not (and (vector? pairs) (even? (count pairs)) (every? symbol? (take-nth 2 pairs))) (refuse pairs "Needs names and steps, two by two"))
  (reduce (fn [[names done] [n form]]
            [(conj names n) (conj done [(keyword n) (first (steps env names [form]))])])
          [names []] (partition 2 pairs)))

(defn- options-and-steps [env names more]
  (let [[options more] (if (map? (first more)) [(first more) (rest more)] [{} more])]
    [(data names options) (steps env names more)]))

(defn- step [env names form]
  (when-not (and (seq? form) (symbol? (first form))) (refuse form "Not a step"))
  (let [[op & args] form]
    (case op
      let      (let [[names pairs] (bindings env names (first args))] [:let pairs (steps env names (rest args))])
      sample   (let [[options more] (options-and-steps env names (rest args))] [:sample (first args) options more])
      repeat   [:repeat (first args) (steps env names (rest args))]
      parallel [:parallel (steps env names args)]
      until    (let [[options [s]] (options-and-steps env names args)] [:until options s])
      record   [:record (first args) (second args) (first (steps env names (drop 2 args)))]
      pause    [:pause (first args)]
      gc       [:gc]
      (into [:do (action-id env form)] (map #(data names %)) args))))

(defn- steps [env names forms] (mapv #(step env names %) forms))

(defn- value [form]
  (cond
    (number? form) form
    (seq? form)    (let [op (keyword (first form))]
                     (cond (plan/stats op)      (vec (cons op (rest form)))
                           (plan/arithmetic op) (into [op] (map value) (rest form))
                           :else                (refuse form "Not a statistic or a sum")))
    :else          (refuse form "Not a number or a statistic")))

(defn- bound [form]
  (let [relation (when (seq? form) (keyword (first form)))]
    (when-not (and (plan/relations relation) (= 3 (count form))) (refuse form "Not a bound, like (<= (median :poll :cpu-ms) 40)"))
    [relation (value (nth form 1)) (value (nth form 2))]))

(defn trial-of
  "The data of a trial as it was written."
  [env id doc {:keys [level tags timeout-ms] :as options} sections]
  (when-let [odd (seq (remove #{:level :tags :timeout-ms} (keys options)))] (refuse odd "Not options of a trial"))
  (let [by     (into {} (map (fn [[head & body]] [head body])) sections)
        _      (when-let [odd (seq (remove '#{given perform cleanup expect} (keys by)))] (refuse odd "Not parts of a trial"))
        before (get by 'given)
        [pairs more] (if (vector? (first before)) [(first before) (rest before)] [[] before])
        [names pairs] (bindings env #{} pairs)
        given  (into pairs (map (fn [s] [:_ s])) (steps env names more))
        trial  (cond-> {:trial/id id :trial/level (or level :unit)
                        :trial/perform (steps env names (get by 'perform)) :trial/expect (mapv bound (get by 'expect))}
                 doc               (assoc :trial/doc doc)
                 (seq tags)        (assoc :trial/tags (set tags))
                 timeout-ms        (assoc :trial/timeout-ms timeout-ms)
                 (seq given)       (assoc :trial/given given)
                 (get by 'cleanup) (assoc :trial/cleanup (steps env names (get by 'cleanup))))]
    (when-let [wrong (seq (plan/problems (plan/plan [trial])))] (refuse id (str/join ", " wrong)))
    trial))

(defmacro deftrial
  "See the namespace. A mistake in one is an error when it is compiled."
  [name & more]
  (let [[doc more]     (if (string? (first more)) [(first more) (rest more)] [nil more])
        [options more] (if (map? (first more)) [(first more) (rest more)] [{} more])
        trial          (trial-of &env (keyword (str *ns*) (str name)) doc options more)]
    `(do (def ~name '~trial) (olympiad.registry/trial! ~name))))
