(ns akashi.renderer.subs
  (:require [akashi.projection :as projection]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [re-posh.core :as rp]))

;; --- the graph, straight from DataScript -------------------------------------

(rp/reg-query-sub
 :graph/nodes
 '[:find ?id ?kind ?label ?state
   :where
   [?e :resource/kind ?kind]
   [?e :resource/id ?id]
   [?e :resource/label ?label]
   [?e :resource/state ?state]])

(rp/reg-query-sub
 :graph/edges
 '[:find ?key ?from ?to ?rel ?origin
   :where
   [?e :edge/id ?key]
   [?e :edge/from ?a]
   [?a :resource/id ?from]
   [?e :edge/to ?b]
   [?b :resource/id ?to]
   [?e :edge/rel ?rel]
   [?e :edge/origin ?origin]])

(rp/reg-query-sub
 :graph/tags
 '[:find ?id ?tag :where [?e :resource/tags ?tag] [?e :resource/id ?id]])

;; Not a pull: posh's pull throws once the entity it watches is retracted, which
;; is exactly what happens when the selected process exits.
(rp/reg-query-sub :resource/facts projection/facts-query)

(rf/reg-sub
 :resource/entity
 (fn [[_ id]] (rf/subscribe [:resource/facts id]))
 (fn [facts _] (projection/facts->entity facts)))

;; --- app-db ------------------------------------------------------------------

(doseq [k [:events :cursor :status :selected :inspection :linking
           :hidden-kinds :search :toast :loaded?]]
  (rf/reg-sub k (fn [db _] (get db k))))

(rf/reg-sub :earliest :<- [:events] (fn [events _] (projection/earliest events)))

(rf/reg-sub :live? :<- [:cursor] (fn [cursor _] (nil? cursor)))

(rf/reg-sub
 :roots
 :<- [:events] :<- [:cursor]
 (fn [[events cursor] _]
   (reduce (fn [roots {:event/keys [type data]}]
             (case type
               :workspace/root-added   (conj roots (:path data))
               :workspace/root-removed (disj roots (:path data))
               roots))
           (sorted-set)
           (if cursor (subvec events 0 cursor) events))))

;; --- derived -----------------------------------------------------------------

(rf/reg-sub
 :kind-counts
 :<- [:graph/nodes]
 (fn [nodes _] (frequencies (map second nodes))))

(rf/reg-sub
 :nodes-by-id
 :<- [:graph/nodes]
 (fn [nodes _]
   (into {} (map (fn [[id kind label state]]
                   [id {:id id :kind kind :label label :state state}]))
         nodes)))

(rf/reg-sub
 :matches
 :<- [:search] :<- [:nodes-by-id] :<- [:graph/tags]
 (fn [[search nodes tags] _]
   (let [q (str/lower-case (str/trim search))]
     (when (seq q)
       (let [tagged (into #{} (comp (filter #(str/includes? (str/lower-case (second %)) q))
                                    (map first))
                          tags)]
         (into {} (filter (fn [[id {:keys [label]}]]
                            (or (tagged id) (str/includes? (str/lower-case label) q))))
               nodes))))))

(rf/reg-sub
 :scene
 :<- [:nodes-by-id] :<- [:graph/edges] :<- [:hidden-kinds]
 (fn [[nodes edges hidden] _]
   (let [shown (into {} (remove (comp hidden :kind val)) nodes)]
     {:nodes shown
      :edges (into {} (keep (fn [[key from to rel origin]]
                              (when (and (shown from) (shown to))
                                [key {:from from :to to :rel rel :origin origin}])))
                   edges)})))

(rf/reg-sub
 :resource/links
 :<- [:graph/edges] :<- [:nodes-by-id]
 (fn [[edges nodes] [_ id]]
   (->> edges
        (keep (fn [[_ from to rel origin]]
                (cond
                  (= id from) {:out? true :rel rel :origin origin :other (nodes to)}
                  (= id to)   {:out? false :rel rel :origin origin :other (nodes from)})))
        (filter :other)
        (sort-by (juxt (comp #(if (= :user %) 0 1) :origin) (comp not :out?) :rel
                       (comp :label :other))))))

(defn- mentions? [id {:keys [command] :as data}]
  (some #(= id %) (concat (vals (select-keys data [:resource/id :about :from :to]))
                          (vals (select-keys command [:resource/id])))))

(rf/reg-sub
 :resource/history
 :<- [:events] :<- [:cursor]
 (fn [[events cursor] [_ id]]
   (->> (rseq (if cursor (subvec events 0 cursor) events))
        (filter #(mentions? id (:event/data %)))
        (take 30))))
