(ns akashi.projection
  "Folds over the event log. Pure: same events in, same state out."
  (:require [clojure.string :as str]
            [datascript.core :as d]))

;; --- the graph ---------------------------------------------------------------

(def schema
  {:resource/id   {:db/unique :db.unique/identity}
   :resource/tags {:db/cardinality :db.cardinality/many}
   :edge/id       {:db/unique :db.unique/identity}
   :edge/from     {:db/valueType :db.type/ref}
   :edge/to       {:db/valueType :db.type/ref}})

(def empty-db (d/empty-db schema))

(defn- quotable? [s] (not (re-find #"[\\\"\x00-\x1f]" s)))

(defn edge-id
  "What `pr-str` makes of these four, which takes its time for a million of them."
  [origin from rel to]
  (if (and (string? from) (string? rel) (string? to) (quotable? from) (quotable? rel) (quotable? to))
    (str "[" origin " \"" from "\" \"" rel "\" \"" to "\"]")
    (pr-str [origin from rel to])))

(defn- edge-tx
  "Endpoints are upserted by id, so an edge may point at a resource nobody has
  observed yet. Such stubs have no :resource/kind and are not drawn."
  [origin from rel to]
  {:edge/id     (edge-id origin from rel to)
   :edge/origin origin
   :edge/rel    rel
   :edge/from   {:resource/id from}
   :edge/to     {:resource/id to}})

(defn- eid [db id] (d/entid db [:resource/id id]))

(defn- edges-at [db attr e]
  (map #(d/entity db (:e %)) (d/datoms db :avet attr e)))

(defn- observed-out [db e]
  (filter #(= :observed (:edge/origin %)) (edges-at db :edge/from e)))

(defn- user-knowledge? [db e]
  (or (seq (d/datoms db :eavt e :resource/tags))
      (some #(= :user (:edge/origin %))
            (concat (edges-at db :edge/from e) (edges-at db :edge/to e)))))

(defn- retract-entities [es]
  (map #(vector :db.fn/retractEntity (:db/id %)) es))

(defn- retract-attrs [db e pred]
  (->> (d/datoms db :eavt e)
       (map :a)
       distinct
       (filter pred)
       (map #(vector :db.fn/retractAttribute e %))))

(defn- adapter-attr? [a]
  (not (contains? #{"resource" "edge" "db"} (namespace a))))

(defn- first-line [text]
  (let [line (first (str/split-lines (str/trim text)))]
    (if (> (count line) 60) (str (subs line 0 59) "…") line)))

(defmulti ^:private project* (fn [_db event] (:event/type event)))

(defmethod project* :default [_ _] [])

(defmethod project* :resource/observed
  [db {:event/keys [at] {:keys [attrs edges] :resource/keys [id kind label]} :event/data}]
  (let [e      (eid db id)
        wanted (into #{} (map (fn [[rel to]] (edge-id :observed id rel to))) edges)]
    (concat
     (when e (retract-attrs db e #(and (adapter-attr? %) (not (contains? attrs %)))))
     (when e (retract-entities (remove #(wanted (:edge/id %)) (observed-out db e))))
     [(merge attrs {:resource/id      id
                    :resource/kind    kind
                    :resource/label   label
                    :resource/state   :present
                    :resource/seen-at at})]
     (for [[rel to] edges] (edge-tx :observed id rel to)))))

(defmethod project* :resource/removed
  [db {{:resource/keys [id]} :event/data}]
  (when-let [e (eid db id)]
    (concat
     (retract-entities (observed-out db e))
     (cond
       ;; what you wrote about a thing outlives the thing
       (user-knowledge? db e)
       [[:db/add e :resource/state :gone]]
       ;; something still points here, and it may come back: keep a stub
       (seq (remove #(= e (:db/id (:edge/from %))) (edges-at db :edge/to e)))
       (retract-attrs db e #(not= :resource/id %))
       :else
       [[:db.fn/retractEntity e]]))))

(defmethod project* :knowledge/note-added
  [_ {:event/keys [at] {:keys [text about] :resource/keys [id]} :event/data}]
  (cond-> [{:resource/id      id
            :resource/kind    :note
            :resource/label   (first-line text)
            :resource/state   :present
            :resource/seen-at at
            :note/text        text}]
    about (conj (edge-tx :user id "about" about))))

(defmethod project* :knowledge/note-removed
  [db {{:resource/keys [id]} :event/data}]
  (when-let [e (eid db id)]
    (concat (retract-entities (distinct (concat (edges-at db :edge/from e)
                                                (edges-at db :edge/to e))))
            [[:db.fn/retractEntity e]])))

(defmethod project* :knowledge/tagged
  [_ {{:keys [tag] :resource/keys [id]} :event/data}]
  [{:resource/id id :resource/tags tag}])

(defmethod project* :knowledge/untagged
  [db {{:keys [tag] :resource/keys [id]} :event/data}]
  (when-let [e (eid db id)]
    [[:db/retract e :resource/tags tag]]))

(defmethod project* :knowledge/related
  [_ {{:keys [from rel to]} :event/data}]
  [(edge-tx :user from rel to)])

(defmethod project* :knowledge/unrelated
  [db {{:keys [from rel to]} :event/data}]
  (when-let [e (d/entid db [:edge/id (edge-id :user from rel to)])]
    [[:db.fn/retractEntity e]]))

(defn project
  "Transaction data for one event, given the db just before it."
  [db event]
  (vec (project* db event)))

(defn tx
  "One transaction for many events. Each event sees the effect of the previous."
  [events]
  (mapv #(vector :db.fn/call project %) events))

(defn replay [db events]
  (d/db-with db (tx events)))

;; --- the graph at once --------------------------------------------------------

;; `replay` has DataScript look things up and write them for every event, half a millisecond
;; each. From the start of a long log most of that is overwritten later on, so `graph` keeps
;; to plain maps until the last event, and has the indexes built once. It has to do what the
;; methods above do; projection-test holds the two together.

(defn- entity!
  "What is known of an id, which is on the graph from now on if it wasn't."
  [^js/Map entities id]
  (or (.get entities id)
      (let [entity #js {:id id :attrs {} :tags #{} :out (js/Map.) :in (js/Map.)}]
        (.set entities id entity)
        entity)))

(defn- link! [entities origin from rel to]
  (let [k (str origin "\u0000" from "\u0000" rel "\u0000" to)
        a (entity! entities from)]
    (when-not (.has ^js/Map (.-out ^js a) k)
      (let [b    (entity! entities to)
            edge #js {:key k :origin origin :from a :rel rel :to b}]
        (.set ^js/Map (.-out ^js a) k edge)
        (.set ^js/Map (.-in ^js b) k edge)))
    k))

(defn- unlink! [^js edge]
  (.delete ^js/Map (.. edge -from -out) (.-key edge))
  (.delete ^js/Map (.. edge -to -in) (.-key edge)))

(defn- links [^js/Map m] (array-seq (js/Array.from (.values m))))
(defn- observed? [^js edge] (keyword-identical? :observed (.-origin edge)))

(defmulti ^:private fold! (fn [_entities event] (:event/type event)))

(defmethod fold! :default [_ _])

(defmethod fold! :resource/observed
  [entities {:event/keys [at] {:keys [attrs edges] :resource/keys [id kind label]} :event/data}]
  (let [^js e  (entity! entities id)
        wanted (js/Set.)]
    (set! (.-attrs e) (assoc attrs :resource/kind kind :resource/label label
                             :resource/state :present :resource/seen-at at))
    (doseq [[rel to] edges] (.add wanted (link! entities :observed id rel to)))
    (doseq [^js edge (links (.-out e)) :when (and (observed? edge) (not (.has wanted (.-key edge))))]
      (unlink! edge))))

(defmethod fold! :resource/removed
  [^js/Map entities {{:resource/keys [id]} :event/data}]
  (when-let [^js e (.get entities id)]
    (run! unlink! (filter observed? (links (.-out e))))
    (cond
      (or (seq (.-tags e)) (pos? (.-size (.-out e))) (not-every? observed? (links (.-in e))))
      (set! (.-attrs e) (assoc (.-attrs e) :resource/state :gone))
      (pos? (.-size (.-in e))) (set! (.-attrs e) {})
      :else (.delete entities id))))

(defmethod fold! :knowledge/note-added
  [entities {:event/keys [at] {:keys [text about] :resource/keys [id]} :event/data}]
  (let [^js e (entity! entities id)]
    (set! (.-attrs e) (assoc (.-attrs e) :resource/kind :note :resource/label (first-line text)
                             :resource/state :present :resource/seen-at at :note/text text))
    (when about (link! entities :user id "about" about))))

(defmethod fold! :knowledge/note-removed
  [^js/Map entities {{:resource/keys [id]} :event/data}]
  (when-let [^js e (.get entities id)]
    (run! unlink! (links (.-out e)))
    (run! unlink! (links (.-in e)))
    (.delete entities id)))

(defmethod fold! :knowledge/tagged
  [entities {{:keys [tag] :resource/keys [id]} :event/data}]
  (let [^js e (entity! entities id)] (set! (.-tags e) (conj (.-tags e) tag))))

(defmethod fold! :knowledge/untagged
  [^js/Map entities {{:keys [tag] :resource/keys [id]} :event/data}]
  (when-let [^js e (.get entities id)] (set! (.-tags e) (disj (.-tags e) tag))))

(defmethod fold! :knowledge/related
  [entities {{:keys [from rel to]} :event/data}]
  (link! entities :user from rel to))

(defmethod fold! :knowledge/unrelated
  [^js/Map entities {{:keys [from rel to]} :event/data}]
  (when-let [^js e (.get entities from)]
    (doseq [^js edge (links (.-out e))
            :when (and (not (observed? edge)) (= rel (.-rel edge)) (= to (.. edge -to -id)))]
      (unlink! edge))))

(defn- ->db [^js/Map entities]
  (let [datoms #js []
        add!   (fn [e a v] (.push datoms (d/datom e a v)))
        n      (volatile! 0)]
    (.forEach entities (fn [^js entity]
                         (let [e (vswap! n inc)]
                           (set! (.-e entity) e)
                           (add! e :resource/id (.-id entity))
                           (doseq [[a v] (.-attrs entity)] (add! e a v))
                           (doseq [tag (.-tags entity)] (add! e :resource/tags tag)))))
    (.forEach entities (fn [^js entity]
                         (.forEach ^js/Map (.-out entity)
                                   (fn [^js edge]
                                     (let [e (vswap! n inc) origin (.-origin edge) rel (.-rel edge)]
                                       (add! e :edge/from (.. edge -from -e))
                                       (add! e :edge/id (edge-id origin (.. edge -from -id) rel (.. edge -to -id)))
                                       (add! e :edge/origin origin)
                                       (add! e :edge/rel rel)
                                       (add! e :edge/to (.. edge -to -e)))))))
    (d/init-db datoms schema)))

(defn graph
  "What `replay` makes of these events from an empty db, but for the numbers of entities and
  transactions. Much quicker for many events."
  [events]
  (let [entities (js/Map.)]
    (run! #(fold! entities %) events)
    (->db entities)))

(def facts-query
  '[:find ?a ?v :in $ ?id :where [?e :resource/id ?id] [?e ?a ?v]])

(defn facts->entity [facts]
  (reduce (fn [m [a v]]
            (if (= :resource/tags a)
              (update m a (fnil conj #{}) v)
              (assoc m a v)))
          {} facts))

;; --- trimming ----------------------------------------------------------------

(defn trim
  "Drops events from before `cutoff` (ms) that no longer matter, or returns nil if
  there are none. Everything the user did stays. Of what adapters saw, the latest
  observation of each resource that still existed stays, and also the last sighting
  and removal of those the user recorded something about.
  Replaying the result gives the same graph at the cutoff and at any later point."
  [events cutoff]
  (let [marker     (when (= :log/trimmed (:event/type (first events))) (first events))
        events     (if marker (rest events) events)
        [old more] (split-with #(< (:event/at %) cutoff) events)
        ;; the newest event always stays, since numbering continues from it
        [old more] (if (seq more) [old more] [(butlast old) (take-last 1 old)])
        user?      #(= :user (:event/source %))
        known      (into #{}
                         (comp (filter user?)
                               (mapcat #(vals (select-keys (:event/data %)
                                                           [:resource/id :about :from :to]))))
                         events)
        needed     (reduce (fn [m {:event/keys [type data] :as e}]
                             (let [id (:resource/id data)]
                               (cond
                                 (user? e)                  m
                                 (= :resource/observed type) (assoc m id [e])
                                 (known id)                  (update m id #(conj (vec (take 1 %)) e))
                                 :else                       (dissoc m id))))
                           {} old)
        needed     (into #{} (comp cat (map :event/seq)) (vals needed))
        kept       (filter #(or (user? %) (needed (:event/seq %))) old)
        dropped    (- (count old) (count kept))]
    (when (pos? dropped)
      (into [{:event/seq    0
              :event/at     cutoff
              :event/source :log
              :event/type   :log/trimmed
              :event/data   {:through (:event/seq (last old))
                             :dropped (+ dropped (get-in marker [:event/data :dropped] 0))}}]
            cat [kept more]))))

(defn position
  "How many events at the start of the log have a seq up to and including `n`."
  [events n]
  (count (take-while #(<= (:event/seq %) n) events)))

(defn earliest
  "The first position on the timeline where the whole graph is still known."
  [events]
  (let [{:event/keys [type data]} (first events)]
    (if (= :log/trimmed type)
      (position events (:through data))
      (min 1 (count events)))))

;; --- what adapters diff against (main) ---------------------------------------

(def empty-known {:roots #{} :resources {}})

(defn track
  "Main's own, much smaller fold: watched roots and the last snapshot of each
  live resource. Notes are included so that commands can look them up."
  [known {:event/keys [type source data]}]
  (let [id (:resource/id data)]
    (case type
      :workspace/root-added   (update known :roots conj (:path data))
      :workspace/root-removed (update known :roots disj (:path data))
      :resource/observed      (assoc-in known [:resources id] (assoc data :source source))
      :knowledge/note-added   (assoc-in known [:resources id]
                                        {:resource/id id :resource/kind :note :source source})
      (:resource/removed
       :knowledge/note-removed) (update known :resources dissoc id)
      known)))
