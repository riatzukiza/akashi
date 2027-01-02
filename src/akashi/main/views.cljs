(ns akashi.main.views
  "Everything a window can show, worked out here from the one graph and session.
  Only what someone is watching is kept up to date."
  (:require ["vm" :as vm]
            [akashi.activity :as activity]
            [akashi.contents :as contents]
            [akashi.desktop :as desktop]
            [akashi.emacs :as emacs]
            [akashi.graphs :as graphs]
            [akashi.health :as health]
            [akashi.inspectors :as inspectors]
            [akashi.log :as log]
            [akashi.main.discord :as discord]
            [akashi.main.documents :as documents]
            [akashi.main.index :as index]
            [akashi.main.messages :as messages]
            [akashi.main.remote :as remote]
            [akashi.main.session :as session]
            [akashi.patch :as patch]
            [akashi.projection :as projection]
            [akashi.race :as race]
            [akashi.walk :as walk]
            [clojure.string :as str]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [reagent.core :as r]
            [reagent.ratom :as ratom :refer-macros [reaction]]))

(def for-windows
  "The views a window may watch. The others only feed these."
  #{:scene :scene/part :marks :selected :lit :problems/shown
    :graphs :graph/controls :graph/found :graph/vocabulary
    :search :search/results :problems/groups :focus
    :roots :status :live? :kind-counts
    :inspector :inspectors :inspection :timeline :linking :toast :detached
    :workspaces/list :workspaces/map :workspaces/contents :look
    :emacs/summary :emacs/map :emacs/contents
    :documents/view :documents/remote :documents/found :documents/picture :documents/pdf :documents/kinds
    :discord/view :discord/messages :discord/kinds
    :following :walk/guide :walk/view
    :recording :activity :activity/chains :activity/hot :usage
    :race/board :race/totals})

;; --- the graph, straight from DataScript -------------------------------------

(defn settled
  "Ids of the review threads that were resolved, and of the comments in them, and of the
  solutions that a better one took the record from."
  [db]
  (into (into #{} (map #(:resource/id (d/entity db (:e %)))) (d/datoms db :aevt :race/superseded?))
        (comp (filter #(= "resolved" (:v %)))
              (mapcat (fn [{e :e}]
                        (cons e (for [edge (d/datoms db :avet :edge/to e)
                                      :let [edge (d/entity db (:e edge))]
                                      :when (= ["on" :observed] [(:edge/rel edge) (:edge/origin edge)])]
                                  (:db/id (:edge/from edge))))))
              (map #(:resource/id (d/entity db %))))
        (d/datoms db :aevt :github/state)))

(defn claims
  "Ids of the solutions that weren't merged, and of the pull requests they are in."
  [db]
  (into #{}
        (comp (map #(d/entity db (:e %)))
              (filter race/claim?)
              (mapcat (fn [{:race/keys [pr] :resource/keys [id]}] (cond-> [id] pr (conj (race/pr-id pr))))))
        (d/datoms db :aevt :race/state)))

(defn- reg-seldom!
  "A view of the graph that goes through much of it, which is only done again when something
  changed that it is about. Most changes are about something else."
  [id k find]
  (rf/reg-sub-raw
   id
   (fn [_ _]
     (let [last (atom nil)]
       (reaction
        (let [db @session/graph, version (index/version db k)]
          (when-not (identical? version (:version @last))
            (reset! last {:version version :found (find db)}))
          (:found @last)))))))

(reg-seldom! :graph/claims :race claims)
(reg-seldom! :graph/settled :settled settled)

(session/on-change! ::index index/note!)
(rf/reg-sub-raw :nodes-by-id (fn [_ _] (reaction (:nodes (index/of @session/graph)))))
(rf/reg-sub-raw :graph/drawn (fn [_ _] (reaction (:drawn (index/of @session/graph))))) ; those with both ends there

;; From the index, and not as queries: one that asks for every attribute of what it finds
;; goes through all there is, again after each change.

(defn facts
  "[attribute value] of all that is known of a resource itself."
  [db id]
  (when-let [e (d/entid db [:resource/id id])] (mapv (juxt :a :v) (d/datoms db :eavt e))))

(defn tags "#{[id tag]}" [db]
  (into #{} (map (fn [{:keys [e v]}] [(:resource/id (d/entity db e)) v])) (d/datoms db :aevt :resource/tags)))

(rf/reg-sub-raw :graph/tags (fn [_ _] (reaction (tags @session/graph))))

(rf/reg-sub-raw :resource/facts (fn [_ [_ id]] (reaction (facts @session/graph id))))

(rf/reg-sub
 :resource/entity
 (fn [[_ id]] (rf/subscribe [:resource/facts id]))
 (fn [facts _] (projection/facts->entity facts)))

(defn suspects
  "[id attribute value] of all that has one of the attributes that can make it a problem.
  The other issues, comments and runs are many."
  [db]
  (into []
        (comp (mapcat (fn [[attr wanted]]
                        (cond->> (d/datoms db :aevt attr) (some? wanted) (filter #(= wanted (:v %))))))
              (map :e)
              (distinct)
              (mapcat (fn [e]
                        (let [id (:v (first (d/datoms db :eavt e :resource/id)))]
                          (map (fn [d] [id (:a d) (:v d)]) (d/datoms db :eavt e))))))
        index/suspicious))

(reg-seldom! :graph/suspects :suspects suspects)

(defn- facts-of [db e] (into {} (map (juxt :a :v)) (d/datoms db :eavt e)))

(defn- written-by [db id]
  (some #(let [link (d/entity db (:e %))] (when (= "written by" (:edge/rel link)) (:resource/id (:edge/to link))))
        (d/datoms db :avet :edge/from (d/entid db [:resource/id id]))))

(defn race-facts
  "All there is about Race to Zero, for race/board."
  [db]
  (let [found (into [] (comp (map #(facts-of db (:e %))) (filter #(= :present (:resource/state %))))
                    (d/datoms db :aevt :race/race))]
    {:entities found
     ;; git may only know the name of someone, which is no login
     :people   (into {} (for [[who own] (group-by :race/by (filter #(= :solution (:resource/kind %)) found)) :when who
                              :let [id (some #(written-by db (:resource/id %)) own)] :when id]
                          [who id]))
     :pulls    (into {} (for [{:race/keys [pr] :as s} found :when (and pr (race/claim? s))
                              :let [e (d/entid db [:resource/id (race/pr-id pr)])] :when e]
                          [pr (facts-of db e)]))
     :links    (let [alike? (set race/kinships)]
                 (vec (for [{:keys [e v]} (d/datoms db :aevt :edge/rel) :when (alike? v)
                            :let [{:edge/keys [from to]} (d/entity db e)] :when (and from to)]
                        [(:resource/id from) v (:resource/id to)])))}))

;; apart, so that the board is only worked out again when any of this changed
(reg-seldom! :race/facts :race race-facts)
(rf/reg-sub :race/board :<- [:race/facts] (fn [{:keys [entities pulls links people]} _] (race/board entities pulls links people)))
(rf/reg-sub :race/totals :<- [:race/board] (fn [board _] (:totals board)))

;; --- app-db ------------------------------------------------------------------

(doseq [k [:following :walk :log :cursor :status :selected :inspections :drafts :shown :held :linking :growing
           :search :focus :toast :detached :subviews :workspaces :desktop :emacs :documents :discord :recording :activity :usage :look]]
  (rf/reg-sub k (fn [db _] (get db k))))

(rf/reg-sub :earliest :<- [:log] (fn [log _] (:earliest log 0)))

(rf/reg-sub :live? :<- [:cursor] (fn [cursor _] (nil? cursor)))

(rf/reg-sub
 :roots ; nil while the log is loading
 :<- [:log] :<- [:cursor]
 (fn [[log cursor] _]
   (when log (log/roots-at (session/the-log) (or cursor (:latest log))))))

;; --- workspaces --------------------------------------------------------------

(defn- summary [live saved detached name]
  (let [l (desktop/by-name live name) s (desktop/by-name saved name)]
    {:name     name
     :output   (:output l)
     :visible? (boolean (:visible? l))
     :focused? (boolean (:focused? l))
     :live?    (some? l)
     :saved?   (some? s)
     :changed? (boolean (and l s (not (desktop/same? l s))))
     :resized? (boolean (and l s (desktop/resized? l s)))
     :count    (count (desktop/windows (or l s)))
     :panels?  (boolean (some detached (desktop/panels (or l s))))}))

(rf/reg-sub
 :workspaces/list ; those on screen and those only remembered, without what is in them
 :<- [:workspaces] :<- [:desktop] :<- [:detached]
 (fn [[saved live detached] _]
   {:i3? (some? live)
    :all (mapv #(summary live saved detached %) (distinct (map :name (concat live saved))))}))

(rf/reg-sub-raw
 :workspaces/past ; as the graph has them
 (fn [_ _] (reaction (contents/workspaces @session/graph))))

(rf/reg-sub-raw
 :workspaces/map ; the same with their windows, at the moment shown
 (fn [_ _]
   (reaction
    (if @(rf/subscribe [:live?])
      (let [live  @(rf/subscribe [:desktop])
            saved @(rf/subscribe [:workspaces])]
        (update @(rf/subscribe [:workspaces/list]) :all
                (partial mapv (fn [{:keys [name] :as w}]
                                (merge w (select-keys (or (desktop/by-name live name)
                                                          (desktop/recalled (desktop/by-name saved name)))
                                                      [:tiled :floating]))))))
      {:i3? true :past? true
       :all (mapv #(assoc % :live? true :count (count (desktop/windows %)))
                  @(rf/subscribe [:workspaces/past]))}))))

(rf/reg-sub-raw
 :frame/windows ; ids of the windows in a workspace, a container, or of the window itself.
 ;; Of Emacs, those of the buffers in them
 (fn [_ [_ id]]
   (reaction (or (desktop/windows-of (:all @(rf/subscribe [:workspaces/map])) id)
                 (emacs/resources-of @(rf/subscribe [:emacs/map]) id)))))

(rf/reg-sub-raw
 :workspaces/contents ; {window-id what runs in it and what that is connected to}
 (fn [_ _]
   (let [ids (reaction (into [] (comp (mapcat desktop/windows) (map :id))
                             (:all @(rf/subscribe [:workspaces/map]))))]
     (reaction
      (let [db @session/graph]
        (into {} (keep (fn [id] (when-let [c (contents/of-window db id)] [id c]))) @ids))))))

;; --- Emacs -------------------------------------------------------------------

(rf/reg-sub-raw
 :emacs/map ; its frames and buffers at the moment shown, or nil
 (fn [_ _]
   (reaction (if @(rf/subscribe [:live?])
               @(rf/subscribe [:emacs])
               (some-> (contents/emacs @session/graph) (assoc :past? true))))))

(rf/reg-sub
 :emacs/summary
 :<- [:emacs]
 (fn [{:keys [all buffers version]} _]
   (when version
     {:frames (count all) :buffers (count buffers) :unsaved (count (filter :modified? buffers))})))

(rf/reg-sub-raw
 :emacs/contents ; {buffer-id what runs in it and what it is connected to}
 (fn [_ _]
   (let [ids (reaction (mapv :id (:buffers @(rf/subscribe [:emacs/map]))))]
     (reaction
      (let [db @session/graph]
        (into {} (keep (fn [id] (when-let [c (contents/of-window db id)] [id c]))) @ids))))))

;; --- documents ---------------------------------------------------------------

(rf/reg-sub-raw
 :documents/view ; the one shown with what it is linked to, and where you came from
 (fn [_ _]
   (let [page (reaction (let [{:keys [trail at]} @(rf/subscribe [:documents])]
                          (some->> (:id (get trail at)) (documents/page @documents/library))))
         among (reaction (some->> @page (documents/among @documents/library)))]
     (reaction
      (let [{:keys [trail at visit editing?]} @(rf/subscribe [:documents])
            {:keys [id] :as shown} @page]
        {:page     shown
         :among    @among
         :known    (let [nodes @(rf/subscribe [:nodes-by-id])] (some #(when (contains? nodes %) %) [id (some-> id remote/on-graph)]))
         :part     (:part (get trail at))
         :visit    visit
         :editing? (boolean editing?)
         :trail    (mapv #(documents/label (:id %)) trail)
         :at       at
         :ready?   (some? @documents/library)
         :progress @documents/progress})))))

(rf/reg-sub :documents/remote :<- [:documents] (fn [documents _] (:remote documents)))
(rf/reg-sub-raw :documents/found (fn [_ [_ text]] (reaction (documents/found @documents/library text))))
(rf/reg-sub-raw :documents/picture (fn [_ [_ id]] (reaction (documents/picture id))))
(rf/reg-sub-raw :documents/pdf (fn [_ [_ id]] (reaction (or (documents/pdf id) :none))))

;; --- a walkthrough -------------------------------------------------------------

(defn- called [{:keys [id copy]} nodes] (or (:label (nodes id)) (documents/label (if copy (str "file:" copy) id))))

(rf/reg-sub
 :walk/guide
 :<- [:walk] :<- [:nodes-by-id]
 (fn [[{:keys [title steps views listens? ended?] :as walk} nodes] _]
   (when (and walk (not ended?))
     {:title title :steps steps :listens? (boolean listens?)
      :views (mapv (fn [{:keys [n note] :as view}] {:n n :note note :label (called view nodes)}) views)})))

(rf/reg-sub-raw
 :walk/view ; by its panel: a file as a :page, as in the view of documents, and anything else as an :entity
 (fn [_ [_ panel]]
   (reaction
    (when-let [{:keys [id copy step] :as view} (some #(when (= panel (:n %)) %) (:views @(rf/subscribe [:walk])))]
      (merge (select-keys view [:id :note :part :line])
             {:visit step :ready? true :label (called view @(rf/subscribe [:nodes-by-id]))}
             (cond
               copy                     {:page (documents/copy id copy)}
               (documents/id->path id)  {:page (documents/page @documents/library id) :ready? (some? @documents/library)}
               :else                    {:entity  @(rf/subscribe [:resource/entity id])
                                         :problem (some-> (get @(rf/subscribe [:problems]) id) (select-keys [:severity :cause]))}))))))

;; --- Discord -----------------------------------------------------------------

(rf/reg-sub-raw
 :discord/view ; the servers and channels, how far they were read, and where you are
 (fn [_ _]
   (let [all (reaction @messages/version (messages/overview))
         at  (reaction (let [{:keys [at]} @(rf/subscribe [:discord])] (discord/place at)))]
     (reaction (assoc @all :at @at :visit (:visit @(rf/subscribe [:discord])))))))

(defn- with-nodes
  "A message with what its links are on the graph, if they are there."
  [nodes {:keys [id links files] :as message}]
  (let [node #(when-let [n (nodes %)] (select-keys n [:id :kind :label]))]
    (-> (dissoc message :key :guild)
        (assoc :known? (contains? nodes (str "discord:message:" id))
               :files  (mapv #(assoc % :node (str "discord:file:" id ":" (:id %))) files)
               :links  (mapv (fn [{:keys [ids] :as link}] (-> (dissoc link :ids) (assoc :node (some node ids)))) links)))))

(rf/reg-sub-raw
 :discord/messages ; see messages/found
 (fn [_ [_ asked]]
   (let [found (reaction @messages/version (messages/found asked))
         names (reaction @messages/version (into {} (map (juxt :id :name)) (messages/channels)))]
     (reaction
      (let [nodes @(rf/subscribe [:nodes-by-id])]
        (update @found :all (partial mapv #(assoc (with-nodes nodes %) :in (@names (:channel %))))))))))

(defn discord-within
  "Ids of the servers, channels or messages with these `ids`, of all that is in them, and of what
  that leads to."
  [db ids]
  (let [e-of  #(d/entid db [:resource/id %])
        ends  (fn [end other rels es]
                (into #{} (comp (mapcat #(d/datoms db :avet end %)) (map :e)
                                (filter #(contains? rels (:v (first (d/datoms db :eavt % :edge/rel)))))
                                (map #(:v (first (d/datoms db :eavt % other)))))
                      es))
        start (into #{} (keep e-of) ids)
        all   (loop [found start, edge start]
                (let [next (remove found (ends :edge/to :edge/from #{"in" "attached to"} edge))]
                  (if (seq next) (recur (into found next) next) found)))
        to    (ends :edge/from :edge/to #{"in" "attached to" "written by" "mentions" "replies to"} all)
        homes (ends :edge/from :edge/to #{"in" "only in"} to)]
    (into #{} (map #(:v (first (d/datoms db :eavt % :resource/id)))) (-> all (into to) (into homes)))))

(rf/reg-sub-raw
 :discord/shown ; ids of what its graph shows. Only worked out again when there is more of Discord
 (fn [_ _]
   (let [at (reaction (:at @(rf/subscribe [:discord/view])))]
     (reaction
      @discord/on-graph
      @(rf/subscribe [:cursor])
      (let [{:keys [server channel]} @at]
        (discord-within @session/graph
                        (cond channel [(str "discord:channel:" channel)]
                              server  [(str "discord:server:" server)]
                              :else   (map #(str "discord:server:" (:id %)) (messages/guilds)))))))))

(rf/reg-sub
 :discord/kinds ; how many of each that graph has before filters
 :<- [:nodes-by-id] :<- [:discord/shown]
 (fn [[nodes shown] _] (frequencies (keep #(:kind (get nodes %)) shown))))

;; --- activity ----------------------------------------------------------------

(rf/reg-sub :activity/causes :<- [:activity] (fn [entries _] (activity/causes (vals entries))))

(rf/reg-sub
 :activity/chains ; what led to what, and why it is thought so
 :<- [:activity] :<- [:activity/causes]
 (fn [[entries causes] _]
   {:causes causes
    :chains (mapv (fn [chain] (update chain :steps (partial mapv (partial mapv :n))))
                  (take 100 (activity/chains (vals entries) causes)))}))

(rf/reg-sub
 :activity/hot ; {id at} of what on the graph something just happened to
 :<- [:activity]
 (fn [entries _]
   (let [newest (reverse (vals entries))
         end    (:at (first newest))]
     (into {} (for [e (reverse (take-while #(< (- end 3000) (:at %)) newest)), id (activity/touches e)]
                [id (:at e)])))))

;; --- derived -----------------------------------------------------------------

(rf/reg-sub
 :kind-counts
 :<- [:nodes-by-id]
 (fn [nodes _] (frequencies (map :kind (vals nodes)))))

(defn mark
  "`nodes` with what else decides how they are drawn. `before` is the outcome for an earlier
  version, {:nodes :settled :claims :marked}, of which only what changed is done again."
  [before nodes settled claims]
  (let [marked (:marked before)
        ids    (if marked
                 (into (set (patch/changed-keys (:nodes before) nodes))
                       (mapcat (fn [[a b]] (when-not (identical? a b) (concat (remove a b) (remove b a)))))
                       [[(:settled before) settled] [(:claims before) claims]])
                 (keys nodes))
        now    (reduce (fn [m id]
                         (let [n (get nodes id)
                               n (cond-> n (and n (settled id)) (assoc :settled? true) (and n (claims id)) (assoc :claim? true))]
                           (cond (nil? n) (dissoc m id) (= n (get m id)) m :else (assoc m id n))))
                       (or marked {}) ids)]
    {:nodes nodes :settled settled :claims claims
     :marked (cond (nil? marked) (patch/stem now) (identical? now marked) marked :else (patch/from now marked ids))}))

(rf/reg-sub-raw
 :nodes/marked ; the same for all graph views
 (fn [_ _]
   (let [before (atom nil)]
     (reaction (:marked (swap! before mark @(rf/subscribe [:nodes-by-id]) @(rf/subscribe [:graph/settled])
                               @(rf/subscribe [:graph/claims])))))))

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

;; --- graph views -------------------------------------------------------------

(rf/reg-sub :graphs/all (fn [db _] (:graphs db)))
(rf/reg-sub :graphs :<- [:graphs/all] (fn [graphs _] (mapv #(select-keys % [:id :name]) graphs)))

(rf/reg-sub
 :graph/controls ; by number, or by the id of what it is about on the map of workspaces
 :<- [:graphs/all] :<- [:subviews]
 (fn [[graphs subviews] [_ id]]
   (if (string? id)
     (or (get subviews id) (graphs/subview id))
     (graphs/by-id graphs id))))

(rf/reg-sub
 :graph/hidden-kinds
 (fn [[_ id]] (rf/subscribe [:graph/controls id]))
 (fn [graph _] (:hidden-kinds graph #{})))

(rf/reg-sub
 :now ; at the moment shown, so that the past looks like it did then
 :<- [:log] :<- [:cursor]
 (fn [[log cursor] _]
   (:event/at (log/event-at (session/the-log) (or cursor (:latest log 0))))))

(def ^:private patience "In ms. All windows wait while a query runs." 1000)

(defonce ^:private too-slow (atom #{})) ; queries not to try again on every change
(defonce ^:private retries (r/atom {}))  ; {query n}, for the views waiting on its answer

(rf/reg-fx
 :query/retry ; one graph view may ask for it while others still show that it was too slow
 (fn [query]
   (when (@too-slow query)
     (swap! too-slow disj query)
     (swap! retries update query inc))))

(defn in-time
  "Calls `f`, but not for longer than `patience`, or `ms`: a timeout of vm interrupts anything."
  ([f] (in-time f patience))
  ([f ms] (.runInNewContext vm "f()" #js {:f f} #js {:timeout ms})))

(defn took-too-long? [e] (= "ERR_SCRIPT_EXECUTION_TIMEOUT" (.-code e)))

(defn find-in
  "What a rule's query finds, or {:error text}. nil when there is nothing to ask."
  [db query about]
  (if (@too-slow query)
    {:error "This takes too long. Start from something known, or narrow it down first."}
    (try
      (in-time #(graphs/ask db query about))
      (catch :default e
        (if (took-too-long? e)
          (do (swap! too-slow conj query) (find-in db query about))
          {:error (or (ex-message e) (str e))})))))

(rf/reg-sub-raw
 :rule/found ; by query, so that graph views asking the same share the answer
 (fn [_ [_ query]]
   (doto (reaction
          @(r/cursor retries [query])
          (find-in @session/graph query
                   ;; only what the query is about, or it would be asked again on every click
                   (cond-> {}
                     (graphs/mentions? query '?selected) (assoc :selected @(rf/subscribe [:selected]))
                     (graphs/mentions? query 'recent)    (assoc :now @(rf/subscribe [:now]))
                     (graphs/mentions? query '?now)      (assoc :now @(rf/subscribe [:now])))))
     ;; no longer asked by any view, so the next to ask starts afresh
     (ratom/add-on-dispose! (fn [_] (swap! too-slow disj query))))))

(defn- tied
  "The links of one relation that have this at an end."
  [db rel id]
  (when-let [e (d/entid db [:resource/id id])]
    (for [end [:edge/from :edge/to], {link :e} (d/datoms db :avet end e)
          :let [link (d/entity db link)] :when (= rel (:edge/rel link))]
      link)))

(defn- ends [link] [(:resource/id (:edge/from link)) (:resource/id (:edge/to link))])

(defn- links-of
  "The links between documents that have this one at an end, or a copy of it: what links to a file
  on GitHub links to your own."
  [db id]
  (let [copies (tied db "copied to" id)]
    (concat copies (mapcat #(tied db "links to" %) (into #{id} (mapcat ends) copies)))))

(defn documents-within
  "Ids of the documents at most `n` links away from one."
  [db id n]
  (loop [n n, found #{id}, edge #{id}]
    (if (or (zero? n) (empty? edge))
      found
      (let [next (into #{} (comp (mapcat #(links-of db %)) (mapcat ends) (remove found)) edge)]
        (recur (dec n) (into found next) next)))))

(defn with-homes
  "Those, and the folder, website or repository each is in."
  [ids edges]
  (into ids (keep (fn [[_ {:keys [from rel to]}]] (when (and (= "in" rel) (contains? ids from)) to))) edges))

(defn linked-documents
  "Ids of all that something links to or that links to something."
  [edges]
  (persistent! (reduce-kv (fn [ids _ {:keys [from rel to]}] (if (or (= "links to" rel) (= "copied to" rel)) (-> ids (conj! from) (conj! to)) ids))
                          (transient #{}) edges)))

(rf/reg-sub :documents/current :<- [:documents/view] (fn [{:keys [known]} _] known)) ; its id on the graph

(rf/reg-sub-raw
 :documents/shown ; ids of what the graph of documents shows
 (fn [_ _]
   (let [reach (reaction (:reach @(rf/subscribe [:graph/controls "documents"])))]
     (reaction
      (let [edges @(rf/subscribe [:graph/drawn])]
        (with-homes (let [id @(rf/subscribe [:documents/current])]
                      (cond (and id @reach) (documents-within @session/graph id @reach)
                            @reach          #{}
                            id              (conj (linked-documents edges) id)
                            :else           (linked-documents edges)))
                    edges))))))

(rf/reg-sub
 :documents/kinds ; how many of each that graph has before filters
 :<- [:nodes-by-id] :<- [:documents/shown]
 (fn [[nodes shown] _] (frequencies (keep #(:kind (get nodes %)) shown))))

(rf/reg-sub-raw
 :reach/found ; ids of what is close enough to the windows a graph view is about
 (fn [_ [_ id]]
   (case id
     "documents" (rf/subscribe [:documents/shown])
     "discord"   (rf/subscribe [:discord/shown])
     (let [reach (reaction (:reach @(rf/subscribe [:graph/controls id])))]
       ;; nothing when those windows are gone: without an answer it would be the whole graph
       (reaction (when @reach
                   (or (contents/within @session/graph @(rf/subscribe [:frame/windows id]) @reach) #{})))))))

(defn around-document [db id]
  (when-let [links (when id (seq (links-of db id)))]
    {:nodes (into #{id} (mapcat ends) links) :edges (into #{} (map :edge/id) links)}))

(defn lit-documents
  "The one you read and what is linked to it, if anything is."
  [db id]
  (or (around-document db id) (when id {:nodes #{id} :edges #{}})))

(rf/reg-sub-raw
 :rules/found ; the rules of a graph view that are on and have an answer
 (fn [_ [_ id]]
   (reaction
    (into (if-let [found @(rf/subscribe [:reach/found id])]
            [{:does :only :found {:nodes found}}]
            [])
          (keep (fn [{:keys [query on?] :as rule}]
                  (when on?
                    (let [found @(rf/subscribe [:rule/found query])]
                      (when (and found (not (:error found)))
                        (graphs/answer rule found (when (graphs/mentions? query '?selected)
                                                    @(rf/subscribe [:selected]))))))))
          (:rules @(rf/subscribe [:graph/controls id]))))))

(rf/reg-sub-raw
 :marks ; one about windows has those lit, as if by a rule
 (fn [_ [_ id]]
   (reaction
    (graphs/marks
     (cond->> @(rf/subscribe [:rules/found id])
       (= "documents" id) (cons {:does :light :found (lit-documents @session/graph @(rf/subscribe [:documents/current]))})
       (and (string? id) (not (#{"documents" "discord"} id)))
       (cons {:does :light :found (contents/around @session/graph @(rf/subscribe [:frame/windows id]))}))))))

(rf/reg-sub-raw
 :graph/found ; for the controls: {rule-id {:nodes n :edges n} or {:error text}}
 (fn [_ [_ id]]
   (reaction
    (into {}
          (for [{:keys [id query on?]} (:rules @(rf/subscribe [:graph/controls id])) :when on?
                :let [{:keys [error] :as found} @(rf/subscribe [:rule/found query])]]
            [id (if error found (some-> found (update-vals #(some-> % count))))])))))

(defn vocabulary
  "What there is to ask about: attributes and relations, each with how many have it
  and, for an attribute, one of its values."
  [db]
  {:attrs     (->> (d/datoms db :aevt)
                   (partition-by :a)
                   (keep (fn [datoms]
                           (let [{:keys [a v]} (first datoms)]
                             (when-not (#{"edge" "db"} (namespace a))
                               {:attr a :count (count datoms)
                                :example (let [s (pr-str v)] (subs s 0 (min 60 (count s))))}))))
                   (sort-by :attr)
                   vec)
   :relations (->> (d/datoms db :aevt :edge/rel) (map :v) frequencies (sort-by key) vec)})

(rf/reg-sub-raw :graph/vocabulary (fn [_ _] (reaction (vocabulary @session/graph))))

;; --- problems ----------------------------------------------------------------

(rf/reg-sub-raw :requires (fn [_ _] (reaction (:requires (index/of @session/graph)))))

(rf/reg-sub :circles :<- [:requires] (fn [edges _] (health/circles edges)))

(defn with-circles
  "Adds those that are in a circle of namespaces to `problems`, {id problem}."
  [problems circles nodes]
  (into problems
        (for [[id ids] circles :let [{:keys [label]} (nodes id)] :when label]
          [id (assoc (health/circular ids) :id id :label label)])))

(defn problems-of-one
  "{id problem} of what has one by itself, given its `suspects`."
  [facts]
  (let [entities (reduce (fn [m [id a v]] (assoc-in m [id a] v)) {} facts)]
    (into {}
          (keep (fn [[id {:resource/keys [label state] :docker/keys [project lost-folders]
                          :github/keys [repo] :as e}]]
                  (when-let [p (and (= :present state) (health/problem e))]
                    [id (assoc p :id id :label label :project (or project repo)
                               :folders lost-folders)])))
          entities)))

(rf/reg-sub
 :problems ; by resource id
 :<- [:problems/of-one] :<- [:circles] :<- [:nodes-by-id]
 (fn [[problems circles nodes] _] (with-circles problems circles nodes)))

(rf/reg-sub
 :problems/of-one ; those a resource shows by itself
 :<- [:graph/suspects]
 (fn [facts _] (problems-of-one facts)))

(rf/reg-sub :problems/by-cause :<- [:problems] (fn [ps _] (health/by-cause (vals ps))))
(rf/reg-sub :problems/by-folder :<- [:problems] (fn [ps _] (health/by-folder (vals ps))))
(rf/reg-sub :problems/by-project :<- [:problems] (fn [ps _] (health/by-project (vals ps))))

(rf/reg-sub
 :focused-ids ; members of the group picked in the problems list
 :<- [:focus] :<- [:problems/by-cause] :<- [:problems/by-folder] :<- [:problems/by-project]
 :<- [:nodes-by-id] :<- [:problems]
 (fn [[[k title] causes folders projects nodes problems] _]
   (when k
     (let [ids (some #(when (= title (:title %)) (:ids %))
                     (case k :cause causes :folder folders :project projects))]
       (if (= :folder k)
         (into (set ids) (keep (fn [[id n]]
                                 (when (and (= :missing (:kind n)) (= title (:label n))) id)))
               nodes)
         (into (set ids) (mapcat (comp :involves problems)) ids))))))

(rf/reg-sub
 :lit ; what stays bright on the graph: a search, or else the picked group
 :<- [:matches] :<- [:focused-ids]
 (fn [[matches focused] _]
   (if matches (set (keys matches)) focused)))

(defn- narrowed
  "What the filters of a graph view leave of the graph, or nil when that is everything."
  [[nodes edges hidden found]]
  (when (graphs/filtered? hidden found)
    (graphs/narrow {:nodes nodes :edges edges} {:hidden hidden :found found})))

(def ^:private much
  "A graph view with more than this is narrowed by its window, which mostly has the whole graph
  already. Sending nearly all of a large one again takes some 200 MB at once." 50000)

(defn left-to-window
  "The filters themselves, {:hidden :found}, when they leave that much."
  [hidden found counts]
  (when (and (graphs/filtered? hidden found)
             (not-any? (comp #{:only} :does) found)
             (< much (transduce (map val) + 0 (remove (comp (set hidden) key) counts))))
    {:hidden hidden :found (filterv (comp #{:hide} :does) found)}))

(defn- drawn-from [[_ id]]
  [(rf/subscribe [:nodes/marked]) (rf/subscribe [:graph/drawn])
   (rf/subscribe [:graph/hidden-kinds id]) (rf/subscribe [:rules/found id])])

(rf/reg-sub
 :scene ; what one graph view draws, or :all there is
 drawn-from
 (fn [[nodes edges :as from] _] (or (narrowed from) {:nodes nodes :edges edges})))

(rf/reg-sub
 :scene/part ; the same, but only says so when that is the :whole graph, which windows have once,
             ; or gives what to :narrow that by, when much of it is left
 (fn [query] (conj (drawn-from query) (rf/subscribe [:kind-counts])))
 (fn [[nodes edges hidden found counts] _]
   (if-let [by (left-to-window hidden found counts)]
     {:narrow by}
     (or (narrowed [nodes edges hidden found]) :whole))))

(defn links
  "Of one resource, those you made first."
  [db {:keys [nodes]} id]
  (when-let [e (d/entid db [:resource/id id])]
    (->> (for [[attr out?] [[:edge/from true] [:edge/to false]]
               datom (d/datoms db :avet attr e)
               :let [{:keys [from to rel origin]} (index/edge-of db (:e datom))
                     other (nodes (if out? to from))]
               ;; one to itself is only shown on its way out
               :when (and other (or out? (not= from to)))]
           {:out? out? :rel rel :origin origin :other other})
         (sort-by (juxt (comp #(if (= :user %) 0 1) :origin) (comp not :out?) :rel
                        (comp :label :other))))))

(rf/reg-sub-raw :resource/links (fn [_ [_ id]] (reaction (let [db @session/graph] (links db (index/of db) id)))))

(defn link-groups
  "By relation and direction, in the order of `links`. Only the first of each group
  are sent along, so that one with thousands cannot crowd out the others."
  [links]
  (let [k      (juxt :out? :rel)
        groups (group-by k links)]
    (vec (for [[out? rel :as g] (distinct (map k links)) :let [members (groups g)]]
           {:out? out? :rel rel :total (count members) :top (vec (take 60 members))}))))

(defn- brief
  "An event without the observation itself, which can be large and is not shown."
  [event]
  (update event :event/data dissoc :attrs :edges))

(defn history
  "The last events about `id` up to event `n`, newest first."
  [log n id]
  (mapv #(brief (log/event-at log %)) (log/mentions log id n 30)))

(rf/reg-sub
 :resource/history
 :<- [:log] :<- [:cursor]
 (fn [[log cursor] [_ id]] (history (session/the-log) (or cursor (:latest log 0)) id)))

;; --- panels ------------------------------------------------------------------

(rf/reg-sub
 :search/results
 :<- [:matches]
 (fn [matches _]
   (when matches
     {:total (count matches)
      :top (vec (take 40 (sort-by :label (vals matches))))})))

(rf/reg-sub
 :problems/shown
 :<- [:problems]
 (fn [problems _]
   (update-vals problems #(select-keys % [:id :label :project :severity :cause]))))

(rf/reg-sub
 :problems/groups
 :<- [:problems/by-cause] :<- [:problems/by-folder] :<- [:problems/by-project] :<- [:growing]
 (fn [[causes folders projects growing] _]
   {:part? (some? growing) :cause (vec causes) :folder (vec folders) :project (vec projects)}))

(rf/reg-sub
 :timeline
 :<- [:log] :<- [:cursor] :<- [:earliest] :<- [:growing]
 (fn [[log cursor earliest growing] _]
   (let [total (:latest log 0)
         shown (or cursor total)]
     {:growing growing
      :start (max 1 earliest)
      :total total
      :shown shown
      :past? (some? cursor)
      :event (some-> (log/event-at (session/the-log) shown) brief)})))

(rf/reg-sub :inspectors/all (fn [db _] (:inspectors db)))

(rf/reg-sub
 :inspectors ; which there are, and the views that each can take from
 :<- [:inspectors/all] :<- [:graphs] :<- [:held]
 (fn [[all graphs held] _]
   (let [sources (inspectors/sources graphs)]
     {:sources sources
      :all     (mapv (fn [{:keys [id] :as inspector}]
                       {:id    id
                        :held? (contains? held id)
                        :from  (into #{} (comp (map first) (filter #(inspectors/takes? inspector %))) sources)})
                     all)})))

(rf/reg-sub
 :showing ; the id of what an inspector shows, or the :reader, which goes by what is selected
 :<- [:selected] :<- [:shown]
 (fn [[selected shown] [_ who]] (if (= :reader who) selected (get shown who))))

(rf/reg-sub
 :editing ; {resource-id who}, of all that show it the one that may have it in an editor
 :<- [:selected] :<- [:shown] :<- [:detached] :<- [:documents]
 (fn [[selected shown detached {:keys [trail at editing?]}] _]
   (cond-> (into {} (map (fn [[who id]] [id who])) (sort-by (comp - key) shown))
     (and selected (contains? detached :reader)) (assoc selected :reader)
     editing? (assoc (:id (get trail at)) :documents))))

(rf/reg-sub
 :inspection ; what a resource is right now, with what you typed in it so far
 :<- [:inspections] :<- [:drafts]
 (fn [[inspections drafts] [_ id]]
   (when-let [found (get inspections id)] (assoc found :draft (get drafts id)))))

;; One view, so that picking another resource swaps all of it at once.
(rf/reg-sub-raw
 :inspector ; by number, or the :reader
 (fn [_ [_ who]]
   (reaction
    (when-let [id @(rf/subscribe [:showing who])]
      (let [links   @(rf/subscribe [:resource/links id])
            problem (get @(rf/subscribe [:problems]) id)
            nodes   @(rf/subscribe [:nodes-by-id])]
        {:id         id
         :live?      @(rf/subscribe [:live?])
         :editor     (get @(rf/subscribe [:editing]) id)
         :entity     @(rf/subscribe [:resource/entity id])
         :problem    (when problem
                       {:severity (:severity problem)
                        :cause    (:cause problem)
                        :circle   (vec (sort (keep (comp :label nodes)
                                                   (disj (:circle problem #{}) id))))})
         :links      (link-groups links)
         :history    @(rf/subscribe [:resource/history id])})))))
