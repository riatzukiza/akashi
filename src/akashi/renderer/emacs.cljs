(ns akashi.renderer.emacs
  "What is open in Emacs: a line for the sidebar, and a panel with a map of its frames to
  zoom in on, like that of the workspaces, with all buffers beside it."
  (:require [akashi.desktop :as desktop]
            [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.tiles :as tiles :refer [tool]]
            [akashi.renderer.zoom :as zoom]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn- counted [n one] (str n " " one (when (not= 1 n) "s")))

(defn section []
  (when-let [{:keys [frames buffers unsaved]} (<sub [:emacs/summary])]
    [:section
     [:h2.with-button [:span.grow "Emacs"] [detach-button :emacs]]
     [:p.muted (str (counted frames "frame") ", " (counted buffers "buffer")
                    (when (pos? unsaved) (str ", " unsaved " unsaved")))]]))

;; --- the bar above the map ---------------------------------------------------

(defn- buffer-tools [{:keys [id file modified?]}]
  (let [run! #(dispatch! [:command/run {:command/type % :resource/id id}])]
    [:<>
     (when (and file modified?) [tool :save "Save" {:on-click #(run! :buffer/save)}])
     [tool :trash "Close this buffer" {:class "danger" :on-click #(run! :buffer/close)}]]))

(defn- graph-tool [{:keys [id graph?]}]
  (when graph? [tool :commit "Show it on the graph" {:on-click #(dispatch! [:resource/select id])}]))

(defn- panes
  "What to choose a window by: its frame, and what is in it."
  [all]
  (for [{:keys [name] :as frame} all, pane (desktop/windows frame)]
    [(:id pane) (str name ": " (:title pane))]))

(defn- bar [{:keys [all past?]} focus node buffer path zoom!]
  [:header.bar-above
   [tiles/crumbs "Emacs" (first focus) path zoom!]
   (cond
     past? [:p.muted "As it was at this point in time."]

     (:window node)
     [:div.toolbar
      [tool :eye "Go to this window" {:on-click #(dispatch! [:emacs/go (:id node)])}]
      [tool :splith "Split it, with a new window to the right" {:on-click #(dispatch! [:emacs/split (:id node) :right])}]
      [tool :splitv "Split it, with a new window below" {:on-click #(dispatch! [:emacs/split (:id node) :below])}]
      (when (< 2 (count path))
        [tool :stop "Close this window. Its buffer stays" {:on-click #(dispatch! [:emacs/unsplit (:id node)])}])
      [graph-tool buffer]
      [buffer-tools buffer]]

     buffer
     [:div.toolbar
      [tool :eye "Show it in Emacs" {:on-click #(dispatch! [:emacs/show (:id buffer)])}]
      [graph-tool buffer]
      [buffer-tools buffer]
      [:select {:aria-label "Show it in a window" :value ""
                :on-change  #(dispatch! [:emacs/show (:id buffer) (.. % -target -value)])}
       [:option {:value "" :disabled true} "Show in…"]
       (for [[id label] (panes all)] ^{:key id} [:option {:value id} label])]])])

;; --- the buffers -------------------------------------------------------------

(defn- kind-of [{:keys [file pid mode]}]
  (cond pid :process, file :file, (#{"dired" "wdired" "magit-status"} mode) :directory, :else :buffer))

(defn- about
  "A buffer in a line."
  [{:keys [mode size file folder remote? modified? readonly?]}]
  (str/join " · " (remove nil? [mode
                                (when modified? "unsaved changes")
                                (when readonly? "read-only")
                                (when remote? "on another machine")
                                (when size (facts/size size))
                                (or file folder)])))

(defn- matches? [text {:keys [name mode file]}]
  (let [has? #(str/includes? (str/lower-case (or % "")) text)]
    (or (has? name) (has? mode) (has? file))))

(def ^:private line 22)

(defn- buffer-list
  "As many as fit, those used last first. Typing narrows them down."
  [_ _ _ _]
  (r/with-let [text (r/atom "") size (r/atom nil) ref (tiles/measured size)]
    (fn [buffers chosen past? look!]
      (let [found   (filter #(matches? (str/lower-case (str/trim @text)) %) buffers)
            {:keys [w h]} @size
            columns (max 1 (js/Math.floor (/ (or w 0) 200)))
            room    (* columns (js/Math.floor (/ (or h 0) line)))
            kept    (if (< room (count found)) (max 0 (dec room)) (count found))]
        [:nav.buffers {:aria-label "Buffers"}
         [:input {:type "search" :aria-label "Find a buffer" :placeholder (str "Find in " (counted (count buffers) "buffer"))
                  :value @text :on-change #(reset! text (.. % -target -value))}]
         [:ul {:ref ref :style {:grid-template-columns (str "repeat(" columns ", minmax(0, 1fr))")}}
          (for [{:keys [id name mode shown? modified?] :as b} (take kept found)]
            ^{:key id}
            [:li
             [:button.row (cond-> {:class        [(when shown? "shown") (when (= id chosen) "selected")]
                                   :title        (str name "\n" (about b) (when-not past? "\nDrag it to a window to show it there"))
                                   :aria-current (when (= id chosen) "true")
                                   :on-click     #(look! b)}
                            (not past?) (assoc :draggable true
                                               :on-drag-start #(.setData (.-dataTransfer %) "text/plain" id)))
              [icon (kind-of b) (get-in kinds/style [(kind-of b) :color])]
              [:span.row-text name]
              (when modified? [:span.unsaved {:role "img" :aria-label "Unsaved changes"} "●"])
              [:span.count mode]]])
          (cond
            (empty? found)         [:li.muted "None like that."]
            (< kept (count found)) [:li.count (str "+" (- (count found) kept) " more")])]]))))

;; --- the panel ---------------------------------------------------------------

(def ^:private elsewhere "Where a buffer goes that no window shows." "Not in a window")

(defn- with-hidden
  "The frames, and one that isn't there for the buffer zoomed in on if none shows it."
  [{:keys [all buffers]} [name id]]
  (if-let [{:keys [mode modified?]} (when (= elsewhere name) (some #(when (= id (:id %)) %) buffers))]
    (conj all {:id "elsewhere" :name elsewhere :live? true :floating []
               :tiled {:id id :buffer id :class mode :modified? modified?
                       :title (some #(when (= id (:id %)) (:name %)) buffers)}})
    all))

(defn panel []
  (r/with-let [wanted (r/atom nil)] ; [frame id] zoomed in on, either may be missing
    (let [{:keys [buffers past?] :as shown} (<sub [:emacs/map])
          all    (with-hidden shown @wanted)
          focus  (zoom/closest all @wanted)
          [name id] focus
          by     (into {} (map (juxt :id identity)) buffers)
          path   (when name (let [tree (desktop/tree (desktop/by-name all name))] (if id (desktop/path tree id) [tree])))
          node   (when id (peek path))
          chosen (when id (:buffer node))
          look!  (fn [{:keys [id]}]
                   (reset! wanted
                           (or (first (for [w (:all shown), pane (desktop/windows w) :when (= id (:buffer pane))]
                                        [(:name w) (:id pane)]))
                               [elsewhere id])))]
      [:aside.desktop.emacs
       [bar shown focus node (by chosen) path #(reset! wanted %)]
       [:div.with-buffers
        [tiles/stage
         {:wanted wanted :all all :focus focus
          :empty  (cond past?               "Emacs wasn't open at this point in time."
                        (:version shown)    "Emacs is running, but has no frame open."
                        :else               "Emacs isn't running here, or its server isn't. M-x server-start starts that.")
          :looks  (cond-> {:contents (<sub [:emacs/contents])
                           :selected (<sub [:selected])
                           :noun     ""
                           :nothing  "Nothing else on the graph has to do with it."
                           :facts    #(some-> (by (:buffer %)) about)
                           :status   (fn [{:keys [terminal? visible? xid]}]
                                       [:span.count (cond terminal? "in a terminal" (and xid (not visible?)) "not on screen")])}
                    (not past?)
                    (assoc :drag  :buffer
                           :drop! (fn [id [_ pane]]
                                    (when (and pane (str/starts-with? id "buffer:") (str/starts-with? pane "pane:"))
                                      (dispatch! [:emacs/show id pane])))))}]
        (when (seq buffers) [buffer-list buffers chosen past? look!])]])))
