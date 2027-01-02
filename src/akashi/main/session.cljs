(ns akashi.main.session
  "What all windows share. app-db holds what you are looking at: the moment on the timeline,
  the selection, the filters. The log stays on disk, and app-db says how far it goes. The graph itself lives in
  DataScript and is only ever written by projecting events.
  The effects that need Electron or i3, :command/execute, :resource/look-up,
  :window/open, :window/close, :window/look, :document/land, :document/fetch, :document/scan, :desktop/send, :desktop/rename, :desktop/gather, :walk/open and
  :emacs/act, :activity/record and :activity/forget, are registered in core, and :query/retry in views."
  (:require [akashi.desktop :as desktop]
            [akashi.emacs :as emacs]
            [akashi.graphs :as graphs]
            [akashi.inspectors :as inspectors]
            [akashi.log :as log]
            [akashi.main.index :as index]
            [akashi.projection :as projection]
            [akashi.walk :as walk]
            [clojure.string :as str]
            [datascript.core :as d]
            [re-frame.core :as rf]
            [re-frame.db :as db]
            [reagent.core :as r]))

(defonce ^{:doc "The graph as a value of DataScript, as of the moment shown."} graph (r/atom projection/empty-db))

(defonce ^{:private true :doc "A function that gives the log, see akashi.log."} source (atom (constantly (log/in-memory []))))

(defn the-log [] (@source))

(defonce ^:private listeners (atom {}))

(defn on-change!
  "`f` gets the report of each transaction, before views see the graph after it. Not when
  another moment is shown instead."
  [k f]
  (swap! listeners assoc k f))

(defn transact! [tx]
  (let [report (d/with @graph tx)]
    (doseq [f (vals @listeners)] (f report))
    (reset! graph (:db-after report))
    report))

(defn- show!
  "Another graph, with its index if that is at hand."
  ([db] (show! db nil))
  ([db index] (index/adopt! db index) (reset! graph db)))

;; Internal events carry results, so a window must not be able to make them up.
(def from-windows
  "The events a window may dispatch."
  #{:timeline/seek :timeline/seek-event :timeline/live
    :resource/select :resource/inspect :draft/keep :link/start :link/cancel :command/run
    :toast/error :toast/dismiss
    :filter/search :problems/focus
    :graph/add :graph/close :graph/rename :graph/toggle-kind :graph/hide :graph/reach :graph/layout
    :rule/add :rule/change :rule/remove
    :inspector/add :inspector/tie :inspector/hold :inspector/remove
    :panel/detach
    :workspaces/add :workspaces/save :workspaces/rename :workspaces/forget
    :workspaces/open :workspaces/close
    :desktop/show :window/look :window/focus :window/move :window/layout :window/float
    :emacs/go :emacs/show :emacs/split :emacs/unsplit
    :discord/show :discord/go :discord/choose
    :document/open :document/choose :document/step :document/edit
    :session/follow
    :walk/answer :walk/end :walk/go
    :activity/record})

(def ^:private stride 1000)
(def near "From this many events on, building the graph anew is quicker than going on from another." 4000)

(defonce ^:private checkpoints
  ;; [n graph] every `stride` events, made once you look at the past. They share what
  ;; they have in common, but nothing with a graph that was built at once.
  (atom [[0 projection/empty-db]]))

(defonce ^:private kept (atom {})) ; {:live :built [n graph index]}: where you left the present, and the last one built, without index

(defn- checkpoint! [n graph]
  (when (= n (+ stride (first (peek @checkpoints)))) (swap! checkpoints conj [n graph])))

(defn- nearest
  "The last of the graphs there are from before or at `n`."
  [n]
  (let [points @checkpoints
        point  (nth points (min (quot n stride) (dec (count points))))]
    (apply max-key first point (filter #(<= (first %) n) (vals @kept)))))

(defn- graph-at
  "The graph as of event `n`. Replaying a whole log takes a minute, in which no window would
  respond, so this goes on from one nearby, or builds it at once."
  [n]
  (let [[at graph] (nearest n)]
    (if (< (- n at) near)
      (projection/replay graph (log/between (the-log) at n))
      (let [graph (projection/graph (log/upto (the-log) n))]
        (swap! kept assoc :built [n graph])
        graph))))

(defonce ^:private filling (atom nil)) ; what says which run is the current one

(defn- fill!
  "Makes the checkpoints that are missing, in the background: a few events at a time, and
  most of the time nothing."
  []
  (when-not @filling
    (let [run (reset! filling #js {})]
      (letfn [(step [at graph]
                (when (identical? run @filling)
                  (if (< (- (log/latest (the-log)) (first (peek @checkpoints))) stride)
                    (reset! filling nil)
                    (let [start (js/performance.now)
                          n     (min (+ at 25) (* stride (inc (quot at stride))))
                          graph (projection/replay graph (log/between (the-log) at n))]
                      (checkpoint! n graph)
                      (js/setTimeout step (* 3 (- (js/performance.now) start)) n graph)))))]
        (apply step (peek @checkpoints))))))

(defn stop-filling! "For when the log is about to be closed." [] (reset! filling nil))

(defn growing? "Whether what is shown is only a part of the graph, while all of it is made." [] (some? (:growing @db/app-db)))

(rf/reg-fx
 :graph/show ; as of an event, nil for the present
 (fn [n]
   (let [[at live index] (:live @kept)
         latest (log/latest (the-log))
         n      (or n latest)]
     (if (and live (= n latest) (<= 0 (- n at) near))
       ;; back to where it was kept, and on from there as if you had never left
       (do (show! live index)
           (when (< at n) (transact! (projection/tx (log/between (the-log) at n)))))
       (show! (graph-at n)))
     (when (< n latest) (fill!)))))

(rf/reg-fx :graph/keep (fn [_] (swap! kept assoc :live [(log/latest (the-log)) @graph (index/of @graph)]))) ; to come back to

(defn present
  "{:db :index :position} of the graph as it is now, also while another moment is shown: then
  it is as of when you left the present."
  []
  (if (nil? (:cursor @db/app-db))
    {:db @graph :index (index/of @graph) :position (log/latest (the-log))}
    (let [[n graph index] (:live @kept)]
      (if graph
        {:db graph :index (or index (index/build graph)) :position n}
        (throw (js/Error. "Akashi shows an earlier moment. Go back to now on its timeline first."))))))

(defn forget-earlier!
  "For when parts of earlier graphs are about to go from the disk. Only while you look at the
  present. The checkpoints never were on it."
  []
  (reset! kept {}))

(rf/reg-fx :graph/forget (fn [_]
                           (reset! filling nil)
                           (reset! kept {})
                           (reset! checkpoints [[0 projection/empty-db]])))

(defonce ^:private made-by (atom nil))

(defn outdated?
  "Development only. Whether the code that makes the graph was swapped since this was last asked."
  []
  (let [now [projection/project projection/graph]]
    (not= now (first (reset-vals! made-by now)))))

(defn load!
  "Shows the graph of the log that `open-log` returns, or a promise of it. Resolves once all in
  it by then is on the graph. `saved` may give the graph as of an earlier event, or a promise of
  it: {:position :db :index}, given the log, or :later when `complete!` will be called with
  that. Nothing is read before `ready`, a promise, has resolved."
  [open-log & [saved ready]]
  (reset! source (constantly (log/in-memory [])))
  (rf/dispatch-sync [:session/start])
  (outdated?)
  (let [later #(js/Promise. (fn [resolve] (js/setTimeout resolve 100)))] ; so that windows first get to show something
    (-> (js/Promise.resolve ready)
        (.then later)
        (.then (fn [] (open-log)))
        (.then (fn [log]
                 (reset! source (constantly log))
                 (when saved (saved log))))
        (.then (fn [{:keys [position db index] :as found}]
                 (let [log (the-log)]
                   (when (= :later found) (rf/dispatch-sync [:graph/grows {}]))
                   (when (and position (<= 0 (- (log/latest log) position) near))
                     (swap! kept assoc :live [position db index]))
                   (rf/dispatch-sync [:session/loaded (log/latest log) (log/earliest log)])))))))

(defn show-part!
  "A part of the graph, of this many things."
  [db n]
  (when (growing?)
    (show! db)
    (rf/dispatch [:graph/grows {:shown n}])))

(defn complete!
  "Shows all of the graph, which was made meanwhile up to the event `position`, in place of a
  part of it. First goes on from there with what has happened since, a little at a time, and
  calls `note!` with the report of each of those transactions. Resolves once it is shown."
  [{:keys [position db index]} note!]
  (js/Promise.
   (fn [resolve reject]
     (letfn [(on [[at db touched] to]
               (let [report (d/with db (projection/tx (log/between (the-log) at to)))]
                 (note! report)
                 [to (:db-after report) (index/touched touched (:db-after report) (:tx-data report))]))
             (step [[at :as so-far]]
               (try
                 (let [latest (log/latest (the-log))]
                   (if (< 100 (- latest at))
                     (js/setTimeout step 5 (on so-far (+ at 100)))
                     ;; nothing can come in between from here
                     (let [[_ db touched] (if (= at latest) so-far (on so-far latest))]
                       (show! db (index/refresh index db touched))
                       (rf/dispatch-sync [:graph/grown])
                       (resolve nil))))
                 (catch :default e (reject e))))]
       (step [position db index/untouched])))))

(def initial-db
  {:log          nil     ; {:latest :earliest} numbers of events, once it is open, see akashi.log
   :cursor       nil     ; nil = live, n = the graph as of event n
   :status       {}
   :selected     nil     ; what was clicked last, anywhere
   :inspectors   inspectors/initial ; which views each takes from, see inspectors.cljc
   :shown        {}      ; {inspector-id resource-id}
   :held         #{}     ; ids of the inspectors that keep what they show
   :inspections  {}      ; {id live detail} of what is selected or in an inspector
   :drafts       {}      ; {id {:text :version}} of files edited but not saved
   :following    nil     ; {:who id of an agent session or :all, :panels [{:id inspector :shows id :session?}]}, those used last at the end
   :walk         nil     ; what an agent shows you, see walk.cljc, with its :id, the :workspace and whether the agent :listens?
   :linking      nil     ; {:from id :rel text} while picking a target
   :graphs       [(graphs/blank 1)] ; the graph views, see graphs.cljc
   :subviews     {}      ; {id graph view}, those on the map of workspaces that were changed
   :workspaces   []      ; those remembered, see desktop.cljc
   :desktop      nil     ; the workspaces i3 shows right now, nil without i3
   :emacs        nil     ; {:all frames :buffers [...] :version}, see emacs.cljc, nil when it isn't running
   :discord      {:at nil :visit 0} ; id of the server, channel or message shown, nil for all
   :documents    {:trail [] :at -1 :visit 0} ; where you went in the view of documents, as {:id :part}, and which
                         ; of those it shows, how many times you went anywhere, :remote, what was fetched of one that is elsewhere, and :editing?
   :recording    {:on? false} ; whether what you do is recorded, kept for the next time
   :activity     (sorted-map) ; {n entry}, the last ones, see activity.cljc
   :usage        nil     ; what is used of Spacemacs, as activity/report has it
   :look         nil     ; {:window id :commands {process-id text}} of the window zoomed in on
   :search       ""
   :focus        nil     ; [:cause | :project title] picked in the problems list
   :growing      nil     ; {:what :done :of :shown} while there is only a part of the graph, see show-part!
   :toast        nil
   :detached     #{}})   ; panels in a window of their own

(rf/reg-event-fx :session/start (fn [_ _] {:db initial-db :fx [[:graph/forget] [:graph/show 0]]}))

(rf/reg-event-fx
 :session/loaded
 (fn [{:keys [db]} [_ latest earliest]]
   {:db (assoc db :log {:latest latest :earliest earliest}) :fx [(when-not (:growing db) [:graph/show nil])]}))

(rf/reg-event-db :graph/grows (fn [db [_ news]] (update db :growing merge news)))
(rf/reg-event-db :graph/grown (fn [db _] (assoc db :growing nil)))

(rf/reg-fx :transact transact!)

(rf/reg-event-fx
 :events/recorded
 (fn [{:keys [db]} [_ events]]
   (cond-> {:db (update db :log (fn [{:keys [earliest]}]
                                  (let [n (:event/seq (peek events))]
                                    {:latest n :earliest (max 1 (or earliest 0))})))}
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

(defn- inspector? [db panel]
  (let [id (inspectors/panel->id panel)] (boolean (some #(= id (:id %)) (:inspectors db)))))

(rf/reg-event-fx
 :panel/detach
 (fn [{:keys [db]} [_ panel]]
   (when (or (#{:sidebar :timeline :reader :desktop :emacs :documents :discord :activity :race :layout} panel)
             (inspector? db panel) (spare-graph? db panel))
     (cond-> {:db (update db :detached conj panel) :window/open panel}
       (= :documents panel) (assoc :document/scan true)))))

(defn- forget-views [subviews gone?] (into {} (remove (comp gone? key)) subviews))
(defn- of-emacs? [id] (boolean (re-find #"^(frame:|pane:|buffer:|con:Frame )" id)))
(defn- container?
  "In the past these go by where they are, so at another time it may be a different one."
  [id]
  (str/starts-with? id "con:"))

(declare lose-follower)

(rf/reg-event-db
 :panel/attach
 (fn [db [_ panel]]
   (-> db
       (lose-follower (inspectors/panel->id panel))
       (update :detached disj panel)
       (cond-> (= :documents panel) (assoc-in [:documents :editing?] false))
       ;; filters set on a map are for as long as that is open
       (cond-> (#{:desktop :emacs} panel)
         (update :subviews forget-views #(= (= :emacs panel) (of-emacs? %)))))))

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
   ;; there is no past yet to go to while the graph is only in part there
   (when (and (not (:growing db)) (not= n (:cursor db)) (<= (get-in db [:log :earliest] 0) n (get-in db [:log :latest] 0)))
     {:db             (-> db (assoc :cursor n :linking nil) (update :subviews forget-views container?))
      :fx             [(when (nil? (:cursor db)) [:graph/keep])]
      ;; dragging fires far faster than a long log can be replayed
      :dispatch-later {:ms 60 :dispatch [:timeline/settle n]}})))

(rf/reg-event-fx
 :timeline/seek-event ; one from before the start of the timeline is in its first moment
 (fn [{:keys [db]} [_ n]]
   {:dispatch [:timeline/seek (max (get-in db [:log :earliest] 0) n)]}))

(rf/reg-event-fx
 :timeline/settle
 (fn [{:keys [db]} [_ n]]
   (when (= n (:cursor db))
     {:graph/show n})))

(rf/reg-event-fx
 :timeline/live
 (fn [{:keys [db]} _]
   (when-not (:growing db)
     {:db (-> db (assoc :cursor nil) (update :subviews forget-views container?)) :fx [[:graph/show nil]]})))

(rf/reg-event-fx
 :graph/replay ; from the start, for when the projection itself changed
 (fn [{:keys [db]} _]
   (when-not (:growing db) {:fx [[:graph/forget] [:graph/show (:cursor db)]]})))

;; --- Discord -----------------------------------------------------------------

(defn- of-discord? [id] (boolean (and (string? id) (re-matches #"discord:(server|channel|message|file):[\d:]+" id))))

(rf/reg-event-db
 :discord/go ; to a server, a channel or a message, or to all there is
 (fn [db [_ id]]
   (if (or (nil? id) (of-discord? id))
     (update db :discord (fn [{:keys [visit]}] {:at id :visit (inc (or visit 0))}))
     db)))

(rf/reg-event-fx
 :discord/show ; also opens the view, or brings it to the front
 (fn [_ [_ id]] {:fx [[:dispatch [:discord/go id]] [:dispatch [:panel/detach :discord]]]}))

(rf/reg-event-fx
 :discord/choose ; on its graph. Going to a message there would change what the graph is of
 (fn [_ [_ id]] {:dispatch [:resource/select id :discord]}))

;; --- documents ---------------------------------------------------------------

(defn document
  "The id of the one that is shown."
  [{{:keys [trail at]} :documents}]
  (:id (get trail at)))

(def ^:private longest-trail 100)
(declare tidy)

(rf/reg-event-fx
 :document/open ; and maybe the heading to go to
 (fn [_ [_ id part]]
   (when (string? id)
     {:document/land {:id id :on-result [:document/landed (when (string? part) part)]}
      :dispatch      [:panel/detach :documents]}))) ; or to the front, if it is open

(rf/reg-event-fx
 :document/landed ; what you had gone back from is forgotten, as in a browser
 (fn [{:keys [db]} [_ part id]]
   (let [stay? (= id (document db))]
     {:db       (tidy (update db :documents
                              (fn [{:keys [trail at visit] :or {trail [] at -1 visit 0} :as documents}]
                                (let [kept  (subvec trail 0 (if stay? at (inc at)))
                                      trail (vec (take-last longest-trail (conj kept {:id id :part part})))]
                                  (cond-> (assoc documents :trail trail :at (dec (count trail)) :visit (inc visit))
                                    (not stay?) (assoc :editing? false))))))
      :dispatch [:document/read id]})))

(defn- elsewhere? [id] (boolean (re-find #"^(issue|pr|github-file|web):" id)))

(rf/reg-event-fx
 :document/read ; what is elsewhere is kept apart from what an inspector shows of it
 (fn [{:keys [db]} [_ id]]
   (if (elsewhere? id)
     {:db             (update-in db [:documents :remote] #(when (= id (:id %)) %))
      :document/fetch {:id id :on-result [:document/fetched id]}}
     {:dispatch [:resource/inspect id]})))

(rf/reg-event-db
 :document/fetched
 (fn [db [_ id found]]
   (cond-> db (= id (document db)) (assoc-in [:documents :remote] (assoc found :id id)))))

(rf/reg-event-fx
 :document/step ; back or forward by `n`
 (fn [{:keys [db]} [_ n]]
   (let [{:keys [trail at]} (:documents db) to (+ at n)]
     (when-let [{:keys [id]} (when (not= to at) (get trail to))]
       {:db       (tidy (update db :documents #(-> % (assoc :at to :editing? false) (update :visit inc))))
        :dispatch [:document/read id]}))))

(rf/reg-event-fx
 :document/choose ; on the graph of documents: also goes there, if it is one
 (fn [{:keys [db]} [_ id]]
   (let [to (cond (nil? id) nil
                  (str/starts-with? id "github:") (str "github-file:" (subs id (count "github:")) "@:")
                  :else id)]
     (cond-> {:fx [[:dispatch [:resource/select id :documents]]]}
       (and to (nil? (:linking db))) (update :fx conj [:dispatch [:document/open to]])))))

(rf/reg-event-db :document/edit (fn [db [_ on?]] (assoc-in db [:documents :editing?] (boolean on?))))

;; --- selection ---------------------------------------------------------------

(defn- in-view
  "Ids of what is selected, in an inspector, read as a document or shown by an agent, of which there is live detail."
  [{:keys [selected shown] :as db}]
  (into #{} (remove nil?) (list* selected (document db) (concat (vals shown) (map :id (get-in db [:walk :views]))))))

(defn- tidy [db] (update db :inspections select-keys (in-view db)))

(defn- show
  "Selects `id`, or nothing, and has the inspectors that take from `source` show it."
  [{:keys [selected shown held] :as db} id source]
  (let [ids  (inspectors/receivers (:inspectors db) held source)
        mine (some-> source inspectors/panel->id shown)]
    (-> db
        (assoc :linking nil :shown (if id (into shown (map #(vector % id)) ids) (reduce dissoc shown ids)))
        (cond->
          id (assoc :selected id)
          ;; emptying an inspector leaves alone what was since selected elsewhere
          (nil? id) (assoc :held (reduce disj held ids))
          (and (nil? id) (or (nil? mine) (= mine selected))) (assoc :selected nil :focus nil))
        tidy)))

(rf/reg-event-fx
 :resource/select ; `source` is the panel it was clicked in
 (fn [{:keys [db]} [_ id source]]
   (let [{:keys [from rel]} (:linking db)]
     (if (and from id (not= from id))
       {:db (assoc db :linking nil)
        :fx [[:dispatch [:command/run {:command/type :knowledge/relate
                                       :from from :rel rel :to id}]]]}
       (cond-> {:db (show db id source)}
         (and id (nil? (:cursor db))) (assoc :dispatch [:resource/inspect id]))))))

(rf/reg-event-fx
 :resource/inspect
 (fn [_ [_ id]] {:resource/look-up {:id id :on-result [:resource/inspected id]}}))

(rf/reg-event-db
 :resource/inspected
 (fn [db [_ id result]]
   (cond-> db
     ((in-view db) id) (assoc-in [:inspections id] (assoc result :id id)))))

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
   (let [id (:resource/id command)]
     (cond
       error {:db (assoc db :toast {:error? true :text error})}
       ;; e.g. a new commit changes what an inspector with the repo in it should say
       (and ok ((in-view db) id)) {:dispatch [:resource/inspect id]}))))

(rf/reg-event-db :toast/error (fn [db [_ text]] (assoc db :toast {:error? true :text text})))
(rf/reg-event-db :toast/dismiss (fn [db _] (assoc db :toast nil)))

;; --- graph views -------------------------------------------------------------

(rf/reg-event-db :saved/restore (fn [db [_ k value]] (assoc db k value)))

(rf/reg-event-db
 :graph/add
 (fn [db [_ from]]
   (let [after (graphs/add (:graphs db) from)]
     (cond-> (assoc db :graphs after)
       (not= after (:graphs db))
       (update :inspectors inspectors/tie-like (graphs/panel (:id (peek after))) (graphs/panel from))))))

(rf/reg-event-db
 :graph/close
 (fn [db [_ id]]
   (cond-> db
     (spare-graph? db (graphs/panel id))
     (-> (update :graphs (partial filterv #(not= id (:id %))))
         (update :inspectors inspectors/untie (graphs/panel id))
         (update :workspaces (partial mapv #(desktop/without-panel % (graphs/panel id))))))))

(defn- change-graph
  "A graph view has a number, or the id of what it is about on the map of workspaces."
  [db id f & args]
  (if (string? id)
    (update-in db [:subviews id] #(apply f (or % (graphs/subview id)) args))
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

(reg-change! :graph/layout
             (fn [graph layout] (if (= :force layout) (assoc graph :layout :force) (dissoc graph :layout))))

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

;; --- inspectors --------------------------------------------------------------

(defn- source-panels [db] (map first (inspectors/sources (:graphs db))))

(rf/reg-event-fx
 :inspector/add ; in a window of its own, for what is clicked in `source`
 (fn [{:keys [db]} [_ source]]
   (when (some #{source} (source-panels db))
     (let [all (inspectors/add (:inspectors db) source)]
       {:db       (assoc db :inspectors all)
        :dispatch [:panel/detach (inspectors/panel (:id (peek all)))]}))))

(rf/reg-event-db
 :inspector/tie
 (fn [db [_ id source on?]]
   (let [known (source-panels db)]
     (cond-> db
       (some #{source} known) (update :inspectors inspectors/tie id source on? known)))))

(rf/reg-event-db
 :inspector/hold
 (fn [db [_ id on?]]
   (if (and on? (get-in db [:shown id])) (update db :held conj id) (update db :held disj id))))

(rf/reg-event-fx
 :inspector/remove
 (fn [{:keys [db]} [_ id]]
   (let [panel (inspectors/panel id)]
     (when (inspector? db panel)
       (cond-> {:db (-> db
                        (update :inspectors (partial filterv #(not= id (:id %))))
                        (update :shown dissoc id)
                        (update :held disj id)
                        (update :workspaces (partial mapv #(desktop/without-panel % panel)))
                        tidy)}
         ((:detached db) panel) (assoc :window/close [panel]))))))

;; --- following an agent --------------------------------------------------------

(def ^:private most-followed "Windows with files. One more has the session." 3)

(defn- lose-follower
  "Without an inspector that was opened to follow, as when its window was closed. With the last, that ends."
  [db id]
  (if (some #(= id (:id %)) (get-in db [:following :panels]))
    (let [db (-> db
                 (update-in [:following :panels] (partial filterv #(not= id (:id %))))
                 (update :inspectors (partial filterv #(not= id (:id %))))
                 (update :shown dissoc id)
                 (update :held disj id)
                 tidy)]
      (cond-> db (empty? (get-in db [:following :panels])) (assoc :following nil)))
    db))

(defn- show-aside
  "[db panel-to-open] with `id` in a window that follows: the one that has it, another one, or that which
  was used longest ago."
  [db id session?]
  (let [panels (get-in db [:following :panels])
        alike  (filter #(= (boolean session?) (:session? %)) panels)
        there  (some #(when (= id (:shows %)) %) alike)
        new?   (and (nil? there) (< (count alike) (if session? 1 most-followed)))
        n      (cond there (:id there) new? (inc (reduce max 0 (map :id (:inspectors db)))) :else (:id (first alike)))]
    [(-> db
         (assoc-in [:following :panels] (conj (filterv #(not= n (:id %)) panels) {:id n :shows id :session? (boolean session?)}))
         (cond-> new? (-> (update :inspectors (fnil conj []) {:id n :from #{}})
                          (update :detached conj (inspectors/panel n))))
         (assoc-in [:shown n] id)
         (update :held conj n) ; or what is clicked nowhere in particular would end up in it
         tidy)
     (when new? (inspectors/panel n))]))

(rf/reg-event-fx
 :session/follow ; the id of a session, :all for whichever works, or nil to stop
 (fn [{:keys [db]} [_ who]]
   (let [ids (map :id (get-in db [:following :panels]))]
     {:db (-> (reduce lose-follower db ids)
              (assoc :following (when (or (= :all who) (string? who)) {:who who :panels []})))
      :fx [[:window/close (mapv inspectors/panel ids)]
           (when (string? who) [:dispatch [:session/touched who []]])]})))

(rf/reg-event-fx
 :session/touched ; `files` are [id path], with a path if it is a copy that is elsewhere
 (fn [{:keys [db]} [_ session files]]
   (let [{:keys [who]} (:following db)]
     (when (and who (nil? (:cursor db)) (or (= :all who) (= session who)))
       (let [[db opened] (reduce (fn [[db opened] [id session?]]
                                   (let [[db panel] (show-aside db id session?)] [db (cond-> opened panel (conj panel))]))
                                 [db []]
                                 (cons [session true] (map (fn [[id]] [id false]) (take-last most-followed files))))]
         {:db db
          :fx (concat [[:window/open-aside opened] [:dispatch [:resource/inspect session]]]
                      (for [[id path] files]
                        (if path [:session/look-at {:id id :path path :on-result [:resource/inspected id]}] [:dispatch [:resource/inspect id]])))})))))

;; --- a walkthrough ---------------------------------------------------------------

(defn- without-walk
  "An answer that nobody took yet outlives the windows."
  [{{:keys [id answers]} :walk :as db}]
  (tidy (assoc db :walk (when (seq answers) {:id id :ended? true :answers answers}))))

(rf/reg-event-fx
 :walk/show ; the next step, or the first of another. Each view has the :id of what it shows, and a :copy if that is in a worktree
 (fn [{:keys [db]} [_ id step]]
   (let [before (when-not (:ended? (:walk db)) (:walk db))
         now    (walk/show (when (= id (:id before)) before) step)
         [old new] (map #(if % (walk/panels %) #{}) [before now])
         moves? (or (not= old new) (not= (:layout before) (:layout now)))
         live   (:desktop db)
         place  (or (:workspace now) (walk/free-name live))
         at     (:name (some #(when (:focused? %) %) live))]
     {:db (tidy (assoc db :walk (assoc now :id id :workspace place)))
      :fx (concat
           [[:window/close (vec (sort (remove new old)))]
            [:walk/open (vec (sort (remove old new)))]]
           (when (:views step)
             (for [{:keys [id copy]} (:views now)]
               (if copy
                 [:session/look-at {:id id :path copy :on-result [:resource/inspected id]}]
                 [:dispatch [:resource/inspect id]])))
           (when (and live moves?)
             [[:desktop/gather (cond-> {:workspace (walk/workspace now place) :others [] :panels (vec new)}
                                 ;; it took you there when it began, and you may have left since
                                 (and before at (not= at place)) (assoc :back at))]]))})))

(rf/reg-event-db
 :walk/answer
 (fn [db [_ text]]
   (cond-> db
     (and (:id (:walk db)) (not (:ended? (:walk db))) (string? text) (not (str/blank? text)) (<= (count text) 20000))
     (update :walk walk/answer text))))

(rf/reg-event-db
 :walk/taken ; by the agent, which goes on with what you said
 (fn [{:keys [walk] :as db} [_ id]]
   (cond (not= id (:id walk)) db
         (:ended? walk)       (assoc db :walk nil)
         :else                (update db :walk assoc :answers [] :listens? false))))

(rf/reg-event-db
 :walk/listens
 (fn [db [_ id on?]] (cond-> db (and (= id (:id (:walk db))) (not (:ended? (:walk db)))) (assoc-in [:walk :listens?] on?))))

(defn- end-walk [{:keys [db]} _]
  (when (and (:walk db) (not (:ended? (:walk db))))
    {:db (without-walk db) :window/close (vec (sort (walk/panels (:walk db))))}))

(rf/reg-event-fx :walk/end end-walk)

(rf/reg-event-fx
 :walk/go ; to the window of one of its views
 (fn [{:keys [db]} [_ panel]]
   (when (some #(= panel (:n %)) (get-in db [:walk :views])) {:window/open panel})))

(rf/reg-event-fx
 :walk/closed ; one of its windows, by you
 (fn [{:keys [db] :as now} [_ panel]]
   (cond
     (= walk/guide panel)      (end-walk now nil)
     (seq (:views (:walk db))) {:db (tidy (update db :walk walk/without-view panel))})))

;; --- shared by all graph views -----------------------------------------------

(rf/reg-event-db :filter/search (fn [db [_ text]] (assoc db :search text)))

(rf/reg-event-db
 :problems/focus ; picking the same group again lets go of it
 (fn [db [_ focus]]
   (-> db
       (assoc :focus (when (not= focus (:focus db)) focus) :search "" :selected nil)
       tidy)))
