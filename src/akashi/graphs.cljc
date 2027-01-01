(ns akashi.graphs
  "What each graph view shows of the one graph: the kinds it hides, and rules that ask
  DataScript which nodes and links to pick and say what to do with them. Pure."
  (:require [akashi.health :as health]
            [akashi.patch :as patch]
            [cljs.reader :as reader]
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
   [:layout {:optional true} [:enum :force]] ; packed by what belongs to what without it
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

(defn subview
  "The graph view that has an id and not a number, as it is to begin with. That of all documents
  has no windows to start from but the one you read, and shows everything until you limit it."
  [id]
  (case id
    "documents" (assoc (blank id) :name "Documents" :reach nil)
    "discord"   (assoc (blank id) :name "Discord")
    (about id)))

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

(def hubs
  "Kinds that nearly everything is linked to, so that a way through them says little. The rule
  `plain` has them as well."
  #{:person :github-repo :repo :category :site :server :channel :member})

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
    ;; the open pull requests that can't be merged before this one, all the way up. By what their
    ;; branches are called: to go by the links of a graph this large takes seconds
    [(held-up-by ?pr ?x)
     [?x :github/waits-for "another pull request"]
     [(get-else $ ?x :github/base "") ?base] [(get-else $ ?pr :github/branch "") ?branch] [(= ?base ?branch)]
     [(get-else $ ?x :github/repo "") ?in] [(get-else $ ?pr :github/repo "") ?repo] [(= ?in ?repo)]]
    [(held-up-by ?pr ?x)
     [?y :github/waits-for "another pull request"]
     [(get-else $ ?y :github/base "") ?base] [(get-else $ ?pr :github/branch "") ?branch] [(= ?base ?branch)]
     [(get-else $ ?y :github/repo "") ?in] [(get-else $ ?pr :github/repo "") ?repo] [(= ?in ?repo)]
     (held-up-by ?y ?x)]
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
     [(contains? #{"requires" "uses macros from" "depends on" "develops with"} ?rel)] [?l :edge/from ?x] (needed-by ?x ?b)]
    ;; From here on, what goes into `get` or `get-else` has to be known by then. $from and $to
    ;; have the links from and to a node, see `links`
    [(plain ?x)
     [(get-else $ ?x :resource/kind :none) ?kind]
     [(contains? #{:person :github-repo :repo :category :site :server :channel :member} ?kind) ?hub] [(not ?hub)]]
    ;; itself, what is linked to it, and what is linked to that. Not by way of what nearly
    ;; everything is linked to, nor from a file to every commit that ever changed it
    [(close ?a ?b) [(identity ?a) ?b]]
    [(close ?a ?b) (beside ?a ?b)]
    [(close ?a ?b) (plain ?a) (beside ?a ?x) (plain ?x) [(get $from ?x) [[_ ?b] ...]]]
    [(close ?a ?b)
     (plain ?a) (beside ?a ?x) (plain ?x) [(get $to ?x) [[?rel ?b] ...]] [(not= ?rel "changed")]]
    ;; near, for what is known
    [(beside ?a ?b) [(get $from ?a) [[_ ?b] ...]]]
    [(beside ?a ?b) [(get $to ?a) [[_ ?b] ...]]]
    ;; a merged pull request came from this branch and ended at the commit it still points to.
    ;; By name alone it would be any `main` that something was merged from
    [(finished ?branch)
     [?branch :git/branch]
     [(get $from ?branch) [[?points ?tip] ...]] [(= ?points "points to")]
     [(get $to ?branch) [[?comes ?pr] ...]] [(= ?comes "comes from")]
     [?pr :github/state "merged"]
     [(get $from ?pr) [[?ends ?end] ...]] [(= ?ends "ends at")]
     [(= ?end ?tip)]]
    ;; browsers and the like start themselves many times over
    [(helper ?process)
     [?process :process/exe ?exe]
     [(get $from ?process) [[?rel ?parent] ...]] [(= ?rel "child of")]
     [?parent :process/exe ?exe]]
    ;; a guess: names like `main` and `staging` have no "/" and mean nothing across repositories
    [(same-work ?a ?b)
     [?a :github/branch ?name]
     [(clojure.string/includes? ?name "/")]
     [?a :resource/kind :pull-request]
     [?b :github/branch ?name]
     [?b :resource/kind :pull-request]
     [?a :github/repo ?repo] [?b :github/repo ?other] [(not= ?repo ?other)]]])

(def examples
  "[what it finds, what to do with it, query]"
  [["Name or tag contains…" :light "readme"]
   ["Around the selection" :only
    "(or [(ground ?selected) ?node]\n    (near ?selected ?node))"]
   ["Close to the selection" :light "(close ?selected ?node)"]
   ["The same work as the selection, in other repositories" :light "(same-work ?selected ?node)"]
   ["All the selection needs" :light "(needs ?selected ?node)"]
   ["All that needs the selection" :light "(needed-by ?selected ?node)"]
   ["All inside the selection" :only
    "(or [(ground ?selected) ?node]\n    (inside ?node ?selected))"]
   ["Files changed in the last day" :color "(recent ?node :file/modified 24)"]
   ["Files that agents edited" :color "[?session :resource/kind :session]\n(or (link ?edge ?session \"edited\" ?node)\n    (link ?edge ?session \"edited a copy of\" ?node))"]
   ["Agents that work, or wait for you" :light "[?node :session/state]"]
   ["Files over 100 KB" :color "[?node :file/size ?size]\n[(> ?size 100000)]"]
   ["Files that Markdown files link to" :color "(link ?edge ?from \"links to\" ?node)"]
   ["Web pages that files link to" :color "[?node :resource/kind :page]"]
   ["All that links to a website" :color "[?site :resource/label \"arxiv.org\"]\n(link ?in ?page \"in\" ?site)\n(link ?edge ?node \"links to\" ?page)"]
   ["Files by path" :hide "(has ?node :file/path \"/test/\")"]
   ["Clones that are behind their default branch" :color "[?node :resource/kind :repo]\n[?node :git/behind-default ?behind]\n[(> ?behind 0)]"]
   ["Clones that GitHub has newer commits for" :color "[?node :git/out-of-date? true]"]
   ["Submodules pinned to an old commit" :color
    "[?commit :resource/kind :commit]\n[?commit :git/behind-default ?behind]\n[(> ?behind 100)]\n[?commit :git/repo ?folder]\n[?node :git/repo ?folder]\n[?node :resource/kind :repo]"]
   ["Files changed by open pull requests" :color
    "[?pr :resource/kind :pull-request]\n[?pr :github/state \"open\"]\n(link ?edge ?pr \"changes\" ?node)"]
   ["Commits of open pull requests" :color
    "[?pr :resource/kind :pull-request]\n[?pr :github/state \"open\"]\n(link ?edge ?pr \"has commit\" ?node)"]
   ["Open pull requests that the selected one holds up" :light "(held-up-by ?selected ?node)"]
   ["Your open pull requests that wait for you" :color
    (str "[?node :github/yours? true]\n[?node :github/waits-for ?what]\n[(contains? " (pr-str health/authors-move) " ?what)]")]
   ["Open pull requests that can be merged" :color "[?node :github/waits-for \"nobody\"]"]
   ["Discord: issues and pull requests that were talked about" :color "(link ?edge ?message \"mentions\" ?node)\n[?node :github/number ?n]"]
   ["Discord: messages about what you select" :only "(link ?edge ?node \"mentions\" ?selected)"]
   ["Discord: shared files over 1 MB" :color "[?node :discord/size ?size]\n[(> ?size 1000000)]"]
   ["Race to Zero: cases where you hold the record" :color "[?node :resource/kind :case]\n[?node :race/yours? true]"]
   ["Race to Zero: cases where your record was beaten" :color "[?node :race/beaten? true]"]
   ["Race to Zero: your solutions that aren't merged" :color
    "[?node :resource/kind :solution]\n[?node :race/yours? true]\n[?node :race/state ?state]\n[(not= ?state \"merged\")]"]
   ["Race to Zero: solutions with the same plan" :color "(link ?edge ?node \"same plan as\" ?other)"]
   ["Race to Zero: solutions that resemble another" :color "(link ?edge ?node \"resembles\" ?other)"]
   ["Race to Zero: cases that are nearly the same problem" :color
    "[?edge :edge/rel ?rel]\n[(contains? #{\"same problem as\" \"same tensor as\" \"variant of\"} ?rel)]\n[?edge :edge/from ?node]"]
   ["Race to Zero: cases with the same shape" :color "(link ?edge ?node \"same shape as\" ?other)"]
   ["Race to Zero: open cases with a good chance" :color "[?node :race/chance \"good\"]"]
   ["Race to Zero: cases where searching levelled off" :hide "[?node :race/tried \"levelled off\"]"]
   ["Race to Zero: cases that are being worked on" :color "[?node :race/busy? true]"]
   ["Race to Zero: all of one kind, topic or method" :color "(of-class ?node \"Row orders\")"]
   ["Race to Zero: records that will hardly fall" :hide "[?node :race/chance \"hardly\"]"]
   ["Race to Zero: solutions with a new plan" :color "[?node :race/step \"new plan\"]"]
   ["Race to Zero: files that became a solution" :color "(link ?edge ?solution \"drafted in\" ?node)"]
   ["Race to Zero: plans that were never sent in" :color
    "[?edge :edge/rel \"worked on in\"]\n[?edge :edge/to ?node]\n(has ?node :file/path \"sbean$\")\n(not [?l :edge/to ?node] [?l :edge/rel ?rel]\n     [(contains? #{\"drafted in\" \"written in\"} ?rel)])"]
   ["Race to Zero: matrix products in disguise" :color "(has ?node :race/structure \"matrix product\")"]
   ["Not linked to anything" :hide "[?node :resource/kind]\n(not [_ :edge/from ?node])\n(not [_ :edge/to ?node])"]
   ["Finished branches" :color "(finished ?node)"]
   ["Helper processes" :hide "(helper ?node)"]
   ["Processes whose program was replaced or removed" :color
    "[?node :process/exe ?exe]\n[(clojure.string/ends-with? ?exe \" (deleted)\")]"]
   ["Pull requests for the same work in several repositories" :color "(same-work ?node ?other)"]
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

(defn- links
  "Looks up a node and gives the [relation other-end] of each link that has it at `end`, by
  the index. A clause goes through all links there are for that, unless the node is a constant."
  [db end other]
  (reify ILookup
    (-lookup [_ node]
      (for [{link :e} (d/datoms db :avet end node)]
        (mapv #(:v (first (d/datoms db :eavt link %))) [:edge/rel other])))))

(defn- pick [db where rules sym attr]
  (when (some #{sym} (tree-seq coll? seq where))
    (into #{}
          (keep (fn [[e]] (when (number? e) (get (d/entity db e) attr))))
          (d/q {:find [sym] :in '[$ % $from $to] :where where}
               db rules (links db :edge/from :edge/to) (links db :edge/to :edge/from)))))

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

(defn answer
  "What a rule does with what its query `found`. To show only what has to do with the selection
  is to ask for all of that, linked to it or not, so it stands out, and what you clicked stays."
  [{:keys [does query] :as rule} found selected]
  (cond-> (assoc (select-keys rule [:does :color]) :found found)
    (and (= :only does) selected (:nodes found) (mentions? query '?selected))
    (-> (update-in [:found :nodes] conj selected) (assoc :lit? true))))

(defn- does [found what k] (keep #(when (= what (:does %)) (get-in % [:found k])) found))

(defn shown?
  "Whether a node or link (`k` is :nodes or :edges) stays, as a function of its id.
  `found` are the rules that are on, each with what it :found."
  [found k]
  (let [only (does found :only k)
        hide (does found :hide k)]
    (fn [id] (and (every? #(contains? % id) only)
                  (not-any? #(contains? % id) hide)))))

(defn filtered?
  "Whether these leave out anything at all."
  [hidden found]
  (boolean (or (seq hidden) (some (comp #{:only :hide} :does) found))))

(defn narrow
  "What is left of a scene by the `hidden` kinds and the rules in `found`. Given the scene
  `was` and what was left of it `before`, by the same, it only looks at what is different."
  ([scene by] (narrow scene by nil nil))
  ([{:keys [nodes edges]} {:keys [hidden found]} was before]
   (let [node? (shown? found :nodes)
         edge? (shown? found :edges)
         node? (fn [id node] (and (some? node) (not (contains? hidden (:kind node))) (node? id)))
         ids   (when before (patch/changed-keys (:nodes was) nodes))
         ks    (when before (patch/changed-keys (:edges was) edges))
         ;; of what was there already, links that are no different would come or go too
         near? (and before (< (+ (count ids) (count ks)) 5000)
                    (every? (fn [id] (let [old (get-in was [:nodes id]) new (get nodes id)]
                                       (or (nil? old) (nil? new) (= (:kind old) (:kind new)))))
                            ids))
         left  (if near?
                 (reduce (fn [m id] (let [node (get nodes id)] (if (node? id node) (assoc m id node) (dissoc m id))))
                         (:nodes before) ids)
                 (into {} (filter (fn [[id node]] (node? id node))) nodes))
         link? (fn [k {:keys [from to] :as edge}]
                 (and (some? edge) (contains? left from) (contains? left to) (edge? k)))
         links (if near?
                 (reduce (fn [m k] (let [edge (get edges k)] (if (link? k edge) (assoc m k edge) (dissoc m k))))
                         (:edges before) ks)
                 (into {} (filter (fn [[k edge]] (link? k edge))) edges))]
     (if near?
       {:nodes (if (empty? ids) (:nodes before) (patch/from left (:nodes before) (vec ids)))
        :edges (if (empty? ks) (:edges before) (patch/from links (:edges before) (vec ks)))}
       {:nodes (patch/stem left) :edges (patch/stem links)}))))

(defn marks
  "{:light {:nodes ids :edges ids}, :colors {id color}}. :light is nil when no rule
  asks for it. A spotlight goes before what is `:lit?` for being all that is shown.
  A later rule paints over an earlier one."
  [found]
  (let [lit (some seq [(filter #(and (= :light (:does %)) (:found %)) found)
                       (filter :lit? found)])]
    {:light  (when lit
               {:nodes (into #{} (mapcat (comp :nodes :found)) lit)
                :edges (into #{} (mapcat (comp :edges :found)) lit)})
     :colors (into {}
                   (for [{:keys [does color found]} found :when (= :color does)
                         ids (vals found), id ids]
                     [id color]))}))
