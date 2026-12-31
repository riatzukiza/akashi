(ns akashi.graphs
  "What each graph view shows of the one graph: the kinds it hides, and rules that ask
  DataScript which nodes and links to pick and say what to do with them. Pure."
  (:require [cljs.reader :as reader]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [datascript.core :as d]
            [malli.core :as m]))

;; --- the views themselves ----------------------------------------------------

(def Graph
  [:map {:closed true}
   [:id pos-int?]
   [:name :string]
   [:hidden-kinds [:set :keyword]]
   [:rules [:vector [:map {:closed true}
                     [:id pos-int?]
                     [:does [:enum :only :hide :light :color]]
                     [:query :string]
                     [:color :string]
                     [:on? :boolean]]]]])

(def valid?
  (m/validator [:and [:vector {:min 1} Graph]
                [:fn (fn [graphs] (apply distinct? (map :id graphs)))]]))

(def most "Each draws with a WebGL context of its own, and a page only gets so many." 8)

(def colors ["#ffd23f" "#ff5fa2" "#3ddcff" "#8dff6a" "#ff8a3d" "#b48cff" "#ffffff"])

(defn- next-id [xs] (inc (reduce max 0 (map :id xs))))

(defn blank [id] {:id id :name (str "Graph " id) :hidden-kinds #{} :rules []})

(def reaches "How many links away from its windows a graph about some can show things." [1 2 3 4 5])

(defn about
  "A graph view about the windows in whatever has this id: a window, container or
  workspace. It leaves out what is more than :reach links away from what is known of
  them; nil is no limit."
  [id]
  (assoc (blank id) :reach 2))

(defn panel
  "What its window is called."
  [id]
  (keyword (str "graph-" id)))

(defn panel->id [k]
  (some-> (re-matches #"graph-(\d+)" (name k)) second js/parseInt))

(defn by-id [graphs id] (some #(when (= id (:id %)) %) graphs))

(defn change [graphs id f & args]
  (mapv #(if (= id (:id %)) (apply f % args) %) graphs))

(defn add
  "Starts out like the one it was made from."
  [graphs from]
  (if (< (count graphs) most)
    (conj graphs (merge (blank 1) (by-id graphs from) (select-keys (blank (next-id graphs)) [:id :name])))
    graphs))

(defn add-rule [{:keys [rules] :as graph} rule]
  (let [id (next-id rules)]
    (update graph :rules conj
            (merge {:does :light :query "" :color (nth colors (mod (dec id) (count colors)))}
                   (select-keys rule [:does :query])
                   {:id id :on? true}))))

;; --- asking ------------------------------------------------------------------

(def vocabulary
  "Rules any query can use, besides all that DataScript offers."
  '[;; the text of an attribute matches a pattern, whatever the case
    [(has ?x ?attr ?pattern)
     [?x ?attr ?value]
     [(str ?value) ?text]
     [(str "(?i)" ?pattern) ?source]
     [(re-pattern ?source) ?re]
     [(re-find ?re ?text)]]
    [(recent ?x ?attr ?hours)
     [?x ?attr ?at]
     [(- ?now ?at) ?age]
     [(* ?hours 3600000) ?limit]
     [(< ?age ?limit)]]
    [(link ?edge ?from ?rel ?to)
     [?edge :edge/from ?from] [?edge :edge/rel ?rel] [?edge :edge/to ?to]]
    [(near ?a ?b) [?l :edge/from ?a] [?l :edge/to ?b]]
    [(near ?a ?b) [?l :edge/to ?a] [?l :edge/from ?b]]
    [(inside ?x ?whole) [?l :edge/to ?whole] [?l :edge/rel "in"] [?l :edge/from ?x]]
    [(inside ?x ?whole)
     [?l :edge/to ?whole] [?l :edge/rel "in"] [?l :edge/from ?part] (inside ?x ?part)]
    ;; the races, cases or solutions of a class like "Row orders", "Attention" or "annealing"
    [(of-class ?x ?class) [(ground [:race/kind :race/topic]) [?attr ...]] [?x ?attr ?class]]
    [(of-class ?x ?class) [?x :race/methods ?all] [(str ?all) ?text] [(clojure.string/includes? ?text ?class)]]
    ;; all the way down, and all the way up. Each is quick when its first is known
    [(needs ?a ?b) [?l :edge/from ?a] [?l :edge/rel ?rel]
     [(contains? #{"requires" "uses macros from" "depends on" "develops with"} ?rel)] [?l :edge/to ?b]]
    [(needs ?a ?b) [?l :edge/from ?a] [?l :edge/rel ?rel]
     [(contains? #{"requires" "uses macros from" "depends on" "develops with"} ?rel)] [?l :edge/to ?x] (needs ?x ?b)]
    [(needed-by ?a ?b) [?l :edge/to ?a] [?l :edge/rel ?rel]
     [(contains? #{"requires" "uses macros from" "depends on" "develops with"} ?rel)] [?l :edge/from ?b]]
    [(needed-by ?a ?b) [?l :edge/to ?a] [?l :edge/rel ?rel]
     [(contains? #{"requires" "uses macros from" "depends on" "develops with"} ?rel)] [?l :edge/from ?x] (needed-by ?x ?b)]])

(def examples
  "[what it finds, what to do with it, query]"
  [["Name or tag contains…" :light "readme"]
   ["Around the selection" :only
    "(or [(ground ?selected) ?node]\n    (near ?selected ?node))"]
   ["Within two steps of the selection" :light
    "(near ?selected ?next)\n(near ?next ?node)"]
   ["All the selection needs" :light "(needs ?selected ?node)"]
   ["All that needs the selection" :light "(needed-by ?selected ?node)"]
   ["All inside the selection" :only
    "(or [(ground ?selected) ?node]\n    (inside ?node ?selected))"]
   ["Files changed in the last day" :color "(recent ?node :file/modified 24)"]
   ["Files over 100 KB" :color "[?node :file/size ?size]\n[(> ?size 100000)]"]
   ["Files by path" :hide "(has ?node :file/path \"/test/\")"]
   ["Files changed by open pull requests" :color
    "[?pr :resource/kind :pull-request]\n[?pr :github/state \"open\"]\n(link ?edge ?pr \"changes\" ?node)"]
   ["Race to Zero: cases where you hold the record" :color "[?node :resource/kind :case]\n[?node :race/yours? true]"]
   ["Race to Zero: cases where your record was beaten" :color "[?node :race/beaten? true]"]
   ["Race to Zero: your solutions that aren't merged" :color
    "[?node :resource/kind :solution]\n[?node :race/yours? true]\n[?node :race/state ?state]\n[(not= ?state \"merged\")]"]
   ["Race to Zero: solutions with the same plan" :color "(link ?edge ?node \"same plan as\" ?other)"]
   ["Race to Zero: solutions that resemble another" :color "(link ?edge ?node \"resembles\" ?other)"]
   ["Race to Zero: cases that are nearly the same problem" :color
    "(or (link ?edge ?node \"same problem as\" ?other)\n    (link ?edge ?node \"same tensor as\" ?other)\n    (link ?edge ?node \"variant of\" ?other))"]
   ["Race to Zero: cases with the same shape" :color "(link ?edge ?node \"same shape as\" ?other)"]
   ["Race to Zero: open cases with a good chance" :color "[?node :race/chance \"good\"]"]
   ["Race to Zero: cases where searching levelled off" :hide "[?node :race/tried \"levelled off\"]"]
   ["Race to Zero: cases that are being worked on" :color "[?node :race/busy? true]"]
   ["Race to Zero: all of one kind, topic or method" :color "(of-class ?node \"Row orders\")"]
   ["Race to Zero: records that will hardly fall" :hide "[?node :race/chance \"hardly\"]"]
   ["Race to Zero: solutions with a new plan" :color "[?node :race/step \"new plan\"]"]
   ["Race to Zero: files that became a solution" :color "(link ?edge ?solution \"drafted in\" ?node)"]
   ["Race to Zero: plans that were never sent in" :color
    "(link ?edge ?case \"worked on in\" ?node)\n(has ?node :file/path \"sbean$\")\n(not [?l :edge/to ?node] [?l :edge/rel \"drafted in\"])\n(not [?l :edge/to ?node] [?l :edge/rel \"written in\"])"]
   ["Race to Zero: matrix products in disguise" :color "(has ?node :race/structure \"matrix product\")"]
   ["Not linked to anything" :hide "[?node :resource/kind]\n(not (near ?node ?other))"]
   ["Links of one relation" :color "(link ?edge ?from \"requires\" ?to)"]
   ["Links you made" :color "[?edge :edge/origin :user]"]])

(defn- fail [message] (throw (ex-info message {})))

(defn- read-clauses [text]
  ;; the mark at the end shows that a stray bracket did not cut the query short
  (let [read (try (reader/read-string (str "[" text "\n:akashi/end]"))
                  (catch :default e (fail (str "This can't be read: " (ex-message e)))))]
    (when-not (= :akashi/end (peek read)) (fail "There is a closing bracket too many"))
    (pop read)))

(defn- clauses
  "Plain words look for a name or a tag; anything in brackets is Datalog."
  [text]
  (if (re-find #"^\s*[\[(]" text)
    (read-clauses text)
    (let [words (str/replace (str/trim text) #"[.*+?^${}()|\[\]\\]" "\\$&")]
      [(list 'or (list 'has '?node :resource/label words) (list 'has '?node :resource/tags words))])))

(defn mentions?
  "Whether a query uses `sym` itself, not just a longer name or a string with it in.
  Not when it can't be read, which `ask` reports."
  [text sym]
  (boolean (some #{sym} (tree-seq coll? seq (try (clauses text) (catch :default _ nil))))))

(defn- pick [db where rules sym attr]
  (when (some #{sym} (tree-seq coll? seq where))
    (into #{}
          (keep (fn [[e]] (when (number? e) (get (d/entity db e) attr))))
          (d/q {:find [sym] :in '[$ %] :where where} db rules))))

(defn ask
  "{:nodes ids :edges ids}, either of them nil if the query does not name it. nil when
  there is nothing to ask, or it is about the selection and there is none.
  Throws when the query makes no sense."
  [db text {:keys [selected now]}]
  (let [selected (when selected (d/entid db [:resource/id selected]))]
    (when-not (or (str/blank? text) (and (nil? selected) (mentions? text '?selected)))
      (let [known (cond-> {'?now now} selected (assoc '?selected selected))
            fill  #(walk/postwalk-replace known %)
            where (vec (fill (clauses text)))
            rules (fill vocabulary)
            found {:nodes (pick db where rules '?node :resource/id)
                   :edges (pick db where rules '?edge :edge/id)}]
        (when-not (or (:nodes found) (:edges found))
          (fail "Name what to pick ?node, or ?edge for links"))
        found))))

;; --- doing -------------------------------------------------------------------

(defn- does [found what k] (keep #(when (= what (:does %)) (get-in % [:found k])) found))

(defn shown?
  "Whether a node or link (`k` is :nodes or :edges) stays, as a function of its id.
  `found` are the rules that are on, each with what it :found."
  [found k]
  (let [only (does found :only k)
        hide (does found :hide k)]
    (fn [id] (and (every? #(contains? % id) only)
                  (not-any? #(contains? % id) hide)))))

(defn marks
  "{:light {:nodes ids :edges ids}, :colors {id color}}. :light is nil when no rule
  asks for it. A later rule paints over an earlier one."
  [found]
  {:light  (when (some #(and (= :light (:does %)) (:found %)) found)
             {:nodes (into #{} cat (does found :light :nodes))
              :edges (into #{} cat (does found :light :edges))})
   :colors (into {}
                 (for [{:keys [does color found]} found :when (= :color does)
                       ids (vals found), id ids]
                   [id color]))})
