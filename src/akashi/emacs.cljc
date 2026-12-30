(ns akashi.emacs
  "What is open in Emacs: frames, split into windows that each show a buffer. A frame has
  the shape of a workspace in desktop.cljc, so both can be shown on the same map. What the
  names of its buffers say is only for the screen: the graph gets those that are about
  something else on it, under the name that has there. Pure."
  (:require [akashi.desktop :as desktop]
            [clojure.string :as str]))

(defn mode
  "\"clojure\" for clojure-mode."
  [text]
  (str/replace (or text "") #"(-major)?-mode$" ""))

(defn- base [path] (last (str/split path #"/")))

(def ^:private about-folder "Modes of a buffer that is about its folder." #"^(wdired|dired|magit-status)-mode$")

;; --- as it is now ------------------------------------------------------------

(defn- about
  "What on the graph a buffer is about, {:label :key :edges}, or nil."
  [{:keys [file folder pid] mode-of :mode} {:keys [path-id process-id]}]
  (let [visits  (cond file (path-id file)
                      (and folder (re-find about-folder (or mode-of ""))) (path-id folder))
        runs    (some-> pid process-id)]
    (when (or visits runs)
      {:label (if visits (base (or file folder)) (mode mode-of))
       :key   (if visits (str (when-not file (str (mode mode-of) ":")) (or file folder)) pid)
       :edges (cond-> [] visits (conj ["visits" visits]) runs (conj ["runs" runs]))})))

(defn- buffers
  [found run {:keys [number added?] :as known}]
  (first
   (reduce (fn [[done taken] {:keys [name size pid process file folder remote modified readonly] mode-of :mode :as b}]
             (let [{:keys [key label edges]} (about b known)
                   id    (when key (str "buffer:" run "#" key))
                   ;; two about the same thing: the second has to do without
                   ours? (and id (not (taken id)))
                   ;; a name can be anything, and an id may end up in the log
                   id    (if ours? id (str "buffer:" run "~" (number name)))]
               [(conj done (cond-> {:id id :name name :mode (mode mode-of) :size size}
                             file      (assoc :file file)
                             folder    (assoc :folder folder)
                             pid       (assoc :pid pid)
                             (or pid process) (assoc :runs? true)
                             remote    (assoc :remote? true)
                             modified  (assoc :modified? true)
                             readonly  (assoc :readonly? true)
                             ours?     (assoc :graph? true :label label :edges edges)
                             (and file (not remote) (not (added? file))) (assoc :elsewhere? true)))
                (conj taken id)]))
           [[] #{}] found)))

(defn- pane [frame by focused? {:keys [parts below edges window buffer selected]}]
  (if parts
    (let [span (fn [{[left top right bottom] :edges}] (if below (- bottom top) (- right left)))
          all  (max 1 (reduce + (map span parts)))]
      {:layout (if below "splitv" "splith")
       :parts  (mapv #(assoc (pane frame by focused? %) :share (/ (* 100 (span %)) all)) parts)})
    (let [{:keys [id mode modified?]} (by buffer)]
      (cond-> {:id (str "pane:" frame "/" window) :window window :title buffer}
        id                      (assoc :buffer id :class mode)
        modified?               (assoc :modified? true)
        (and focused? selected) (assoc :focused? true)))))

(defn state
  "The answer of emacs.el as {:version :pid :all frames :buffers [...]}. `known` has
  :path-id and :process-id, which give the id of a path or pid if that is on the graph, and
  :number, which gives a number for a name, the same each time, and :added?, whether a path
  is in a folder that you added."
  [{:keys [pid started version frames] found :buffers} known]
  (let [run  (str pid "-" started)
        all  (buffers found run known)
        by   (into {} (map (juxt :name identity)) all)
        view (vec (for [{:keys [id xid tty terminal visible focused tree]} (sort-by :id frames)
                        :let [frame (str "frame:" run "#" id)]]
                    (cond-> {:id        frame
                             :name      (str "Frame " id)
                             :live?     true
                             :terminal? (boolean terminal)
                             :visible?  (boolean visible)
                             :focused?  (boolean focused)
                             :tiled     (pane frame by focused tree)
                             :floating  []}
                      xid (assoc :xid #?(:clj (parse-long xid) :cljs (js/parseInt xid 10)))
                      tty (assoc :tty tty))))
        on   (into #{} (comp (mapcat desktop/windows) (keep :buffer)) view)]
    {:version version
     :pid     pid
     :all     view
     :buffers (mapv #(cond-> % (on (:id %)) (assoc :shown? true)) all)}))

(defn find-pane [{:keys [all]} id] (desktop/find-window all id))
(defn find-buffer [{:keys [buffers]} id] (some #(when (= id (:id %)) %) buffers))

(defn resources-of
  "Ids on the graph of a frame and the buffers in it, of those in part of it, or of a
  buffer that may not be shown anywhere."
  [{:keys [all] :as live} id]
  (if (find-buffer live id)
    [id]
    (some (fn [frame]
            (when-let [path (desktop/path (desktop/tree frame) id)]
              (into (if (= id (:id frame)) [id] [])
                    (comp (keep :buffer) (distinct))
                    (desktop/leaves (peek path)))))
          all)))

;; --- for the graph -----------------------------------------------------------

(def patience-ms
  "How long something has to stay as it is to be recorded. You look at many a buffer
  for a moment only, and each would be an event."
  10000)

(defn- outline
  "The layout of a frame with only what may be recorded."
  [on-graph? {:keys [layout parts share window buffer class] :as node}]
  (when node
    (cond-> (if parts
              {:layout layout :parts (mapv #(outline on-graph? %) parts)}
              (cond-> {:window window}
                (on-graph? buffer)       (assoc :buffer buffer)
                (not (on-graph? buffer)) (assoc :mode (or class "?"))))
      share (assoc :share #?(:clj (Math/round (double share)) :cljs (js/Math.round share))))))

(defn settle
  "`before` with what is open at `now`: {id {:now value :since ms :kept value}}, where
  :kept is the last value that stayed for a while. A buffer's value is whether it has
  unsaved changes, that of a frame its layout."
  [before {:keys [all buffers]} now]
  (let [ours    (filter :graph? buffers)
        ours?   (into #{} (map :id) ours)
        current (into (into {} (map (juxt :id #(array-map :unsaved? (boolean (:modified? %))))) ours)
                      (map (juxt :id #(array-map :layout (outline ours? (:tiled %)))))
                      all)]
    (into {}
          (map (fn [[id value]]
                 (let [{:keys [since kept] :as old} (before id)
                       since (if (and old (= value (:now old))) since now)]
                   [id (cond-> {:now value :since since}
                         (or kept (>= (- now since) patience-ms))
                         (assoc :kept (if (>= (- now since) patience-ms) value kept)))])))
          current)))

(defn recorded
  "What was recorded of it before, to go on from after a restart: like `settle`."
  [resources]
  (into {}
        (for [{:resource/keys [id kind] :keys [attrs]} resources]
          [id {:since 0 :kept (if (= :frame kind)
                                {:layout (:frame/layout attrs)}
                                {:unsaved? (boolean (:buffer/modified? attrs))})}])))

(defn resources
  "[id kind label attrs edges] of the frames and buffers in `settled`. `known` has
  :process-id, :window-id for an X window and :client-id for a terminal."
  [{:keys [pid all buffers]} settled {:keys [process-id window-id client-id]}]
  (let [process (process-id pid)
        ours    (filter #(and (:graph? %) (get-in settled [(:id %) :kept])) buffers)
        ours?   (into #{} (map :id) ours)]
    (concat
     (for [{:keys [id label mode edges]} ours]
       [id :buffer label
        {:buffer/mode      mode
         :buffer/modified? (when (get-in settled [id :kept :unsaved?]) true)}
        (cond-> edges process (conj ["open in" process]))])
     (for [{:keys [id name terminal? xid tty]} all
           :let [{:keys [layout] :as kept} (get-in settled [id :kept])] :when kept]
       [id :frame name
        {:frame/layout    layout
         :frame/terminal? (when terminal? true)}
        (let [window (some-> xid window-id)
              client (some-> tty client-id)]
          (cond-> (into [] (comp (keep :buffer) (filter ours?) (distinct) (map #(vector "shows" %)))
                        (tree-seq :parts :parts layout))
            process (conj ["frame of" process])
            window  (conj ["shown in" window])
            client  (conj ["opened by" client])))]))))
