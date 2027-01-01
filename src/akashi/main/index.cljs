(ns akashi.main.index
  "All nodes and links of the graph as maps, kept up to date by looking only at what each
  transaction touched. Going through the whole graph after each takes seconds once it has a
  few hundred thousand links, and all windows wait for that."
  (:require [akashi.patch :as patch]
            [akashi.projection :as projection]
            [akashi.race :as race]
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
  "{:nodes {id node} :drawn {key edge} of the edges with something at both ends
  :needs {key [from to]} of those that say something is required, :requires #{[from to]}}.
  Edges with nothing at an end are many, and only in the graph itself, see `edge-of`."
  [db]
  (let [nodes (all-nodes db)
        edges (all-edges db)
        needs (into {} (keep (fn [[k edge]] (when-let [pair (required edge)] [k pair]))) edges)]
    {:nodes    (patch/stem nodes)
     :drawn    (patch/stem (into {} (filter #(drawn? nodes (val %))) edges))
     :needs    needs
     :requires (set (vals needs))}))

(defn- value [db e attr] (:v (first (d/datoms db :eavt e attr))))

(defn- node-at [db id]
  (when-let [e (d/entid db [:resource/id id])]
    (when-let [kind (value db e :resource/kind)]
      {:id id :kind kind :label (value db e :resource/label) :state (value db e :resource/state)})))

(defn edge-of "The edge that is entity `e`." [db e]
  (let [id #(when % (value db % :resource/id))]
    {:from (id (value db e :edge/from)) :to (id (value db e :edge/to))
     :rel (value db e :edge/rel) :origin (value db e :edge/origin)}))

(defn- edge-at [db k] (some->> (d/entid db [:edge/id k]) (edge-of db)))

(defn- put [m k v]
  (cond (nil? v) (dissoc m k) (= v (get m k)) m :else (assoc m k v)))

(def suspicious
  "{attribute value}: what can make a thing a problem, with any value where that is nil."
  {:docker/id nil :git/conflicts nil :process/zombie? true :project/duplicates nil :github/alert nil
   :github/failing? true :github/yours? true :race/overtaken? true})

(def ^:private of-race (conj (set race/kinships) "written by"))

(defn- concerns
  "Adds to `so-far` which of these views a fact matters to: :settled, :race and :suspects."
  [so-far {:keys [a v]}]
  (cond-> so-far
    (or (keyword-identical? :github/state a) (keyword-identical? :race/superseded? a)
        (and (keyword-identical? :edge/rel a) (= "on" v)))
    (conj :settled)
    (or (= "race" (namespace a)) (and (keyword-identical? :edge/rel a) (of-race v))
        (and (keyword-identical? :resource/kind a) (= :pull-request v)))
    (conj :race)
    (contains? suspicious a) (conj :suspects)))

(defn touched
  "Adds to `so-far`, {:nodes ids :edges keys}, what a transaction with these datoms was about,
  and to :about the views that go through much of the graph and have to do so again: because of
  a datom, or because of what else is known of the thing it is about."
  [so-far db tx-data]
  (reduce (let [seen (js/Set.) ; several facts of one thing come in a row
                once (fn [m e k attr]
                       (if (.has seen e)
                         m
                         (do (.add seen e)
                             (if-let [id (value db e attr)] (update m k conj id) m))))]
            (fn [m {:keys [e a v]}]
              (case a
                :resource/id (update m :nodes conj v)
                (:resource/kind :resource/label :resource/state) (once m e :nodes :resource/id)
                :edge/id (update m :edges conj v)
                (:edge/from :edge/to :edge/rel :edge/origin) (once m e :edges :edge/id)
                m)))
          (let [things (into #{} (comp (remove #(= "edge" (namespace (:a %)))) (map :e)) tx-data)
                about  (reduce concerns (:about so-far #{}) tx-data)]
            (assoc so-far :about (reduce (fn [about e]
                                           (if (= 3 (count about)) (reduced about) (reduce concerns about (d/datoms db :eavt e))))
                                         about things)))
          tx-data))

(def untouched {:nodes #{} :edges #{} :about #{}})

(defn refresh
  "The index for `db`, given an earlier one and all that was touched since. The new :nodes and
  :drawn say what may differ from those before, see patch/from."
  [{:keys [nodes drawn needs requires]} db {ids :nodes ks :edges}]
  (let [after  (reduce #(put %1 %2 (node-at db %2)) nodes ids)
        ;; the links of what came or went are now drawn, or no longer
        ends   (into ks
                     (comp (filter #(not= (contains? nodes %) (contains? after %)))
                           (keep #(d/entid db [:resource/id %]))
                           (mapcat #(concat (d/datoms db :avet :edge/from %) (d/datoms db :avet :edge/to %)))
                           (map #(value db (:e %) :edge/id)))
                     ids)
        found  (into {} (map (fn [k] [k (edge-at db k)])) ends)
        now    (reduce (fn [m [k edge]] (put m k (when (and edge (drawn? after edge)) edge))) drawn found)
        now-by (reduce #(put %1 %2 (some-> (get found %2) required)) needs ks)]
    {:nodes    (if (identical? after nodes) nodes (patch/from after nodes ids))
     :drawn    (if (identical? now drawn) drawn (patch/from now drawn ends))
     :needs    now-by
     :requires (into (reduce disj requires (keep needs ks)) (keep now-by) ks)}))

;; --- of the live graph -------------------------------------------------------

(defonce ^:private state (atom {:db nil :index nil :pending :all}))

(defn note!
  "Takes the report of a transaction on the live graph."
  [{:keys [db-after tx-data]}]
  ;; However much it is: building it anew reads the whole graph from the disk, and for a large
  ;; one that is more than fits in memory.
  (swap! state update :pending #(if (= :all %) :all (touched (or % untouched) db-after tx-data))))

(defn adopt!
  "From now on it is about `db`, whose `index` may be known already."
  [db index]
  (reset! state {:db (when index db) :index index :pending (when-not index :all) :versions nil}))

(defn- collector
  "Takes rows one by one: all with :node!, then :linking!, then all with :link!. Then :index
  gives what `build` does."
  [share]
  (let [ids    (js/Map.)
        kinds  (js/Map.) ; one object for all that are equal
        one    (fn [s] (when s (or (.get kinds s) (let [k (keyword s)] (.set kinds s k) k))))
        found  (volatile! (transient {}))
        nodes  (volatile! nil)
        rels   (js/Map.)
        rel-of (fn [s] (or (.get rels s) (do (.set rels s s) s)))
        drawn  (volatile! (transient {}))
        needs  (volatile! (transient {}))]
    {:node!    (fn [^js r]
                 (let [id (share (.-id r))]
                   (.set ids (.-e r) id)
                   (when (.-kind r) (vswap! found assoc! id {:id id :kind (one (.-kind r)) :label (share (.-label r)) :state (one (.-state r))}))))
     :linking! (fn [] (vreset! nodes (persistent! @found)))
     :link!    (fn [^js r]
                 (let [from (.get ids (.-f r)) to (.get ids (.-t r)) rel (rel-of (.-rel r)) origin (one (.-origin r))
                       edge {:from from :to to :rel rel :origin origin}
                       pair (required edge)
                       ends? (drawn? @nodes edge)]
                   (when (or ends? pair)
                     (let [k (projection/edge-id origin from rel to)]
                       (when ends? (vswap! drawn assoc! k edge))
                       (when pair (vswap! needs assoc! k pair))))))
     :index    (fn []
                 (let [needs (persistent! @needs)]
                   {:nodes    (patch/stem @nodes)
                    :drawn    (patch/stem (persistent! @drawn))
                    :needs    needs
                    :requires (set (vals needs))}))}))

(defn from-rows
  "The same as `build`, from the rows that disk.cljs keeps. `nodes` and `links` are js iterators
  of them. `share` gives the text that is in memory already for an equal one, if there is any."
  [nodes links share]
  (let [{:keys [node! linking! link! index]} (collector share)]
    (doseq [r (es6-iterator-seq nodes)] (node! r))
    (linking!)
    (doseq [r (es6-iterator-seq links)] (link! r))
    (index)))

(defn from-rows-slowly
  "Resolves to that, and leaves the app room to respond in between."
  [nodes links share]
  (let [{:keys [node! linking! link! index]} (collector share)
        each (fn [^js rows f]
               (js/Promise.
                (fn [resolve reject]
                  ((fn step []
                     (try
                       (let [until (+ 15 (js/performance.now))]
                         (loop [n 1]
                           (let [^js row (.next rows)]
                             (cond (.-done row) (resolve nil)
                                   (and (zero? (mod n 100)) (< until (js/performance.now))) (do (f (.-value row)) (js/setTimeout step 5))
                                   :else (do (f (.-value row)) (recur (inc n)))))))
                       (catch :default e (reject e))))))))]
    (-> (each nodes node!)
        (.then (fn [] (linking!) (each links link!)))
        (.then index))))

(defn of
  "The index for `db`, which is what the connection holds by now."
  [db]
  (let [{:keys [index pending] before :db} @state]
    (if (and index (identical? db before))
      index
      (let [index (if (or (nil? index) (= :all pending)) (build db) (refresh index db (or pending untouched)))]
        (swap! state (fn [{:keys [versions]}]
                       {:db db :index index :pending nil
                        :versions (if (or (nil? before) (= :all pending)) nil (apply dissoc versions (:about pending)))}))
        index))))

(defn version
  "Another object whenever what view `k` finds may have changed, see `concerns`."
  [db k]
  (of db)
  (or (get-in @state [:versions k])
      (let [version #js {}]
        (swap! state assoc-in [:versions k] version)
        version)))
