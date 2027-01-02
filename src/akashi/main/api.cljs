(ns akashi.main.api
  "The graph for other programs, as GraphQL, and only to read. Agents can also show you things and wait for your
  answer, see walk.cljc. It listens on a socket file in the data folder
  that only your user can open, and not on a port: a page in a browser can reach those.
  All windows wait while a request is answered, so each has limits."
  (:require ["crypto" :as crypto]
            ["fs" :as fs]
            ["graphql" :as gql]
            ["http" :as http]
            ["path" :as path]
            [akashi.graphs :as graphs]
            [akashi.health :as health]
            [akashi.log :as log]
            [akashi.main.documents :as documents]
            [akashi.main.files :as files]
            [akashi.main.index :as index]
            [akashi.main.session :as session]
            [akashi.main.sessions :as sessions]
            [akashi.main.store :as store]
            [akashi.main.views :as views]
            [akashi.walk :as walk]
            [clojure.string :as str]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(def sdl "
\"Any JSON value.\"
scalar Value
\"A moment, such as 2027-01-01T12:00:00.000Z.\"
scalar Time

type Query {
  \"Whether the graph can be relied on: which sources work, and whether all of it is there.\"
  status: Status!
  \"What there is to ask about: kinds, attributes, relations, rules and example queries.\"
  vocabulary: Vocabulary!
  \"One thing by its id.\"
  resource(id: ID!): Resource
  \"Things with this text in their name or a tag, whatever the case. Best matches first.\"
  search(text: String!, kinds: [String!], first: Int = 20, offset: Int = 0): Resources!
  \"The same queries as the rules of a graph view: the clauses of a DataScript :where, with ?node for things and ?edge for links. `selected` is what ?selected stands for.\"
  find(where: String!, selected: ID, kinds: [String!], first: Int = 50, offset: Int = 0): Found!
  \"What is in trouble, grouped by cause, failing first.\"
  problems(severity: Severity): [ProblemGroup!]!
  \"The shortest chain of links between two things, in whichever direction they go. It doesn't pass through people, repositories and the like, which nearly everything is linked to, unless `throughHubs`. Null if there is none that short.\"
  path(from: ID!, to: ID!, most: Int = 5, throughHubs: Boolean = false): [Step!]
  \"All that can be reached from a thing by links of these relations, or of any, the nearest first. Quick however large the graph is, unlike the rules of `find` that follow links. Like `path` it stops at people, repositories and the like, unless `throughHubs`.\"
  reach(from: ID!, relations: [String!], direction: Direction, kinds: [String!], most: Int = 1, throughHubs: Boolean = false, first: Int = 50, offset: Int = 0): Reached!
  \"What happened, the last first. `about` is the id of a thing. Without it, that of everything.\"
  events(about: ID, before: Int, first: Int = 20): [Event!]!
}

type Status {
  \"The data folder, which tells one running Akashi from another.\"
  home: String!
  \"The number of the last event the answer takes into account.\"
  event: Int!
  at: Time
  \"False while only a part of the graph is there, as after a first start. Then things may be missing.\"
  complete: Boolean!
  \"What it is doing meanwhile, and how far that is.\"
  progress: Progress
  \"False while its window shows an earlier moment: what happened since is then not in the answers.\"
  live: Boolean!
  things: Int!
  links: Int!
  \"The folders that are watched.\"
  folders: [String!]!
  sources: [Source!]!
}
type Progress { what: String! done: Int total: Int }
type Source { name: String! state: String! detail: String }

type Vocabulary {
  \"What is known of each kind is from looking at 200 things of it, once, so what is rare may be missing.\"
  kinds: [Kind!]!
  attributes: [AttributeUse!]!
  \"Rules that `find` can use besides all of DataScript, by how they are called.\"
  rules: [String!]!
  examples: [Example!]!
}
type Kind { name: String! count: Int! attributes: [String!]! relations: [RelationUse!]! }
type RelationUse { relation: String! direction: Direction! }
type AttributeUse { name: String! example: String! kinds: [String!]! }
type Example { title: String! where: String! }

enum Severity { failing stopped }
enum Direction { out in }

type Resource {
  id: ID!
  \"Null for something others point to but that was never seen itself.\"
  kind: String
  label: String
  \"present, or gone for what no longer exists but you wrote something about.\"
  state: String
  seenAt: Time
  tags: [String!]!
  \"All that is known of it, or only these.\"
  attributes(names: [String!]): [Attribute!]!
  links(relation: String, direction: Direction, kinds: [String!], first: Int = 30, offset: Int = 0): Links!
  \"How many links it has of each relation and direction. Ask this first of what may have thousands.\"
  relations: [RelationCount!]!
  problem: Problem
  events(first: Int = 10): [Event!]!
}
type Attribute { name: String! value: Value }
type RelationCount { relation: String! direction: Direction! count: Int! }
type Resources { total: Int! nodes: [Resource!]! }
type Links { total: Int! nodes: [Link!]! }
\"A link as seen from one of its ends: `resource` is at the other.\"
type Link {
  relation: String!
  direction: Direction!
  \"observed by Akashi, or made by the user.\"
  origin: String!
  resource: Resource!
}
type Edge { relation: String! origin: String! from: Resource! to: Resource! }
type Found { totalNodes: Int! totalEdges: Int! nodes: [Resource!]! edges: [Edge!]! }
type Problem { severity: Severity! cause: String! }
type ProblemGroup {
  cause: String!
  failing: Int!
  total: Int!
  resources(first: Int = 20, offset: Int = 0): [Resource!]!
}
\"`relation` is how this is linked to the one before, null for the first.\"
type Step { relation: String direction: Direction resource: Resource! }
type Reached { total: Int! nodes: [Near!]! }
\"`distance` is how many links away it is.\"
type Near { distance: Int! resource: Resource! }
type Event {
  seq: Int!
  at: Time!
  type: String!
  source: String!
  \"The id of what it is about.\"
  about: ID
  \"What Akashi was told to do, for the events that say how that went.\"
  command: String
}
")

(defonce ^:private schema (delay (gql/buildSchema sdl)))

(def ^:private patience "In ms, for a whole request." 3000)
(def ^:private most "Things, links and events in one answer." 5000)
(def ^:private most-of-one "In one list." 500)
(def ^:private most-visited "Things looked at in search of a path." 50000)
(def ^:private longest "Bytes of a request." 100000)

(defn- fail [text] (throw (js/Error. text)))

(defn- spend! [{:keys [left]} n]
  (when (neg? (vswap! left - n))
    (fail (str "This asks for more than " most " things at once. Ask for fewer with `first`, or go less deep."))))

(defn- page
  "Of `xs`, as the arguments say."
  [ctx ^js args xs]
  (let [n (.-first args) from (or (.-offset args) 0)]
    (when-not (<= 0 n most-of-one) (fail (str "`first` can be up to " most-of-one)))
    (when (neg? from) (fail "`offset` can't be negative"))
    (let [found (into [] (comp (drop from) (take n)) xs)]
      (spend! ctx (count found))
      found)))

(defn- array-of [xform xs] (into-array (into [] xform xs)))
(defn- text [k] (when (some? k) (if (keyword? k) (subs (str k) 1) (str k))))
(defn- iso [at] (when at (.toISOString (js/Date. at))))
(defn- value->js [v] (clj->js v :keyword-fn text))
(defn- value [db e attr] (:v (first (d/datoms db :eavt e attr))))
(defn- wanted [^js kinds] (when kinds (into #{} (map keyword) kinds)))

(defn- ->event [{:event/keys [seq at type source data]}]
  ;; not what it holds, which can be all of a file that was edited
  #js {"seq" seq "at" (iso at) "type" (text type) "source" (text source)
       "about" (or (:resource/id data) (:from data) (:path data) (get-in data [:command :resource/id]))
       "command" (text (get-in data [:command :command/type]))})

(defn- events-of [{:keys [log position] :as ctx} id ^js args before]
  (let [n (.-first args)]
    (when-not (<= 0 n most-of-one) (fail (str "`first` can be up to " most-of-one)))
    (spend! ctx n)
    (let [upto (if before (min position (dec before)) position)]
      (array-of (map ->event)
                  (keep #(log/event-at log %)
                        (if id (log/mentions log id upto n) (range upto (max 0 (- upto n)) -1)))))))

(defn- links-at
  "[entity of the link, out?] of each link of `e`, one to itself only once."
  [db e direction]
  (concat (when-not (= "in" direction) (map (fn [{link :e}] [link true]) (d/datoms db :avet :edge/from e)))
          (when-not (= "out" direction)
            (for [{link :e} (d/datoms db :avet :edge/to e)
                  :when (or direction (not= e (value db link :edge/from)))]
              [link false]))))

(declare ->resource)

(defn- ->link [{:keys [db] :as ctx} [link out?]]
  #js {"relation" (value db link :edge/rel) "direction" (if out? "out" "in") "origin" (name (value db link :edge/origin))
       "resource" (fn [] (->resource ctx (value db link (if out? :edge/to :edge/from))))})

(defn- links-of [{:keys [db] :as ctx} e ^js args]
  (let [rel   (.-relation args)
        kinds (wanted (.-kinds args))
        found (cond->> (links-at db e (.-direction args))
                rel   (filter #(= rel (value db (first %) :edge/rel)))
                kinds (filter (fn [[link out?]] (kinds (value db (value db link (if out? :edge/to :edge/from)) :resource/kind)))))]
    #js {"total" (fn [] (count found))
         "nodes" (fn [] (array-of (map #(->link ctx %)) (page ctx args found)))}))

(defn- ->resource [{:keys [db problems] :as ctx} e]
  (let [id (value db e :resource/id)]
    #js {"id"         id
         "kind"       (text (value db e :resource/kind))
         "label"      (value db e :resource/label)
         "state"      (text (value db e :resource/state))
         "seenAt"     (fn [] (iso (value db e :resource/seen-at)))
         "tags"       (fn [] (into-array (map :v (d/datoms db :eavt e :resource/tags))))
         "attributes" (fn [^js args]
                        (let [names (some-> (.-names args) set)]
                          (into-array (for [{:keys [a v]} (d/datoms db :eavt e)
                                            :when (and (not= "resource" (namespace a)) (or (nil? names) (names (text a))))]
                                        #js {"name" (text a) "value" (value->js v)}))))
         "links"      (fn [args] (links-of ctx e args))
         "relations"  (fn []
                        (into-array (for [[[out? rel] n] (sort-by (comp - val)
                                                                  (frequencies (map (fn [[link out?]] [out? (value db link :edge/rel)])
                                                                                    (links-at db e nil))))]
                                      #js {"relation" rel "direction" (if out? "out" "in") "count" n})))
         "problem"    (fn [] (when-let [{:keys [severity cause]} (get @problems id)] #js {"severity" (name severity) "cause" cause}))
         "events"     (fn [args] (events-of ctx id args nil))}))

(defn- by-id [{:keys [db] :as ctx} id] (some->> (d/entid db [:resource/id id]) (->resource ctx)))

(defn- search
  "Names that are the text come first, then those that start with it, and the short ones."
  [{:keys [db index] :as ctx} ^js args]
  (let [q      (str/lower-case (str/trim (.-text args)))
        _      (when (str/blank? q) (fail "Say what to search for"))
        kinds  (wanted (.-kinds args))
        tagged (into #{} (keep (fn [[id tag]] (when (str/includes? (str/lower-case tag) q) id))) (views/tags db))
        found  (for [[id {:keys [kind label]}] (:nodes index)
                     :when (or (nil? kinds) (kinds kind))
                     :let [label (str/lower-case (str label))]
                     :when (or (str/includes? label q) (tagged id))]
                 [[(cond (= label q) 0 (str/starts-with? label q) 1 :else 2) (count label) id] id])]
    #js {"total" (count found)
         "nodes" (fn [] (array-of (map #(by-id ctx (second %))) (page ctx args (sort-by first found))))}))

(defn- find-by [{:keys [db now] :as ctx} ^js args]
  (let [selected (.-selected args)
        _        (when (and selected (nil? (d/entid db [:resource/id selected]))) (fail (str "Nothing has the id " selected)))
        found    (graphs/ask db (.-where args) {:selected selected :now now})
        _        (when (nil? found) (fail "There is nothing to ask, or it is about ?selected and `selected` is missing"))
        kinds    (wanted (.-kinds args))
        nodes    (cond->> (:nodes found)
                   kinds (filter #(kinds (value db (d/entid db [:resource/id %]) :resource/kind))))]
    #js {"totalNodes" (count nodes)
         "totalEdges" (count (:edges found))
         "nodes"      (fn [] (array-of (map #(by-id ctx %)) (page ctx args (sort nodes))))
         "edges"      (fn [] (array-of (map (fn [k]
                                                (let [link (d/entid db [:edge/id k])]
                                                  #js {"relation" (value db link :edge/rel) "origin" (name (value db link :edge/origin))
                                                       "from" (fn [] (->resource ctx (value db link :edge/from)))
                                                       "to"   (fn [] (->resource ctx (value db link :edge/to)))})))
                                         (page ctx args (sort (:edges found)))))}))

(defn- problem-groups [{:keys [problems] :as ctx} ^js args]
  (let [severity (some-> (.-severity args) keyword)]
    (into-array (for [{:keys [title failing ids]} (health/by-cause (cond->> (vals @problems)
                                                                     severity (filter #(= severity (:severity %)))))]
                  #js {"cause" title "failing" failing "total" (count ids)
                       "resources" (fn [args] (array-of (map #(by-id ctx %)) (page ctx args (sort ids))))}))))

(defn- passes "Says of an entity whether the way may go on from it." [db ^js args]
  (if (.-throughHubs args) (constantly true) #(not (graphs/hubs (value db % :resource/kind)))))

(defn- steps
  "[link out? entity] of each step from `a` to `b`, or nil. `pass?` says which may be in between."
  [db a b most pass?]
  (let [came (js/Map. #js [#js [a nil]])
        back (fn [] (loop [e b, found ()] (if-let [[link out? before] (.get came e)] (recur before (cons [link out? e] found)) found)))]
    (loop [n 0, edge [a]]
      (cond
        (.has came b) (back)
        (or (= n most) (empty? edge)) nil
        :else
        (let [next #js []]
          (doseq [e edge :when (or (= e a) (pass? e)), [link out?] (links-at db e nil)
                  :let [other (value db link (if out? :edge/to :edge/from))]
                  :when (not (.has came other))]
            (when (< most-visited (.-size came)) (fail "There is too much to look through. Ask for a shorter path"))
            (.set came other [link out? e])
            (.push next other))
          (recur (inc n) next))))))

(defn- entity [db id] (or (d/entid db [:resource/id id]) (fail (str "Nothing has the id " id))))

(defn- reached
  "[entity distance] of all that is up to `most` links from `a`, without itself."
  [db a most direction relation? pass?]
  (let [found (js/Map. #js [#js [a 0]])]
    (loop [n 1, edge [a]]
      (when (and (<= n most) (seq edge))
        (let [next #js []]
          (doseq [e edge :when (or (= e a) (pass? e)), [link out?] (links-at db e direction)
                  :when (relation? (value db link :edge/rel))
                  :let [other (value db link (if out? :edge/to :edge/from))]
                  :when (not (.has found other))]
            (when (< most-visited (.-size found)) (fail "There is too much to look through. Go less far, or by fewer relations"))
            (.set found other n)
            (.push next other))
          (recur (inc n) next))))
    (.delete found a)
    (es6-iterator-seq (.entries found))))

(defn- reach [{:keys [db] :as ctx} ^js args]
  (let [_     (when-not (<= 1 (.-most args) 30) (fail "`most` can be 1 to 30"))
        kinds (wanted (.-kinds args))
        found (cond->> (reached db (entity db (.-from args)) (.-most args) (.-direction args)
                                (if-let [names (.-relations args)] (set names) (constantly true))
                                (passes db args))
                kinds (filter (fn [[e]] (kinds (value db e :resource/kind)))))]
    #js {"total" (count found)
         "nodes" (fn [] (array-of (map (fn [[e n]] #js {"distance" n "resource" (->resource ctx e)})) (page ctx args found)))}))

(defn- path-between [{:keys [db] :as ctx} ^js args]
  (let [a      (entity db (.-from args))
        b      (entity db (.-to args))
        _      (when-not (<= 1 (.-most args) 10) (fail "`most` can be 1 to 10"))
        found  (steps db a b (.-most args) (passes db args))]
    (when found
      (into-array (cons #js {"resource" (->resource ctx a)}
                        (for [[link out? e] found]
                          #js {"relation" (value db link :edge/rel) "direction" (if out? "out" "in") "resource" (->resource ctx e)}))))))

(def ^:private looked-at "Things of each kind, to tell what a kind has." 200)
(def ^:private links-looked-at "Of each of those, in either direction." 10)

(defonce ^:private known-uses (atom {})) ; {kind [attributes relations]}, kept as it hardly changes

(defn- uses-of
  "[{attribute example} #{[relation out?]}] of these things. They are all over the disk."
  [db nodes]
  (let [es (into [] (comp (take looked-at) (keep #(d/entid db [:resource/id (:id %)]))) nodes)]
    [(into {} (comp (mapcat #(d/datoms db :eavt %)) (remove #(= "resource" (namespace (:a %)))) (map (juxt :a :v))) es)
     (into #{} (mapcat (fn [e] (for [out? [true false]
                                     {link :e} (take links-looked-at (d/datoms db :avet (if out? :edge/from :edge/to) e))]
                                 [(value db link :edge/rel) out?])))
           es)]))

(defn- uses-once
  "The same, and keeps it: [attributes relations] of a kind."
  [db kind nodes]
  (or (get @known-uses kind)
      (let [found (uses-of db nodes)] (swap! known-uses assoc kind found) found)))

(defn- by-kind [index] (sort-by (comp - count val) (group-by :kind (vals (:nodes index)))))

(defn- uses
  "[kind count attributes relations] of each kind, the commonest first, from some things of each: all
  there is takes too long to go through."
  [{:keys [db index]}]
  (vec (for [[kind nodes] (by-kind index)] (into [kind (count nodes)] (uses-once db kind nodes)))))

(defn- vocabulary [ctx]
  (let [all (delay (uses ctx))]
    #js {"kinds"      (fn [] (array-of (map (fn [[kind n attrs rels]]
                                              #js {"name" (text kind) "count" n "attributes" (into-array (sort (map text (keys attrs))))
                                                   "relations" (array-of (map (fn [[rel out?]] #js {"relation" rel "direction" (if out? "out" "in")}))
                                                                         (sort rels))}))
                                       @all))
         "attributes" (fn [] (let [found (for [[kind _ attrs] @all, [attr v] attrs] [attr kind v])]
                               (into-array (for [[attr group] (sort-by (comp text key) (group-by first found))
                                                 :let [example (pr-str (peek (first group)))]]
                                             #js {"name" (text attr) "example" (subs example 0 (min 60 (count example)))
                                                  "kinds" (array-of (map (comp text second)) group)}))))
         "rules"      (fn [] (into-array (distinct (map (comp pr-str first) graphs/vocabulary))))
         "examples"   (fn [] (into-array (for [[title _ query] graphs/examples] #js {"title" title "where" query})))}))

(defn- status [{:keys [home index position log now complete? live? sources growing]}]
  #js {"home" home "event" position "at" (iso now) "complete" complete? "live" live?
       "progress" (when growing #js {"what" (or (:what growing) "Starting") "done" (:done growing) "total" (:of growing)})
       "things" (count (:nodes index)) "links" (count (:drawn index))
       "folders" (fn [] (into-array (log/roots-at log position)))
       "sources" (fn [] (into-array (for [[k {:keys [state detail]}] (sort-by (comp str key) sources) :when (keyword? k)]
                                      #js {"name" (name k) "state" (text state) "detail" (some-> detail str)})))})

(defn- root [ctx]
  #js {"status"     (fn [] (status ctx))
       "vocabulary" (fn [] (vocabulary ctx))
       "resource"   (fn [^js args] (by-id ctx (.-id args)))
       "search"     (fn [args] (search ctx args))
       "find"       (fn [args] (find-by ctx args))
       "problems"   (fn [args] (problem-groups ctx args))
       "path"       (fn [args] (path-between ctx args))
       "reach"      (fn [args] (reach ctx args))
       "events"     (fn [^js args] (events-of ctx (.-about args) args (.-before args)))})

(defn- find-problems [db index]
  (views/with-circles (views/problems-of-one (views/suspects db)) (health/circles (:requires index)) (:nodes index)))

(defonce ^:private last-problems (atom nil)) ; those of the last graph that was asked about

(defn- problems-in [db index]
  (or (when (identical? db (:db @last-problems)) (:found @last-problems))
      (:found (reset! last-problems {:db db :found (find-problems db index)}))))

(defn answer
  "What a request gets, as GraphQL has it: #js {:data :errors}. `about` has the :db and its :index, the
  :log and the :position in it, the time :now, and for the status :home, :complete?, :live?, :sources and what is :growing."
  [{:keys [db index] :as about} query variables]
  (let [ctx (assoc about :left (volatile! most) :problems (delay (problems-in db index)))]
    (try
      (views/in-time #(gql/graphqlSync #js {:schema @schema :source query :rootValue (root ctx) :variableValues variables})
                     patience)
      (catch :default e
        #js {:errors #js [#js {:message (if (views/took-too-long? e)
                                          "This takes too long. Start from something known, or narrow it down first."
                                          (or (ex-message e) (str e)))}]}))))

(defn- about-now [home]
  (let [{:keys [position] :as present} (session/present)
        log (session/the-log)
        db  @db/app-db]
    (assoc present :log log :home home :now (:event/at (log/event-at log position))
           :complete? (not (session/growing?)) :growing (:growing db) :live? (nil? (:cursor db)) :sources (:status db))))

;; --- the socket ---------------------------------------------------------------

(defonce ^:private server (atom nil))

(defn- reply! [^js res code type body]
  (.writeHead res code #js {"content-type" type})
  (.end res body))

(defn- json! [res code body] (reply! res code "application/json" (js/JSON.stringify body)))
(defn- refuse! [res code text] (json! res code #js {"errors" #js [#js {"message" text}]}))

(defn- take-in
  "Resolves to the text of a request, or nil if it is too long."
  [^js req]
  (js/Promise.
   (fn [resolve reject]
     (let [chunks #js [] size (volatile! 0)]
       (.on req "error" reject)
       (.on req "data" (fn [^js chunk] (when (<= (vswap! size + (.-length chunk)) longest) (.push chunks chunk))))
       (.on req "end" #(resolve (when (<= @size longest) (.toString (js/Buffer.concat chunks) "utf8"))))))))

(defn- loaded? [] (and (store/open?) (some? (:log @db/app-db))))

(defonce ^:private on-hook (atom nil))

(defn listen-to-hooks! "`f` gets the name of a program, the id of a session and the name of an event." [f] (reset! on-hook f))

(defn- hook!
  "From `akashi hook`. It changes nothing but when sessions are looked at, and whether one waits."
  [body]
  (let [asked (when body (try (js/JSON.parse body) (catch :default _ nil)))
        [program session event] (when asked [(or (unchecked-get asked "program") "claude") (unchecked-get asked "session") (unchecked-get asked "event")])]
    (when (and (#{"claude" "opencode" "antigravity"} program) (string? session) (re-matches #"[\w-]{1,100}" session) (string? event) (re-matches #"[\w.]{1,40}" event) @on-hook)
      (@on-hook program session event)
      true)))

;; A walkthrough. Whoever has its number may go on with it, wait for what you say, and end it. Only what is in
;; your folders or on the graph can be shown, so that this can't have Akashi fetch or open anything else.

(defn- found-view
  "The view with the :id of what it shows, or {:error why}."
  [{:keys [file id] :as view}]
  (let [p     (or file (documents/id->path id))
        known (when p (documents/landing (files/file-id (path/normalize p))))]
    (cond
      (nil? p)                     (if (store/resource id) view {:error (str "There is no " id " on the graph")})
      (not (path/isAbsolute p))    {:error (str "Give the whole path of " p)}
      (documents/resource known)   (-> view (dissoc :file) (assoc :id known))
      ;; in a worktree outside the folders, as a copy of the file that is in one
      (try (:copy (sessions/look-at p)) (catch :default _ nil))
      (if (fs/existsSync p) (-> view (dissoc :file) (assoc :id (str "copy:" p) :copy p)) {:error (str "There is no " p)})
      :else                        {:error (str "There is no " p ", or it is in none of the folders you added")})))

(defn- take-answers!
  "Resolves to what you said, once you have, or that you ended it. nil if who asked went away first."
  [id ^js res]
  (js/Promise.
   (fn [resolve]
     (let [k     (js/Symbol "waits")
           done! (fn [found] (remove-watch db/app-db k) (resolve found))
           look! (fn []
                   (let [{:keys [answers ended?] now :id} (:walk @db/app-db)]
                     (cond
                       (not= now id) (done! {:walk id :answers [] :ended true})
                       (seq answers) (do (rf/dispatch-sync [:walk/taken id])
                                         (done! {:walk id :answers answers :ended (boolean ended?)})))))]
       (rf/dispatch [:walk/listens id true])
       (.on res "close" (fn [] (rf/dispatch [:walk/listens id false]) (done! nil)))
       ;; not from within the event that changed it
       (add-watch db/app-db k (fn [_ _ old new] (when-not (identical? (:walk old) (:walk new)) (js/setTimeout #(when (contains? (.-watches db/app-db) k) (look!)) 0))))
       (look!)))))

(defn- walk! [body ^js res]
  (let [{id :walk :keys [end wait] :as asked} (try (js->clj (js/JSON.parse body) :keywordize-keys true) (catch :default _ nil))
        open    (:walk @db/app-db)
        there?  (and id (= id (:id open)))
        step    (when (map? asked) (dissoc asked :walk :end :wait))
        problem (when (or (seq step) (nil? id)) (walk/problem step))
        views   (when-not problem (mapv found-view (:views step)))
        answer! (fn [id] (.then (take-answers! id res) #(when % (json! res 200 (clj->js %)))))]
    (cond
      (nil? body)           (refuse! res 413 "That is too long")
      (not (map? asked))    (refuse! res 400 "Send JSON")
      (not (loaded?))       (refuse! res 503 "Akashi is still opening its log. Try again in a moment")
      (and id (not there?)) (refuse! res 410 "That walkthrough has ended")
      end                   (do (rf/dispatch-sync [:walk/end]) (json! res 200 #js {:walk id :ended true}))
      (and id (empty? step)) (answer! id)
      problem               (refuse! res 400 problem)
      (and id (:ended? open)) (answer! id) ; which says so, and what you said last
      (and open (nil? id) (not (:ended? open)))
      (refuse! res 409 (str "The walkthrough “" (:title open) "” is open. Another can begin once it has ended"))
      (some :error views)   (refuse! res 400 (some :error views))
      :else
      (let [id (or id (.toString (.randomBytes crypto 6) "hex"))]
        (rf/dispatch-sync [:walk/show id (cond-> step (:views step) (assoc :views views))])
        (if (false? wait) (json! res 200 #js {:walk id}) (answer! id))))))

(defn- respond! [home ^js req res]
  (case (str (.-method req) " " (.-url req))
    "GET /schema"   (reply! res 200 "text/plain; charset=utf-8" sdl)
    "POST /hook"    (.then (take-in req) #(if (hook! %) (json! res 200 #js {}) (refuse! res 400 "Send JSON with a `session` and an `event`"))
                           (fn [_]))
    "POST /walk"    (-> (take-in req)
                        (.then #(walk! % res))
                        (.catch (fn [e] (when-not (.-headersSent ^js res) (refuse! res 500 (or (ex-message e) (str e)))))))
    "POST /graphql"
    (-> (take-in req)
        (.then (fn [body]
                 (let [asked (when body (try (js/JSON.parse body) (catch :default _ nil)))
                       query (when asked (unchecked-get asked "query"))]
                   (cond
                     (nil? body)           (refuse! res 413 "The request is too long")
                     (not (string? query)) (refuse! res 400 "Send JSON with the text of a `query`")
                     (not (loaded?))       (refuse! res 503 "Akashi is still opening its log. Try again in a moment")
                     :else (json! res 200 (answer (about-now home) query (unchecked-get asked "variables")))))))
        (.catch (fn [e] (when-not (.-headersSent ^js res) (refuse! res 500 (or (ex-message e) (str e)))))))
    (refuse! res 404 "There is POST /graphql, GET /schema, POST /walk and POST /hook")))

(defonce ^:private warming (atom nil)) ; the timer

(defn- warm!
  "Finds out what each kind has once all of the graph is there, a kind at a time. From a graph on the disk
  that takes longer than a request may."
  []
  (let [later (fn [ms f] (reset! warming (js/setTimeout #(try (f) (catch :default e (js/console.error "What there is to ask" e))) ms)))
        step  (fn step [kinds]
                (when-let [kind (first kinds)]
                  (let [{:keys [db index]} (session/present)]
                    (uses-once db kind (filter #(= kind (:kind %)) (vals (:nodes index)))))
                  (later 300 #(step (rest kinds)))))]
    (later 5000 #(if (and (loaded?) (not (session/growing?)) (nil? (:cursor @db/app-db)))
                   (step (map key (by-kind (:index (session/present)))))
                   (warm!)))))

(defn socket [home] (path/join home "api.sock"))

(defn stop! []
  (js/clearTimeout @warming)
  (when-let [^js s @server]
    (reset! server nil)
    (.close s) ; which also removes the file
    (.closeAllConnections s)))

(defn start!
  "Resolves once it listens. Only for the one app that has the data folder `home`, as a file that is left there
  from before is removed."
  [home]
  (stop!)
  (js/Promise.
   (fn [resolve reject]
     (let [file (socket home)
           s    (http/createServer (fn [req res] (respond! home req res)))]
       (fs/rmSync file #js {:force true})
       (.on s "error" reject)
       (reset! server s)
       (warm!)
       ;; the file is made in `listen`, and so never was open to others
       (let [before (js/process.umask 0177)]
         (try (.listen s file #(resolve file))
              (finally (js/process.umask before))))))))
