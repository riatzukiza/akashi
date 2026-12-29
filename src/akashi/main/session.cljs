(ns akashi.main.session
  "What all windows share. app-db holds the log and what you are looking at: the
  moment on the timeline, the selection, the filters. The graph itself lives in
  DataScript and is only ever written by projecting events.
  The effects that need Electron, :command/execute, :resource/look-up and
  :window/open, are registered in core."
  (:require [akashi.projection :as projection]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-posh.core :as rp]
            [reagent.core :as r]))

(defonce conn (d/create-conn projection/schema))

(defonce ^{:doc "The graph as a value, for views that read all of it."} graph
  (let [graph (r/atom @conn)]
    (d/listen! conn ::graph #(reset! graph (:db-after %)))
    graph))

;; Internal events carry results, so a window must not be able to make them up.
(def from-windows
  "The events a window may dispatch."
  #{:timeline/seek :timeline/seek-event :timeline/live
    :resource/select :resource/inspect :draft/keep :link/start :link/cancel :command/run
    :toast/error :toast/dismiss
    :filter/toggle-kind :filter/hide :filter/search :problems/focus
    :panel/detach})

(def ^:private stride 1000)

(defonce ^:private checkpoints
  ;; [position graph] every `stride` events. Graphs share what they have in common.
  (atom [[0 projection/empty-db]]))

(defn- graph-at
  "The graph as of the first `n` events. Replaying a whole log takes seconds, in which
  no window would respond, so this goes on from the nearest checkpoint."
  [events n]
  (loop [[at graph] (last (take-while #(<= (first %) n) @checkpoints))]
    (let [to   (min n (+ at stride))
          next (projection/replay graph (subvec events at to))]
      (if (< to (+ at stride))
        next
        (do (when (> to (first (peek @checkpoints))) (swap! checkpoints conj [to next]))
            (recur [to next]))))))

(rf/reg-fx :graph/show (fn [[events n]] (d/reset-conn! conn (graph-at events n))))
(rf/reg-fx :graph/forget (fn [_] (reset! checkpoints [[0 projection/empty-db]])))

(defn load!
  "Reads in the log a slice at a time, so that windows respond meanwhile. Resolves once
  all that `current-events` returns by then is in."
  [current-events]
  (rf/dispatch-sync [:session/start])
  (js/Promise.
   (fn [resolve reject]
     (letfn [(step [n]
               (try
                 (let [events (current-events)]
                   (if (< n (count events))
                     (let [to (min (count events) (+ n stride))]
                       (graph-at events to)
                       (js/setTimeout step 0 to))
                     (do (rf/dispatch-sync [:session/loaded events])
                         (resolve))))
                 (catch :default e (reject e))))]
       (step 0)))))

(def initial-db
  {:events       nil     ; the whole log, in order, once it is loaded
   :cursor       nil     ; nil = live, n = the graph as of the first n events
   :status       {}
   :selected     nil
   :inspection   nil
   :drafts       {}      ; {id {:text :version}} of files edited but not saved
   :linking      nil     ; {:from id :rel text} while picking a target
   :hidden-kinds #{}
   :search       ""
   :focus        nil     ; [:cause | :project title] picked in the problems list
   :toast        nil
   :detached     #{}})   ; panels in a window of their own

(rf/reg-event-fx :session/start (fn [_ _] {:db initial-db :fx [[:graph/forget] [:graph/show [[] 0]]]}))

(rf/reg-event-fx
 :session/loaded
 (fn [{:keys [db]} [_ events]]
   {:db (assoc db :events events) :graph/show [events (count events)]}))

(rp/reg-event-fx
 :events/recorded
 (fn [{:keys [db]} [_ events]]
   (cond-> {:db (update db :events into events)}
     ;; while looking at the past the log grows but the graph stands still
     (nil? (:cursor db)) (assoc :transact (projection/tx events)))))

;; --- adapters ----------------------------------------------------------------

(rf/reg-event-db :status/set (fn [db [_ k v]] (assoc-in db [:status k] v)))

(rf/reg-event-db
 :status/keep-roots ; forgets folders that are no longer watched
 (fn [db [_ roots]]
   (update db :status #(into {} (remove (fn [[k]] (and (vector? k) (not (roots (second k)))))) %))))

;; --- windows -----------------------------------------------------------------

(rf/reg-event-fx
 :panel/detach
 (fn [{:keys [db]} [_ panel]]
   (when (#{:sidebar :inspector :timeline :reader} panel)
     {:db (update db :detached conj panel) :window/open panel
      :fx [[:dispatch [:panel/moved panel]]]})))

(rf/reg-event-fx
 :panel/attach
 (fn [{:keys [db]} [_ panel]]
   {:db (update db :detached disj panel) :fx [[:dispatch [:panel/moved panel]]]}))

(rf/reg-event-fx
 :panel/moved ; the text editor goes along with the reader, with what you typed so far
 (fn [{:keys [db]} [_ panel]]
   (when (and (= :reader panel) (:selected db) (nil? (:cursor db)))
     {:dispatch [:resource/inspect (:selected db)]})))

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
     {:graph/show [(:events db) n]})))

(rf/reg-event-fx
 :timeline/live
 (fn [{:keys [db]} _]
   {:db (assoc db :cursor nil) :graph/show [(:events db) (count (:events db))]}))

(rf/reg-event-fx
 :graph/replay ; from the start, for when the projection itself changed
 (fn [{:keys [db]} _]
   (let [{:keys [events cursor]} db]
     {:fx [[:graph/forget] [:graph/show [(or events []) (or cursor (count events))]]]})))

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
 (fn [_ [_ id]] {:resource/look-up {:id id :on-result [:resource/inspected id]}}))

(rf/reg-event-db
 :resource/inspected
 (fn [db [_ id result]]
   (cond-> db
     (= id (:selected db))
     (assoc :inspection (assoc result :id id :draft (get-in db [:drafts id]))))))

(rf/reg-event-db
 :draft/keep
 (fn [db [_ id draft]]
   (if draft (assoc-in db [:drafts id] draft) (update db :drafts dissoc id))))

(rf/reg-event-db :link/start (fn [db [_ from rel]] (assoc db :linking {:from from :rel rel})))
(rf/reg-event-db :link/cancel (fn [db _] (assoc db :linking nil)))

;; --- commands ----------------------------------------------------------------

(rf/reg-event-fx
 :command/run
 (fn [{:keys [db]} [_ command]]
   {:db (assoc db :toast nil) ; an old error says nothing about this attempt
    :command/execute {:command command :on-result [:command/done command]}}))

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
