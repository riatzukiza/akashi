(ns akashi.main.index
  "All nodes and links of the graph as maps, kept up to date by looking only at what each
  transaction touched. Going through the whole graph after each takes seconds once it has a
  few hundred thousand links, and all windows wait for that."
  (:require [akashi.patch :as patch]
            [akashi.projection :as projection]
            [datascript.core :as d]))

(defn- by-entity [db attr]
  (let [m (js/Map.)]
    (doseq [datom (d/datoms db :aevt attr)] (.set m (:e datom) (:v datom)))
    m))

(defn- all-nodes [db]
  (let [ids    (by-entity db :resource/id)
        labels (by-entity db :resource/label)
        states (by-entity db :resource/state)]
    (into {} (map (fn [{e :e kind :v}]
                    (let [id (.get ids e)] [id {:id id :kind kind :label (.get labels e) :state (.get states e)}])))
          (d/datoms db :aevt :resource/kind))))

(defn- all-edges [db]
  (let [ids     (by-entity db :resource/id)
        froms   (by-entity db :edge/from)
        tos     (by-entity db :edge/to)
        rels    (by-entity db :edge/rel)
        origins (by-entity db :edge/origin)]
    (into {} (map (fn [{e :e k :v}]
                    [k {:from (.get ids (.get froms e)) :to (.get ids (.get tos e))
                        :rel (.get rels e) :origin (.get origins e)}]))
          (d/datoms db :aevt :edge/id))))

(defn- drawn? [nodes {:keys [from to]}] (and (contains? nodes from) (contains? nodes to)))

(defn- required
  "[from to] when a link says so and it was observed."
  [{:keys [from to rel origin]}]
  (when (and (= "requires" rel) (= :observed origin)) [from to]))

(defn build
  "{:nodes {id node} :edges {key edge} :drawn the edges with something at both ends
  :requires #{[from to]}}."
  [db]
  (let [nodes (all-nodes db) edges (all-edges db)]
    {:nodes    (patch/stem nodes)
     :edges    edges
     :drawn    (patch/stem (into {} (filter #(drawn? nodes (val %))) edges))
     :requires (into #{} (keep required) (vals edges))}))

(defn- value [db e attr] (:v (first (d/datoms db :eavt e attr))))

(defn- node-at [db id]
  (when-let [e (d/entid db [:resource/id id])]
    (when-let [kind (value db e :resource/kind)]
      {:id id :kind kind :label (value db e :resource/label) :state (value db e :resource/state)})))

(defn- edge-at [db k]
  (when-let [e (d/entid db [:edge/id k])]
    (let [id #(when % (value db % :resource/id))]
      {:from (id (value db e :edge/from)) :to (id (value db e :edge/to))
       :rel (value db e :edge/rel) :origin (value db e :edge/origin)})))

(defn- put [m k v]
  (cond (nil? v) (dissoc m k) (= v (get m k)) m :else (assoc m k v)))

(defn touched
  "Adds to `so-far`, {:nodes ids :edges keys}, what a transaction with these datoms was about,
  and :settling? if it can decide what is settled, see views/settled."
  [so-far db tx-data]
  (reduce (fn [m {:keys [e a v]}]
            (case a
              :resource/id (update m :nodes conj v)
              (:resource/kind :resource/label :resource/state)
              (if-let [id (value db e :resource/id)] (update m :nodes conj id) m)
              :edge/id (update m :edges conj v)
              (:edge/from :edge/to :edge/rel :edge/origin)
              (if-let [k (value db e :edge/id)] (update m :edges conj k) m)
              m))
          (cond-> so-far
            (some (fn [{:keys [a v]}]
                    (or (keyword-identical? :github/state a) (keyword-identical? :race/superseded? a)
                        (and (keyword-identical? :edge/rel a) (= "on" v))))
                  tx-data)
            (assoc :settling? true))
          tx-data))

(def untouched {:nodes #{} :edges #{}})

(defn refresh
  "The index for `db`, given an earlier one and all that was touched since. The new :nodes and
  :drawn say what may differ from those before, see patch/from."
  [{:keys [nodes edges drawn requires]} db {ids :nodes ks :edges}]
  (let [after  (reduce #(put %1 %2 (node-at db %2)) nodes ids)
        ;; the links of what came or went are now drawn, or no longer
        ends   (into ks
                     (comp (filter #(not= (contains? nodes %) (contains? after %)))
                           (keep #(d/entid db [:resource/id %]))
                           (mapcat #(concat (d/datoms db :avet :edge/from %) (d/datoms db :avet :edge/to %)))
                           (map #(value db (:e %) :edge/id)))
                     ids)
        olds   (keep #(required (get edges %)) ks)
        edges  (reduce #(put %1 %2 (edge-at db %2)) edges ks)
        now    (reduce (fn [m k] (let [edge (get edges k)] (put m k (when (and edge (drawn? after edge)) edge))))
                       drawn ends)]
    {:nodes    (if (identical? after nodes) nodes (patch/from after nodes ids))
     :edges    edges
     :drawn    (if (identical? now drawn) drawn (patch/from now drawn ends))
     :requires (into (reduce disj requires olds) (keep #(required (get edges %))) ks)}))

;; --- of the live graph -------------------------------------------------------

(def ^:private too-many "From here on, as for another moment on the timeline, building it anew is quicker." 20000)

(defonce ^:private state (atom {:db nil :index nil :pending :all}))

(defn note!
  "Takes the report of a transaction on the live graph."
  [{:keys [db-after tx-data]}]
  (swap! state update :pending
         #(if (or (= :all %) (< too-many (+ (count tx-data) (count (:edges %)))))
            :all
            (touched (or % untouched) db-after tx-data))))

(defn adopt!
  "From now on it is about `db`, whose `index` may be known already."
  [db index]
  (reset! state {:db (when index db) :index index :pending (when-not index :all) :settling #js {}}))

(defn from-rows
  "The same as `build`, from the rows that disk.cljs keeps. `nodes` and `links` are js iterators
  of them. `share` gives the text that is in memory already for an equal one, if there is any."
  [nodes links share]
  (let [ids    (js/Map.)
        kinds  (js/Map.) ; one object for all that are equal
        one    (fn [s] (when s (or (.get kinds s) (let [k (keyword s)] (.set kinds s k) k))))
        found  (volatile! (transient {}))
        _      (doseq [^js r (es6-iterator-seq nodes)]
                 (let [id (share (.-id r))]
                   (.set ids (.-e r) id)
                   (when (.-kind r) (vswap! found assoc! id {:id id :kind (one (.-kind r)) :label (share (.-label r)) :state (one (.-state r))}))))
        nodes  (persistent! @found)
        rels   (js/Map.)
        rel-of (fn [s] (or (.get rels s) (do (.set rels s s) s)))
        edges  (volatile! (transient {}))
        drawn  (volatile! (transient {}))
        needs  (volatile! (transient #{}))]
    (doseq [^js r (es6-iterator-seq links)]
      (let [from (.get ids (.-f r)) to (.get ids (.-t r)) rel (rel-of (.-rel r)) origin (one (.-origin r))
            k    (projection/edge-id origin from rel to)
            edge {:from from :to to :rel rel :origin origin}]
        (vswap! edges assoc! k edge)
        (when (drawn? nodes edge) (vswap! drawn assoc! k edge))
        (when-let [pair (required edge)] (vswap! needs conj! pair))))
    {:nodes    (patch/stem nodes)
     :edges    (persistent! @edges)
     :drawn    (patch/stem (persistent! @drawn))
     :requires (persistent! @needs)}))

(defn of
  "The index for `db`, which is what the connection holds by now."
  [db]
  (let [{:keys [index pending] before :db} @state]
    (if (and index (identical? db before))
      index
      (let [index (if (or (nil? index) (= :all pending)) (build db) (refresh index db (or pending untouched)))]
        (swap! state (fn [{:keys [settling]}]
                       {:db db :index index :pending nil
                        :settling (if (or (nil? settling) (= :all pending) (:settling? pending)) #js {} settling)}))
        index))))

(defn settling
  "Another object whenever what is settled may have changed."
  [db]
  (of db)
  (:settling @state))
