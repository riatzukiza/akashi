(ns akashi.renderer.events
  "app-db holds the received log and UI state. The graph itself lives in
  DataScript and is only ever written by projecting events."
  (:require [akashi.projection :as projection]
            [akashi.renderer.ipc]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-posh.core :as rp]))

(defonce conn (d/create-conn projection/schema))

(rf/reg-fx :graph/rebuild
           (fn [events]
             (d/reset-conn! conn (projection/replay projection/empty-db events))))

(def initial-db
  {:events       []      ; the whole log, in order
   :loaded?      false
   :early        []      ; events that arrived before the log did
   :cursor       nil     ; nil = live, n = the graph as of the first n events
   :status       {}
   :selected     nil
   :inspection   nil
   :linking      nil     ; {:from id :rel text} while picking a target
   :hidden-kinds #{}
   :search       ""
   :focus        nil     ; [:cause | :project title] picked in the problems list
   :toast        nil})

(rf/reg-event-fx
 :app/init
 (fn [_ _] {:db initial-db :ipc/load [:log/loaded]}))

(rf/reg-event-fx
 :log/loaded
 (fn [{:keys [db]} [_ {:keys [events status error]}]]
   (if error
     {:db (assoc db :toast {:error? true :text error})}
     (let [last-seq (:event/seq (peek events) 0)
           all      (into events (filter #(> (:event/seq %) last-seq)) (:early db))]
       {:db            (assoc db :events all :loaded? true :early [] :status status)
        :graph/rebuild all}))))

(rp/reg-event-fx
 :events/received
 (fn [{:keys [db]} [_ events]]
   (cond
     (not (:loaded? db)) {:db (update db :early into events)}
     ;; while looking at the past the log grows but the graph stands still
     (:cursor db)        {:db (update db :events into events)}
     :else               {:db       (update db :events into events)
                          :transact (projection/tx events)})))

(rf/reg-event-db :status/received (fn [db [_ status]] (assoc db :status status)))

;; --- time travel -------------------------------------------------------------

(rf/reg-event-fx
 :timeline/seek
 (fn [{:keys [db]} [_ n]]
   (when (and (not= n (:cursor db)) (>= n (projection/earliest (:events db))))
     {:db             (assoc db :cursor n :linking nil)
      ;; dragging fires far faster than a long log can be replayed
      :dispatch-later {:ms 60 :dispatch [:timeline/settle n]}})))

(rf/reg-event-fx
 :timeline/seek-event ; by seq, which is not a position once the log was trimmed
 (fn [{:keys [db]} [_ n]]
   (let [events (:events db)]
     {:dispatch [:timeline/seek (max (projection/earliest events)
                                     (projection/position events n))]})))

(rf/reg-event-fx
 :timeline/settle
 (fn [{:keys [db]} [_ n]]
   (when (= n (:cursor db))
     {:graph/rebuild (subvec (:events db) 0 n)})))

(rf/reg-event-fx
 :timeline/live
 (fn [{:keys [db]} _]
   {:db (assoc db :cursor nil) :graph/rebuild (:events db)}))

(rf/reg-event-fx
 :graph/replay
 (fn [{:keys [db]} _]
   (let [{:keys [events cursor]} db]
     {:graph/rebuild (if cursor (subvec events 0 cursor) events)})))

;; --- selection ---------------------------------------------------------------

(rf/reg-event-fx
 :resource/select
 (fn [{:keys [db]} [_ id]]
   (let [{:keys [from rel]} (:linking db)]
     (if (and from id (not= from id))
       {:db (assoc db :linking nil)
        :fx [[:dispatch [:command/run {:command/type :knowledge/relate
                                       :from from :rel rel :to id}]]]}
       (cond-> {:db (cond-> (assoc db :selected id :inspection nil :linking nil)
                      (nil? id) (assoc :focus nil))}
         (and id (nil? (:cursor db))) (assoc :dispatch [:resource/inspect id]))))))

(rf/reg-event-fx
 :resource/inspect
 (fn [_ [_ id]] {:ipc/inspect {:id id :on-result [:resource/inspected id]}}))

(rf/reg-event-db
 :resource/inspected
 (fn [db [_ id result]]
   (cond-> db (= id (:selected db)) (assoc :inspection result))))

(rf/reg-event-db :link/start (fn [db [_ from rel]] (assoc db :linking {:from from :rel rel})))
(rf/reg-event-db :link/cancel (fn [db _] (assoc db :linking nil)))

;; --- commands ----------------------------------------------------------------

(rf/reg-event-fx
 :command/run
 (fn [{:keys [db]} [_ command]]
   {:db          (assoc db :toast nil) ; an old error says nothing about this attempt
    :ipc/command {:command command :on-result [:command/done command]}}))

(rf/reg-event-fx
 :command/done
 (fn [{:keys [db]} [_ command {:keys [error ok]}]]
   (let [id (:selected db)]
     (cond
       error {:db (assoc db :toast {:error? true :text error})}
       ;; e.g. a new commit changes what the open repo's inspector should say
       (and ok id (= id (:resource/id command))) {:dispatch [:resource/inspect id]}))))

(rf/reg-event-db :toast/error (fn [db [_ text]] (assoc db :toast {:error? true :text text})))
(rf/reg-event-db :toast/dismiss (fn [db _] (assoc db :toast nil)))

;; --- filters -----------------------------------------------------------------

(rf/reg-event-db
 :filter/toggle-kind
 (fn [db [_ kind]]
   (update db :hidden-kinds #(if (% kind) (disj % kind) (conj % kind)))))

(rf/reg-event-db :filter/hide (fn [db [_ kinds]] (assoc db :hidden-kinds (set kinds))))

(rf/reg-event-db :filter/search (fn [db [_ text]] (assoc db :search text)))

(rf/reg-event-db
 :problems/focus ; picking the same group again lets go of it
 (fn [db [_ focus]]
   (assoc db :focus (when (not= focus (:focus db)) focus) :search "" :selected nil)))
