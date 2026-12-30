(ns akashi.main.session
  "What all windows share. app-db holds the log and what you are looking at: the
  moment on the timeline, the selection, the filters. The graph itself lives in
  DataScript and is only ever written by projecting events.
  The effects that need Electron or i3, :command/execute, :resource/look-up,
  :window/open, :window/close, :window/look, :desktop/send, :desktop/rename, :desktop/gather and
  :emacs/act, :activity/record and :activity/forget, are registered in core, and :query/retry in views."
  (:require [akashi.desktop :as desktop]
            [akashi.emacs :as emacs]
            [akashi.graphs :as graphs]
            [akashi.projection :as projection]
            [clojure.string :as str]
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
    :filter/search :problems/focus
    :graph/add :graph/close :graph/rename :graph/toggle-kind :graph/hide :graph/reach
    :rule/add :rule/change :rule/remove
    :panel/detach
    :workspaces/add :workspaces/save :workspaces/rename :workspaces/forget
    :workspaces/open :workspaces/close
    :desktop/show :window/look :window/focus :window/move :window/layout :window/float
    :emacs/go :emacs/show :emacs/split :emacs/unsplit
    :activity/record})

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
   :graphs       [(graphs/blank 1)] ; the graph views, see graphs.cljc
   :subviews     {}      ; {id graph view}, those on the map of workspaces that were changed
   :workspaces   []      ; those remembered, see desktop.cljc
   :desktop      nil     ; the workspaces i3 shows right now, nil without i3
   :emacs        nil     ; {:all frames :buffers [...] :version}, see emacs.cljc, nil when it isn't running
   :recording    {:on? false} ; whether what you do is recorded, kept for the next time
   :activity     (sorted-map) ; {n entry}, the last ones, see activity.cljc
   :usage        nil     ; what is used of Spacemacs, as activity/report has it
   :look         nil     ; {:window id :commands {process-id text}} of the window zoomed in on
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

;; The main window always keeps one graph.
(defn- docked-graphs [{:keys [graphs detached]}]
  (into #{} (comp (map (comp graphs/panel :id)) (remove detached)) graphs))

(defn- spare-graph? [db panel]
  (let [docked (docked-graphs db)] (and (docked panel) (< 1 (count docked)))))

(rf/reg-event-fx
 :panel/detach
 (fn [{:keys [db]} [_ panel]]
   (when (or (#{:sidebar :inspector :timeline :reader :desktop :emacs :activity} panel) (spare-graph? db panel))
     {:db (update db :detached conj panel) :window/open panel
      :fx [[:dispatch [:panel/moved panel]]]})))

(defn- forget-views [subviews gone?] (into {} (remove (comp gone? key)) subviews))
(defn- of-emacs? [id] (boolean (re-find #"^(frame:|pane:|buffer:|con:Frame )" id)))
(defn- container?
  "In the past these go by where they are, so at another time it may be a different one."
  [id]
  (str/starts-with? id "con:"))

(rf/reg-event-fx
 :panel/attach
 (fn [{:keys [db]} [_ panel]]
   {:db (-> db
            (update :detached disj panel)
            ;; filters set on a map are for as long as that is open
            (cond-> (#{:desktop :emacs} panel)
              (update :subviews forget-views #(= (= :emacs panel) (of-emacs? %)))))
    :fx [[:dispatch [:panel/moved panel]]]}))

(rf/reg-event-fx
 :panel/moved ; the text editor goes along with the reader, with what you typed so far
 (fn [{:keys [db]} [_ panel]]
   (when (and (= :reader panel) (:selected db) (nil? (:cursor db)))
     {:dispatch [:resource/inspect (:selected db)]})))

(rf/reg-event-db ; the same answer again must not wake every view
 :desktop/seen
 (fn [db [_ live]] (if (= live (:desktop db)) db (assoc db :desktop live))))

(rf/reg-event-db
 :emacs/seen
 (fn [db [_ live]] (if (= live (:emacs db)) db (assoc db :emacs live))))

;; --- workspaces --------------------------------------------------------------

(defn- complain [db text] {:db (assoc db :toast {:error? true :text text})})

(defn- unusable
  "Why a new or renamed workspace can't be called `text`, or nil."
  [{:keys [workspaces desktop]} text]
  (or (desktop/problem text)
      (when (or (desktop/by-name workspaces text) (desktop/by-name desktop text))
        (str "There is a workspace “" text "” already"))))

(rf/reg-event-fx
 :workspaces/add ; without i3 there is nothing to fill it from later, so it starts full
 (fn [{:keys [db]} [_ text]]
   (if-let [problem (unusable db text)]
     (complain db problem)
     {:db (update db :workspaces desktop/put
                  (desktop/of-panels text (when-not (:desktop db) (:detached db))))})))

(rf/reg-event-fx
 :workspaces/save ; as it is now
 (fn [{:keys [db]} [_ text]]
   (let [live (desktop/by-name (:desktop db) text)]
     (cond
       (desktop/problem text) (complain db (desktop/problem text))
       live                   {:db (update db :workspaces desktop/put (desktop/remember live))}
       (nil? (:desktop db))   {:db (update db :workspaces desktop/put
                                           (desktop/of-panels text (:detached db)))}))))

(rf/reg-event-fx
 :workspaces/rename
 (fn [{:keys [db]} [_ from to]]
   (cond
     (= from to)      nil
     (unusable db to) (complain db (unusable db to))
     :else
     (if (desktop/by-name (:desktop db) from)
       {:desktop/rename {:from from :to to :on-success [:workspaces/renamed from to]}}
       {:dispatch [:workspaces/renamed from to]}))))

(rf/reg-event-db
 :workspaces/renamed ; only once i3 agreed, or the two would no longer be the same one
 (fn [db [_ from to]]
   (cond-> db
     (not (desktop/by-name (:workspaces db) to))
     (update :workspaces (partial mapv #(cond-> % (= from (:name %)) (assoc :name to)))))))

(rf/reg-event-db
 :workspaces/forget ; its windows stay as they are
 (fn [db [_ text]] (update db :workspaces (partial filterv #(not= text (:name %))))))

(rf/reg-event-fx
 :workspaces/open
 (fn [{:keys [db]} [_ text]]
   (when-let [workspace (desktop/by-name (:workspaces db) text)]
     {:fx (conj (mapv (fn [panel] [:dispatch [:panel/detach panel]])
                      (sort (remove (conj (:detached db) :main) (desktop/panels workspace))))
                [:dispatch [:workspaces/gather text]])})))

(rf/reg-event-fx
 :workspaces/gather ; once its panels are open, except one that can't be
 (fn [{:keys [db]} [_ text]]
   (when (:desktop db)
     (when-let [workspace (desktop/by-name (:workspaces db) text)]
       {:desktop/gather {:workspace workspace
                         :others    (filterv #(not= text (:name %)) (:workspaces db))
                         :panels    (filterv (conj (:detached db) :main) (desktop/panels workspace))}}))))

(rf/reg-event-fx
 :workspaces/close ; puts its panels back; other programs are left alone
 (fn [{:keys [db]} [_ text]]
   {:window/close (filterv (:detached db)
                           (desktop/panels (or (desktop/by-name (:desktop db) text)
                                               (desktop/by-name (:workspaces db) text))))}))

(rf/reg-event-fx
 :desktop/show
 (fn [{:keys [db]} [_ text]]
   (when (desktop/by-name (:desktop db) text) {:desktop/send [(desktop/show text)]})))

(rf/reg-event-fx
 :window/look ; at what runs in it right now
 (fn [{:keys [db]} [_ id processes]]
   (when (nil? (:cursor db))
     {:window/look {:ids (take 100 processes) :on-result [:window/looked id]}})))

(rf/reg-event-db
 :window/looked
 (fn [db [_ id commands]] (assoc db :look {:window id :commands commands})))

(defn- reg-window!
  "An event about one window: [event window-id & args]. `f` gives i3 commands."
  [event f]
  (rf/reg-event-fx
   event
   (fn [{:keys [db]} [_ id & args]]
     (if-let [w (desktop/find-window (:desktop db) id)]
       (when-let [commands (seq (apply f w args))] {:desktop/send commands})
       (complain db "That window is no longer open")))))

(reg-window! :window/focus (fn [{:keys [con]}] [(desktop/on con "focus")]))
(reg-window! :window/float (fn [{:keys [con]}] [(desktop/on con "floating toggle")]))
(reg-window! :window/move
             (fn [{:keys [con]} to] (when-not (desktop/problem to) [(desktop/move con to)])))
(reg-window! :window/layout ; of it and those it shares a container with
             (fn [{:keys [con]} layout]
               (when-let [word ({"splith" "splith" "splitv" "splitv" "tabbed" "tabbed" "stacked" "stacking"} layout)]
                 [(desktop/on con "layout" word)])))

;; --- Emacs -------------------------------------------------------------------

(defn- reg-pane!
  "An event about a window in Emacs: [event pane-id & args]. `f` gives what to have Emacs do."
  [event f]
  (rf/reg-event-fx
   event
   (fn [{:keys [db]} [_ id & args]]
     (if-let [pane (emacs/find-pane (:emacs db) id)]
       (when-let [act (apply f pane args)] {:emacs/act act})
       (complain db "That is no longer open in Emacs")))))

(reg-pane! :emacs/go (fn [{:keys [window]}] ["go" nil window]))
(reg-pane! :emacs/unsplit (fn [{:keys [window]}] ["unsplit" nil window]))
(reg-pane! :emacs/split (fn [{:keys [window]} side]
                          (when-let [act ({:right "right" :below "below"} side)] [act nil window])))

(rf/reg-event-fx
 :emacs/show ; a buffer, in the window `pane`, or else in the one Emacs used last
 (fn [{:keys [db]} [_ id pane]]
   (let [buffer (emacs/find-buffer (:emacs db) id)
         window (when pane (emacs/find-pane (:emacs db) pane))]
     (if (and buffer (or window (nil? pane)))
       {:emacs/act ["show" (:name buffer) (:window window)]}
       (complain db "That is no longer open in Emacs")))))

;; --- activity ----------------------------------------------------------------

(rf/reg-event-fx
 :activity/record
 (fn [{:keys [db]} [_ on?]]
   (when (boolean? on?)
     {:db (assoc-in db [:recording :on?] on?) :activity/record on?})))

(def ^:private shown-ms "Older ones are only in the files." 330000)

(rf/reg-event-db
 :activity/seen
 (fn [db [_ entries status]]
   (let [now  (reduce max 0 (map :at entries))
         ours (into (or (:activity db) (sorted-map)) (map (juxt :n identity)) entries)
         ;; in order, so what is too old or too much is at the start
         old  (into [] (comp (take-while (fn [[i [_ e]]] (or (< i (- (count ours) 1500)) (< (:at e) (- now shown-ms)))))
                             (map (comp first second)))
                    (map-indexed vector ours))]
     (assoc db :activity (reduce dissoc ours old) :recording (merge (:recording db) status)))))

(rf/reg-event-db
 :activity/forgotten
 (fn [db _] (update db :activity #(into (sorted-map) (remove (comp #{:keys} :source val)) %))))

(rf/reg-event-db :usage/seen (fn [db [_ usage]] (if (= usage (:usage db)) db (assoc db :usage usage))))

;; --- time travel -------------------------------------------------------------

(rf/reg-event-fx
 :timeline/seek
 (fn [{:keys [db]} [_ n]]
   (when (and (not= n (:cursor db)) (>= n (projection/earliest (:events db))))
     {:db             (-> db (assoc :cursor n :linking nil) (update :subviews forget-views container?))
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
   {:db (-> db (assoc :cursor nil) (update :subviews forget-views container?)) :graph/show [(:events db) (count (:events db))]}))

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

;; --- graph views -------------------------------------------------------------

(rf/reg-event-db :saved/restore (fn [db [_ k value]] (assoc db k value)))
(rf/reg-event-db :graph/add (fn [db [_ from]] (update db :graphs graphs/add from)))

(rf/reg-event-db
 :graph/close
 (fn [db [_ id]]
   (cond-> db
     (spare-graph? db (graphs/panel id))
     (-> (update :graphs (partial filterv #(not= id (:id %))))
         (update :workspaces (partial mapv #(desktop/without-panel % (graphs/panel id))))))))

(defn- change-graph
  "A graph view has a number, or the id of what it is about on the map of workspaces."
  [db id f & args]
  (if (string? id)
    (update-in db [:subviews id] #(apply f (or % (graphs/about id)) args))
    (update db :graphs #(apply graphs/change % id f args))))

(defn- reg-change!
  "An event about one graph view: [event graph-id & args]."
  [event f]
  (rf/reg-event-db event (fn [db [_ id & args]] (apply change-graph db id f args))))

(reg-change! :graph/rename (fn [graph text] (assoc graph :name text)))
(reg-change! :graph/hide (fn [graph kinds] (assoc graph :hidden-kinds (set kinds))))
(reg-change! :graph/toggle-kind
             (fn [graph kind]
               (update graph :hidden-kinds #(if (% kind) (disj % kind) (conj % kind)))))

(reg-change! :graph/reach ; for one about windows
             (fn [graph n] (cond-> graph
                             (contains? graph :reach) (assoc :reach (some #{n} graphs/reaches)))))

(reg-change! :rule/add graphs/add-rule)
(reg-change! :rule/remove
             (fn [graph rule] (update graph :rules (partial filterv #(not= rule (:id %))))))

(rf/reg-event-fx
 :rule/change ; turning one on is asking to try it, even if it took too long before
 (fn [{:keys [db]} [_ id rule changes]]
   (let [changes (select-keys changes [:does :query :color :on?])
         db      (change-graph db id update :rules graphs/change rule merge changes)
         graph   (if (string? id) (get-in db [:subviews id]) (graphs/by-id (:graphs db) id))]
     (cond-> {:db db}
       (:on? changes)
       (assoc :query/retry (:query (graphs/by-id (:rules graph) rule)))))))

;; --- shared by all graph views -----------------------------------------------

(rf/reg-event-db :filter/search (fn [db [_ text]] (assoc db :search text)))

(rf/reg-event-db
 :problems/focus ; picking the same group again lets go of it
 (fn [db [_ focus]]
   (assoc db :focus (when (not= focus (:focus db)) focus) :search "" :selected nil)))
