(ns akashi.contents
  "What the graph knows about windows, and the buffers of Emacs: what runs in them, what that is connected to, and
  how the workspaces looked at the moment the graph is of. Pure."
  (:require [clojure.string :as str]
            [datascript.core :as d]))

(defn- out [db e]
  (for [{edge :e} (d/datoms db :avet :edge/from e) :let [edge (d/entity db edge)]]
    [(:edge/rel edge) (:edge/to edge)]))

(defn- in [db e]
  (for [{edge :e} (d/datoms db :avet :edge/to e) :let [edge (d/entity db edge)]]
    [(:edge/rel edge) (:edge/from edge)]))

(defn- by-rel [rel edges] (keep (fn [[r other]] (when (= rel r) other)) edges))
(defn- shown? [e] (and (:resource/kind e) (= :present (:resource/state e))))

(defn- named [e] {:id (:resource/id e) :kind (:resource/kind e) :label (:resource/label e)})

;; --- what runs in a window ---------------------------------------------------

(def ^:private most "A window with more processes than this has its other ones left out." 300)

(defn- running
  "[depth process parent] of `root` and all it started, but not beyond a process with
  windows of its own: what runs there belongs to those. Returns [processes windows], the
  latter as [window opener]."
  [db root]
  (loop [todo (list [0 root nil]) seen #{} found [] opened []]
    (let [[[depth p parent] & more] todo
          id      (:db/id p)
          windows (when p (filter shown? (by-rel "window of" (in db id))))]
      (cond
        (or (nil? p) (<= most (count found))) [found opened]
        (or (seen id) (not (shown? p)))       (recur more seen found opened)
        (and (pos? depth) (seq windows))      (recur more (conj seen id) found
                                                     (into opened (map #(vector % parent)) windows))
        :else
        (recur (concat (map #(vector (inc depth) % p)
                            (sort-by (juxt :resource/label :resource/id) (by-rel "child of" (in db id))))
                       more)
               (conj seen id) (conj found [depth p parent]) opened)))))

(defn- summed
  "Those of the same name as one, where the first of them is. `stand-in` gives that one's id."
  [processes stand-in]
  (let [counts (frequencies (map (comp stand-in :resource/id second) processes))]
    (for [[depth p parent] processes :let [id (:resource/id p)] :when (= id (stand-in id))]
      (cond-> (assoc (named p) :depth depth :count (counts id))
        parent (assoc :parent (stand-in (:resource/id parent)))))))

;; --- what it is connected to -------------------------------------------------

(defn- above
  "Ids of the folder at `id` and all it is in, closest first."
  [id]
  (take-while some? (iterate #(let [i (str/last-index-of % "/")]
                                (when (and i (< (count "file:") i)) (subs % 0 i)))
                             id)))

(defn- repo-of [db id]
  (some (fn [id]
          (when-let [e (d/entid db [:resource/id id])]
            (first (filter shown? (by-rel "located at" (in db e))))))
        (above id)))

(def ^:private own
  "Relations that the map itself shows."
  #{"child of" "window of" "open in" "frame of" "shows" "runs"})

(defn- connections
  "Of the window and what runs in it, with the :from of each."
  [db window processes]
  (let [near  (for [e     (cons window processes)
                    [rel other] (concat (out db (:db/id e)) (in db (:db/id e)))
                    :when (and (not (own rel)) (shown? other) (not= :desktop (:resource/kind other)))]
                (assoc (named other) :rel rel :from (:resource/id e)))
        repos (for [p processes
                    folder (by-rel "working in" (out db (:db/id p)))
                    :let [repo (repo-of db (:resource/id folder))] :when repo]
                (cond-> (assoc (named repo) :rel "working in" :from (:resource/id p))
                  (:git/head repo) (assoc :note (:git/head repo))))
        homes (for [open (by-rel "visits" (out db (:db/id window)))
                    :let [repo (repo-of db (:resource/id open))] :when repo]
                (cond-> (assoc (named repo) :rel "part of" :from (:resource/id window))
                  (:git/head repo) (assoc :note (:git/head repo))))]
    ;; the repository says more than the folder it is in
    (concat repos homes near)))

(defn- inner
  "[root processes opened] of a window: its process, and as `running` has it."
  [db window]
  (let [root (let [edges (out db (:db/id window))]
               (first (filter shown? (concat (by-rel "window of" edges) (by-rel "runs" edges)))))]
    (into [root] (when root (running db root)))))

(defn- known
  "Ids of windows, all that runs in them and what that is connected to, or nil if none
  of them is on the graph."
  [db ids]
  (not-empty
   (into #{}
         (mapcat (fn [id]
                   (let [window (d/entity db [:resource/id id])]
                     (when (and window (shown? window))
                       (let [[_ processes opened] (inner db window)
                             processes (map second processes)]
                         (concat [id]
                                 (map :resource/id processes)
                                 (map (comp :resource/id first) opened)
                                 (map :id (connections db window processes))))))))
         ids)))

(defn- edges-of [db ids]
  (for [id ids, attr [:edge/from :edge/to]
        {edge :e} (d/datoms db :avet attr (d/entid db [:resource/id id]))]
    (d/entity db edge)))

(defn- ends
  "Only what is there: two things that both point at something that is gone aren't close."
  [edge]
  (map :resource/id (filter shown? [(:edge/from edge) (:edge/to edge)])))

(defn around
  "What to light up on the graph for windows: what is known of them, and whatever is
  directly linked to any of that. {:nodes ids :edges ids}, or nil if none is on the graph."
  [db ids]
  (when-let [known (known db ids)]
    (let [edges (edges-of db known)]
      {:nodes (into known (mapcat ends) edges)
       :edges (into #{} (map :edge/id) edges)})))

(defn within
  "Ids of all that is at most `n` links away from what is known of windows."
  [db ids n]
  (when-let [known (known db ids)]
    (loop [n n, found known, edge known]
      (if (or (zero? n) (empty? edge))
        found
        (let [next (into #{} (comp (mapcat ends) (remove found)) (edges-of db edge))]
          (recur (dec n) (into found next) next))))))

(defn of-window
  "{:processes [{:id :label :depth :parent :count}], :links [{:id :kind :label :rel :note
  :from [process-id]}], :shared n}: n other windows belong to the same process. nil if it
  is not on the graph."
  [db id]
  (when-let [window (d/entity db [:resource/id id])]
    (when (shown? window)
      (let [[root processes opened] (inner db window)
            firsts             (reduce (fn [m [_ p]] (if (m (:resource/label p)) m (assoc m (:resource/label p) (:resource/id p))))
                                       {} processes)
            stand-in           (into {} (map (fn [[_ p]] [(:resource/id p) (firsts (:resource/label p))])) processes)
            links              (concat (for [[w opener] opened]
                                         (assoc (named w) :rel "opened" :from (:resource/id opener)))
                                       (connections db window (map second processes)))
            ;; what is in the window is listed as that, also if you connected it to the rest
            links              (remove #(or (= id (:id %)) (contains? stand-in (:id %))) links)
            from               (group-by :id links)]
        {:processes (vec (summed processes stand-in))
         :links     (vec (for [id (distinct (map :id links)) :let [same (from id)]]
                           (assoc (first same) :from (into [] (comp (keep (comp stand-in :from)) (distinct)) same))))
         :shared    (if root (dec (count (filter shown? (by-rel "window of" (in db (:db/id root)))))) 0)}))))

;; --- how it looked -----------------------------------------------------------

(defn workspaces
  "The workspaces in the graph, like those of desktop/workspaces."
  [db]
  (->> (d/datoms db :aevt :resource/kind)
       (filter #(= :desktop (:v %)))
       (map #(d/entity db (:e %)))
       (filter shown?)
       (map (fn [e]
              (let [windows (into {} (comp (filter #(and (shown? %) (= :window (:resource/kind %))))
                                           (map (juxt :resource/id
                                                      #(cond-> {:id (:resource/id %) :title (:resource/label %)}
                                                         (:window/floating? %) (assoc :floating? true)))))
                                  (by-rel "in" (in db (:db/id e))))
                    leaf    (fn leaf [node]
                              (if (:parts node) (update node :parts (partial mapv leaf)) (windows node {:id node :title "?"})))
                    layout  (:desktop/layout e)
                    ;; halfway through a change the two may not agree yet: each window once
                    placed  (set (filter string? (tree-seq :parts :parts layout)))
                    loose   (remove :floating? (sort-by :id (vals windows)))]
                {:name     (:resource/label e)
                 :output   (:desktop/output e)
                 :visible? (boolean (:desktop/visible? e))
                 :tiled    (cond
                             layout           (leaf layout)
                             ;; from before layouts were recorded
                             (next loose)     {:layout "splith" :parts (vec loose)}
                             :else            (first loose))
                 :floating (filterv (if layout (comp not placed :id) :floating?) (sort-by :id (vals windows)))})))
       (sort-by (fn [{:keys [name]}] [(or (some-> (re-find #"^\d+" name) parse-long) 1000000) name]))
       vec))

(defn emacs
  "The frames and buffers of Emacs in the graph, like those of emacs/state, or nil. What
  it had open that is on nothing else in the graph is only known by its mode."
  [db]
  (let [of-kind (fn [kind]
                  (->> (d/datoms db :aevt :resource/kind)
                       (filter #(= kind (:v %)))
                       (map #(d/entity db (:e %)))
                       (filter shown?)
                       (sort-by :resource/id)))
        buffers (vec (for [e (of-kind :buffer)]
                       (cond-> {:id (:resource/id e) :name (:resource/label e) :mode (:buffer/mode e) :graph? true}
                         (:buffer/modified? e) (assoc :modified? true))))
        by      (into {} (map (juxt :id identity)) buffers)
        frames  (vec (for [e (of-kind :frame)
                           :let [id   (:resource/id e)
                                 pane (fn pane [{:keys [parts window buffer mode] :as node}]
                                        (if parts
                                          (update node :parts (partial mapv pane))
                                          (let [{:keys [name modified?]} (by buffer)]
                                            (cond-> {:id (str "pane:" id "/" window) :window window
                                                     :title (or name mode "?")}
                                              name      (assoc :buffer buffer)
                                              modified? (assoc :modified? true)))))]]
                       {:id id :name (:resource/label e) :live? true
                        :terminal? (boolean (:frame/terminal? e))
                        :tiled (some-> (:frame/layout e) pane) :floating []}))]
    (when (or (seq frames) (seq buffers))
      {:all frames :buffers buffers})))
;; test
