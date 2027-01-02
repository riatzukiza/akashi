(ns akashi.renderer.panels
  "The panels around the graph. Each needs nothing but the main process, so it works
  the same beside the graph and in a window of its own."
  (:require [akashi.inspectors :as inspectors]
            [akashi.renderer.desktop :as desktop]
            [akashi.renderer.activity :as activity]
            [akashi.renderer.discord :as discord]
            [akashi.renderer.documents :as documents]
            [akashi.renderer.emacs :as emacs]
            [akashi.renderer.editor :refer [editor]]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.icons :refer [icon mark]]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.parts :refer [detach-button dot]]
            [akashi.renderer.playground :as playground]
            [akashi.renderer.race :as race]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.review :as review]
            [akashi.renderer.ties :as ties]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn- command! [command] (dispatch! [:command/run command]))

(defn- date-time-of [ms] (.toLocaleString (js/Date. ms)))

;; --- left: what is in the graph ----------------------------------------------

(defn- basename [p] (last (remove str/blank? (str/split p #"[/\\]"))))

(defn- roots []
  (let [status (<sub [:status])
        live?  (<sub [:live?])]
    [:section
     [:h2 "Folders"]
     [:ul.roots
      (for [root (sort (<sub [:roots]))]
        ^{:key root}
        [:li
         [:button.link.grow {:title    root
                             :on-click #(dispatch! [:resource/select (str "file:" root) :sidebar])}
          (or (basename root) root)]
         (case (get-in status [[:root root] :state])
           :limited [:span.warn {:title "Only the first 5,000 entries are shown"} "partial"]
           :missing [:span.warn "not found"]
           nil)
         [:button.quiet {:aria-label (str "Stop watching " root)
                         :title      "Stop watching"
                         :disabled   (not live?)
                         :on-click   #(command! {:command/type :workspace/remove-root :path root})}
          "×"]])]
     [:button {:disabled (not live?)
               :on-click #(command! {:command/type :workspace/add-root})}
      "Add folder…"]]))

(defn- adapter-problems []
  (let [status (<sub [:status])]
    [:<>
     (for [[k label] [[:docker "Docker"] [:processes "Processes"] [:github "GitHub"] [:race "Race to Zero"]]
           :let [{:keys [state detail]} (get status k)]
           :when (= :unavailable state)]
       ^{:key k}
       [:p.problem {:title detail} (str label " can't be reached, so its part of the graph may be out of date.")])]))

(defn- new-note []
  (let [text (r/atom "")]
    (fn [about {:keys [done auto-focus]}]
      [:form.stack
       {:on-submit (fn [e]
                     (.preventDefault e)
                     (when-not (str/blank? @text)
                       (command! (cond-> {:command/type :knowledge/add-note :text @text}
                               about (assoc :about about)))
                       (reset! text "")
                       (when done (done))))}
       [:textarea {:rows        3
                   :auto-focus  auto-focus
                   :aria-label  "Note"
                   :placeholder (if about "What do you know about this?" "An idea, a question, a decision")
                   :value       @text
                   :on-change   #(reset! text (.. % -target -value))}]
       [:button {:type "submit"} "Add note"]])))

(defn- search-box
  "Shows what you type at once and the shared search otherwise: waiting for the main
  process to answer would make the cursor jump."
  []
  (r/with-let [draft (r/atom nil)]
    (let [shared (<sub [:search])]
      [:input {:type        "search"
               :aria-label  "Search names and tags"
               :placeholder "Search names and tags"
               :value       (or @draft shared "")
               :on-blur     #(reset! draft nil)
               :on-change   #(let [text (.. % -target -value)]
                               (reset! draft text)
                               (dispatch! [:filter/search text]))}])))

(defn- search-results []
  (when-let [{:keys [total top]} (<sub [:search/results])]
    [:section
     [:h2 (str total (if (= 1 total) " match" " matches"))]
     [:ul.links
      (for [{:keys [id kind label]} top]
        ^{:key id}
        [:li [:button.link {:on-click #(dispatch! [:resource/select id :sidebar])} [dot kind] label]])]]))

(defn- problem-group [k {:keys [title failing ids]}]
  (let [open? (= [k title] (<sub [:focus]))
        all   (<sub [:problems/shown])]
    [:li
     [:button.link.group {:aria-expanded open?
                          :title         title
                          :on-click      #(dispatch! [:problems/focus [k title]])}
      [:span.dot.ring {:style {:border-color (kinds/problem-color
                                              (if (pos? failing) :failing :stopped))}}]
      [:span.group-title title]
      [:span.count (count ids)]]
     (when open?
       [:ul.links.members
        (for [{:keys [id label project cause]} (sort-by :label (keep #(get all %) ids))]
          ^{:key id}
          [:li [:button.link {:title    (if (= k :cause) (or project label) cause)
                              :on-click #(dispatch! [:resource/select id :sidebar])}
                label]])])]))

(defn- problems []
  (let [{causes :cause folders :folder projects :project part? :part?} (<sub [:problems/groups])
        failing  (reduce + (map :failing causes))]
    (when (seq causes)
      [:section.problems
       [:h2 (if (pos? failing) (str "Problems, " failing " failing now") "Problems")
        (when part? " so far")]
       [:ul (for [g causes] ^{:key (:title g)} [problem-group :cause g])]
       (when (seq folders)
         [:<>
          [:h2 "Missing folders they need"]
          [:ul (for [g folders] ^{:key (:title g)} [problem-group :folder g])]])
       (when (seq projects)
         [:<>
          [:h2 "Projects with several"]
          [:ul (for [g projects] ^{:key (:title g)} [problem-group :project g])]])])))

(defn- sidebar []
  [:aside.sidebar
   [:header [:h1 "Akashi"] [detach-button :sidebar]]
   [search-box]
   [search-results]
   [problems]
   [desktop/section]
   [emacs/section]
   [documents/section]
   [discord/section]
   [activity/section]
   [race/section]
   [playground/section]
   [roots]
   [adapter-problems]
   (when (<sub [:live?])
     [:section [:h2 "New note"] [new-note nil]])])

;; --- right: one resource -----------------------------------------------------

(defn- prompt-form
  "A one-line input that turns its text into an event. The button is never
  disabled: that would swallow an Enter pressed before the next render."
  [{:keys [initial]} _]
  (let [text (r/atom (or initial ""))]
    (fn [{:keys [button placeholder done]} ->event]
      [:form.inline
       {:on-submit (fn [e]
                     (.preventDefault e)
                     (when-not (str/blank? @text)
                       (dispatch! (->event (str/trim @text)))
                       (done)))}
       [:input {:type        "text"
                :auto-focus  true
                :aria-label  placeholder
                :placeholder placeholder
                :value       @text
                :on-change   #(reset! text (.. % -target -value))}]
       [:button {:type "submit"} button]])))

(defn- tool [k label attrs]
  [:button.tool (merge {:aria-label label :title label} attrs) [icon k]])

(defn- actions
  "What can be done to it, as [icon label command], [icon label event], or
  [icon label form] with the keyword of one of the `forms`."
  [{:resource/keys [id kind label] :docker/keys [status] :git/keys [current?]
    :process/keys [zombie?] :github/keys [url] page :race/url :as entity} emacs?]
  (let [cmd (fn [type & {:as more}] (merge {:command/type type :resource/id id} more))]
    (case kind
      (:file :directory)
      (cond->> [[:directory "Show in folder" (cmd :file/reveal)]
                [:edit "Rename" :rename]
                [:trash "Move to trash" (cmd :file/trash)]]
        (and emacs? (= :file kind)) (cons [:buffer "Open in Emacs" (cmd :file/edit)])
        true                        (cons [:open "Open" (cmd :file/open)])
        (re-find #"(?i)\.(md|markdown|mdx)$" label) (cons [:read "Read, and follow its links" [:document/open id]]))

      :buffer
      [[:eye "Show it in Emacs" [:emacs/show id]]
       [:save "Save" (cmd :buffer/save)]
       [:trash "Close it in Emacs" (cmd :buffer/close)]]

      :process
      (when-not zombie?
        [[:pause "Pause" (cmd :process/signal :signal "SIGSTOP")]
         [:play "Resume" (cmd :process/signal :signal "SIGCONT")]
         [:stop "Terminate" (cmd :process/signal :signal "SIGTERM")]
         [:kill "Kill" (cmd :process/signal :signal "SIGKILL")]])

      :repo
      [[:fetch "Fetch" (cmd :git/fetch)]
       [:stage "Stage all" (cmd :git/stage-all)]
       [:check "Commit" :commit]]

      :branch
      (when-not current? [[:switch "Switch to branch" (cmd :git/switch)]])

      :container
      (case status
        ;; restarting: a crash loop, which only Stop can end
        ("running" "restarting" "paused")
        [[:restart "Restart" (cmd :docker/restart)]
         [:stop "Stop" (cmd :docker/stop)]]
        "removing" nil
        [[:play "Start" (cmd :docker/start)]
         [:trash "Remove" (cmd :docker/remove)]])

      (:commit :github-repo :issue :pull-request :comment :review :thread :workflow :run :alert)
      (when url
        (cond->> [[:open (str "Open on GitHub: " url) (cmd :github/open)]]
          (#{:issue :pull-request} kind) (cons [:read "Read, and follow its links" [:document/open id]])))

      (:race :case :solution)
      (when page [[:open (str "Open on racetozero.dev: " page) (cmd :race/open)]])

      (:server :channel :message :attachment)
      (cond->> [[:open "Open in Discord" (cmd :discord/open)]]
        (= :attachment kind) (cons [:fetch "Open this file in your browser" (cmd :discord/open-file)])
        true                 (cons [:read "Show in the Discord view" [:discord/show id]]))

      (:site :page)
      (when-let [url (:web/url entity)]
        (cond->> [[:open (str "Open in your browser: " url) (cmd :github/open-link :url url)]]
          (= :page kind) (cons [:read "Read, and follow its links" [:document/open id]])))

      :desktop
      [[:eye "Go there" [:desktop/show label]]]

      :window
      [[:eye "Go to this window" [:window/focus id]]
       [:trash "Close this window" (cmd :window/close)]]

      :session
      [[:eye "Follow it: open what it works on, on the workspace “agents”" [:session/follow id]]
       [:trash "Stop following" [:session/follow nil]]]

      :note
      [[:trash "Delete note" (cmd :knowledge/remove-note)]]

      nil)))

(defn- form [k {:resource/keys [id label]} done]
  (let [run (fn [type arg] #(vector :command/run {:command/type type :resource/id id arg %}))]
    (case k
      :rename [prompt-form {:button "Rename" :placeholder "New name" :initial label :done done}
               (run :file/rename :name)]
      :commit [prompt-form {:button "Commit" :placeholder "Commit message" :done done}
               (run :git/commit :message)]
      :tag    [prompt-form {:button "Add tag" :placeholder "New tag" :done done}
               (run :knowledge/tag :tag)]
      :link   [prompt-form {:button "Connect…" :placeholder "Relation, like “depends on”" :done done}
               (fn [rel] [:link/start id rel])]
      :note   [new-note id {:done done :auto-focus true}])))

(def ^:private has-detail
  #{:file :process :repo :branch :commit :container :window
    :github-repo :issue :pull-request :comment :review :thread :workflow :run :alert :race :case :solution :message :session})

(defn- toolbar
  "Every action in one row. Those that need text open a form under it, one at a time.
  `source` is the inspector it is in, and `editor` what has the resource open."
  [_ _ _]
  (let [open (r/atom nil)]
    (fn [{:resource/keys [id kind state] :as entity} source editor]
      (let [closer? (and (has-detail kind) (not= :reader editor))
            button (fn [[k label does]]
                     ^{:key label}
                     [tool k label
                      (if (keyword? does)
                        {:aria-expanded (= does @open)
                         :on-click      #(swap! open (fn [now] (when (not= now does) does)))}
                        {:class    (when (#{:trash :kill} k) "danger")
                         :on-click #(if (vector? does) (dispatch! does) (command! does))})])
            own    (when (= :present state) (actions entity (some? (<sub [:emacs/summary]))))]
        [:div.tools
         [:div.toolbar
          (when closer?
            [tool :expand "Closer look, in a window of its own"
             ;; the reader goes by what is selected, which may be something else by now
             {:on-click #(run! dispatch! [[:link/cancel] [:resource/select id source] [:panel/detach :reader]])}])
          (map button own)
          (when (seq own) [:span.divider])
          (map button (cond-> [[:tag "Add tag" :tag]]
                        (not= :note kind) (conj [:note "Add a note" :note])
                        true              (conj [:link "Connect to…" :link])))]
         (when-let [k @open]
           ^{:key k} [form k entity #(reset! open nil)])]))))

(defn- where-line [{:keys [text]}]
  ;; cut off at the start: paths differ at the end
  [:p.where {:title text} [:bdi text]])

(defn- fact-chips [{:keys [states details lists]}]
  [:<>
   (when (or (seq states) (seq details))
     [:ul.chips
      (for [{:keys [key tone text title]} states]
        ^{:key key} [:li.state {:title title} [mark tone] text])
      (for [{:keys [key text title] k :icon} details]
        ^{:key key} [:li {:title (if title (str title ": " text) text)}
                     (when k [icon k])
                     [:span.text text]])])
   (for [{:keys [key tone items]} lists]
     ^{:key key}
     [:ul.chips.listed
      (for [item items
            :let [{:keys [text title]} (if (map? item) item {:text item :title item})]]
        ^{:key text} [:li {:title title} (when tone [mark tone]) [:span.text text]])])])

(defn- tags [id tags live?]
  (when (seq tags)
    [:ul.chips.tags {:aria-label "Tags"}
     (for [t (sort tags)]
       ^{:key t}
       [:li [icon :tag] [:span.text t]
        (when live?
          [:button.quiet {:aria-label (str "Remove tag " t)
                          :on-click   #(command! {:command/type :knowledge/untag
                                                  :resource/id id :tag t})} "×"])])]))

(def ^:private links-shown 8)

(defn- link-group [_ _ _ _]
  (let [all? (r/atom false)]
    (fn [id {:keys [out? rel total top]} live? source]
      [:section.link-group {:class (when (= 1 total) "single")}
       [:h2 [:span.arrow {:title (if out? "From this one" "To this one")} (if out? "→" "←")]
        " " rel (when (< 1 total) [:<> " " [:span.count total]])]
       [:ul.chips
        (for [{:keys [origin] {:keys [kind label state] other :id} :other}
              (if @all? top (take links-shown top))]
          ^{:key (str origin other)}
          [:li {:class [(when (= :user origin) "yours") (when (= :gone state) "gone")]}
           [:button.link {:title    (str (name kind) ": " label)
                          :on-click #(dispatch! [:resource/select other source])}
            [icon kind (get-in kinds/style [kind :color])]
            [:span.text label]]
           (when (and live? (= :user origin))
             [:button.quiet
              {:aria-label (str "Remove connection to " label)
               :on-click   #(command! {:command/type :knowledge/unrelate
                                       :from (if out? id other)
                                       :rel  rel
                                       :to   (if out? other id)})}
              "×"])])
        (cond
          (and (not @all?) (> total links-shown))
          [:li.more [:button.link {:aria-label (str "Show more of " rel)
                                   :on-click   #(reset! all? true)}
                     (str "+" (- total links-shown))]]
          (> total (count top))
          [:li.more (str "and " (- total (count top)) " more")])]])))

(defn- event-text [{:event/keys [type data]}]
  (case type
    :resource/observed     "Observed"
    :resource/removed      "Gone"
    :command/succeeded     (str "Ran " (subs (str (get-in data [:command :command/type])) 1))
    :command/failed        (str "Failed " (subs (str (get-in data [:command :command/type])) 1)
                                ": " (first (str/split-lines (:error data))))
    :knowledge/tagged      (str "Tagged “" (:tag data) "”")
    :knowledge/untagged    (str "Removed tag “" (:tag data) "”")
    :knowledge/related     (str "Connected as “" (:rel data) "”")
    :knowledge/unrelated   (str "Removed connection “" (:rel data) "”")
    :knowledge/note-added  "Note added"
    :knowledge/note-removed "Note deleted"
    :workspace/root-added   (str "Started watching " (:path data))
    :log/trimmed            "Older history trimmed"
    :workspace/root-removed (str "Stopped watching " (:path data))))

(defn- history
  "A mark per event, the latest last. Its text shows below while you point at it."
  [_]
  (let [pointed (r/atom nil)]
    (fn [events]
      (when (seq events)
        (let [{:event/keys [at] :as e} (or (some #(when (= @pointed (:event/seq %)) %) events)
                                           (first events))]
          [:section {:aria-label "History"}
           [:ol.history {:on-mouse-leave #(reset! pointed nil)}
            (for [{:event/keys [seq at] :as e} (reverse events)]
              ^{:key seq}
              [:li [:button {:aria-label     (str (event-text e) ", " (date-time-of at)
                                                  ". See the graph at this event")
                             :on-mouse-enter #(reset! pointed seq)
                             :on-focus       #(reset! pointed seq)
                             :on-blur        #(reset! pointed nil)
                             :on-click       #(dispatch! [:timeline/seek-event seq])}
                    [mark (facts/event-tone e)]]])]
           [:p.muted.event {:title (date-time-of at)}
            (event-text e) " · " (facts/ago at (js/Date.now))]])))))

(defn- colored
  "Git's own output, with its letters and plus and minus signs in color."
  [kind text]
  (for [[n line] (map-indexed vector (str/split-lines text))]
    ^{:key n}
    [:<>
     (case kind
       :repo   [:span {:class (name (facts/line-tone line))} line]
       :commit (if-let [[_ file added removed] (re-matches #"( .* \|\s+\d+ )(\+*)(-*)" line)]
                 [:<> file [:span.ok added] [:span.bad removed]]
                 line))
     "\n"]))

(defn- inspection [kind {:keys [text]}]
  (when (seq text)
    [:pre {:tab-index 0 :aria-label "Right now"}
     (if (#{:repo :commit} kind) (colored kind text) text)]))

(defn- detail
  "What it is right now: the text in an editor, the review, or what a command said. `who`
  shows it, and `owner` is the one that may edit it: two would overwrite each other."
  [who owner {:resource/keys [id kind label] :file/keys [path modified] :github/keys [file]}]
  (let [{:keys [text error look version read-only draft] :as found} (<sub [:inspection id])]
    (cond
      (not (has-detail kind)) nil
      (not= id (:id found))   [:p.muted {:role "status"} "Loading…"]
      error                   [:p.problem error]
      (and text version (not read-only) (not= who owner))
      [:p.muted (str "It is open to edit in " (if (= :documents owner) "Documents" (inspectors/title owner)) ".")]
      look                    ^{:key id} [review/look id look]
      (and text (or version read-only))
      [:<>
       (when-let [copy (:copy found)] [:p.muted (str "As it is in the worktree: " copy)])
       [editor {:id id :name (or path file label) :text text :version version
               :read-only read-only :modified modified :draft draft}]]
      :else [inspection kind found])))

(defn- problem-line [{:keys [severity cause circle]}]
  [:div.trouble {:class (name severity)}
   [mark (if (= :failing severity) :bad :warn)]
   [:p cause
    (when (seq circle)
      (str ". This one needs, and is needed by, " (str/join ", " circle) "."))]])

(defn- title [{:resource/keys [kind label]} where buttons]
  [:div
   [:header
    [:span.kind {:title (name kind)} [icon kind (get-in kinds/style [kind :color])]]
    [:h1 label]
    buttons]
   (for [line where] ^{:key (:key line)} [where-line line])])

(defn- resource [who {:keys [id live? entity problem links editor] :as shown}]
  (let [source (inspectors/panel who)
        {:resource/keys [kind label state] :note/keys [text] :process/keys [zombie?]} entity]
    [:aside.inspector {:aria-label (inspectors/title who)}
     [ties/of-inspector who true]
     (if-not kind
       [:p.muted "This resource isn't in the graph at this point."]
       (let [{:keys [where] :as said} (facts/facts entity (js/Date.now))]
         [:<>
          [title entity where]
          (when live? [toolbar entity source editor])
          (when (= :gone state)
            [:p.muted "Gone, or no longer watched. Kept because of what you recorded about it."])
          (when problem [problem-line problem])
          (when (= :missing kind)
            [:p "This folder is gone, but the containers below still mount it. Docker may have put an empty folder in its place."])
          (when zombie?
            [:p.muted "It has already ended, so signals do nothing. It goes away when its parent, listed below, collects it or ends."])
          (when text [:p.note text])
          [fact-chips said]
          [tags id (:resource/tags entity) live?]
          (when (and live? (not= :reader editor))
            [:div.detail [detail who editor entity]])
          (for [{:keys [out? rel] :as group} links]
            ^{:key (str out? rel)} [link-group id group live? source])
          [history (:history shown)]]))]))

(defn inspector
  "One of them, by number. It knows no graph: it shows what the main process says it does."
  [who]
  (if-let [shown (<sub [:inspector who])]
    ;; keyed, so half-typed text never carries over to another resource
    ^{:key (:id shown)} [resource who shown]
    ;; beside the graph it only takes up room when there is something to show
    (when (contains? (<sub [:detached]) (inspectors/panel who))
      [:aside.inspector {:aria-label (inspectors/title who)}
       [ties/of-inspector who false]
       [:p.muted "Click something in a view it takes from to see it here."]])))

;; --- in a window of its own: a closer look ------------------------------------

(defn- reader []
  (let [{:keys [live? entity problem editor]} (<sub [:inspector :reader])
        {:resource/keys [kind]} entity]
    [:aside.reader
     (if-not (and kind live? (has-detail kind))
       [:p.muted (if (or (nil? kind) live?)
                   "Select a file, or something on GitHub, to take a closer look at it here."
                   "This shows things as they are now. Return to now on the timeline to use it.")]
       (let [{:keys [where] :as said} (facts/facts entity (js/Date.now))]
         [:<>
          [:div.about
           [title entity where
            (when (:github/url entity)
              [tool :open "Open on GitHub"
               {:on-click #(command! {:command/type :github/open :resource/id (:resource/id entity)})}])]
           (when problem [problem-line problem])
           [fact-chips said]]
          [:div.detail [detail :reader (or editor :reader) entity]]]))]))

(defn look
  "At what isn't a file, in a window that an agent opened."
  [{:keys [entity problem]}]
  (if-not (:resource/kind entity)
    [:p.muted "This isn't on the graph now."]
    (let [{:keys [where] :as said} (facts/facts entity (js/Date.now))]
      [:aside.reader
       [:div.about [title entity where] (when problem [problem-line problem]) [fact-chips said]]
       [:div.detail [detail :reader :reader entity]]])))

;; --- bottom: time ------------------------------------------------------------

(defn- growing
  "In place of the timeline while only a part of the graph is there."
  [{:keys [what done of shown]}]
  [:footer.timeline
   [:progress (cond-> {:aria-label what} (and done of) (assoc :max of :value done))]
   [:div.timeline-text
    [:span.grow what]
    [:span.count (if (and shown (pos? shown))
                   (str (.toLocaleString shown "en") " things are here so far")
                   "The first things will be here soon")]
    [detach-button :timeline]]])

(defn- timeline []
  (r/with-let [draft (r/atom nil) ; where you are dragging to, ahead of the main process
               settle! #(reset! draft nil)]
    (when-let [{:keys [start total shown past? event] now :growing} (<sub [:timeline])]
     (if now
      [growing now]
      [:footer.timeline {:class (when past? "past")}
       [:input {:type          "range"
                :min           start
                :max           (max start total)
                :value         (or @draft (max start shown))
                :disabled      (<= total start)
                :aria-label    "Point in time"
                :on-pointer-up settle!
                :on-key-up     settle!
                :on-blur       settle!
                :on-change     #(let [n (js/parseInt (.. % -target -value) 10)]
                                  (reset! draft n)
                                  (dispatch! (if (>= n total) [:timeline/live] [:timeline/seek n])))}]
       [:div.timeline-text
        [:span.grow
         (when event
           (str (date-time-of (:event/at event)) "  " (event-text event)
                (when-let [l (:resource/label (:event/data event))] (str " " l))))]
        [:span.count (str shown " of " total " events")]
        (when past?
          [:button {:on-click #(dispatch! [:timeline/live])} "Return to now"])
        [detach-button :timeline]]]))))

;; --- anywhere ----------------------------------------------------------------

(defn banner []
  (if-let [{:keys [rel]} (<sub [:linking])]
    [:div.banner {:role "status"}
     (str "Click what it should connect to as “" rel "”")
     [:button {:on-click #(dispatch! [:link/cancel])} "Cancel"]]
    (when-let [{:keys [text error?]} (<sub [:toast])]
      [:div.banner {:role "alert" :class (when error? "error")}
       [:span text]
       [:button {:on-click #(dispatch! [:toast/dismiss])} "Dismiss"]])))

(defn empty-state []
  (let [roots (<sub [:roots])]
    (when (and roots (empty? roots) (<sub [:live?]))
      [:div.empty
       [:p "Add a folder to see its files and repositories, and which processes and containers use them."]
       [:button.primary {:on-click #(command! {:command/type :workspace/add-root})} "Add folder…"]])))

(def panels {:desktop desktop/panel :emacs emacs/panel :documents documents/panel :discord discord/panel :activity activity/panel :race race/panel :layout playground/panel :sidebar sidebar :timeline timeline :reader reader})
