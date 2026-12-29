(ns akashi.renderer.views
  (:require [akashi.renderer.graph :as graph]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(defn- <sub [q] @(rf/subscribe q))
(defn- command! [command] (rf/dispatch [:command/run command]))

(defn- time-of [ms] (.toLocaleTimeString (js/Date. ms)))
(defn- date-time-of [ms] (.toLocaleString (js/Date. ms)))

(defn- dot [kind]
  [:span.dot {:style {:background (get-in graph/kind-style [kind :color])}}])

;; --- left: what is in the graph ----------------------------------------------

(def ^:private kind-order
  [:directory :file :process :repo :branch :commit :container :image :missing
   :project :package :namespace
   :github-repo :issue :pull-request :comment :review :workflow :run :runner :alert :note])

(def ^:private presets
  [["Only dependencies" #{:project :package :namespace}]
   ["Only GitHub" #{:repo :github-repo :issue :pull-request :comment :review
                    :workflow :run :runner :alert}]])

(defn- kinds []
  (let [counts (<sub [:kind-counts])
        hidden (<sub [:hidden-kinds])]
    [:section
     [:h2 "Show"]
     [:div.actions
      (for [[label shown] presets
            :let [others (remove shown kind-order)
                  only?  (= hidden (set others))]]
        ^{:key label}
        [:button {:aria-pressed only?
                  :on-click     #(rf/dispatch [:filter/hide (when-not only? others)])}
         (if only? "Show everything" label)])]
     [:ul.kinds
      (for [k kind-order]
        ^{:key k}
        [:li
         [:label
          [:input {:type      "checkbox"
                   :checked   (not (hidden k))
                   :on-change #(rf/dispatch [:filter/toggle-kind k])}]
          [dot k]
          [:span.grow (get-in graph/kind-style [k :label])]
          [:span.count (get counts k 0)]]])]]))

(defn- basename [p] (last (remove str/blank? (str/split p #"[/\\]"))))

(defn- roots []
  (let [status (<sub [:status])
        live?  (<sub [:live?])]
    [:section
     [:h2 "Workspace"]
     [:ul.roots
      (for [root (<sub [:roots])]
        ^{:key root}
        [:li
         [:button.link.grow {:title    root
                             :on-click #(rf/dispatch [:resource/select (str "file:" root)])}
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
     (for [[k label] [[:docker "Docker"] [:processes "Processes"] [:github "GitHub"]]
           :let [{:keys [state detail]} (status k)]
           :when (= :unavailable state)]
       ^{:key k}
       [:p.problem {:title detail} (str label " can't be reached, so its part of the graph may be out of date.")])]))

(defn- new-note []
  (let [text (r/atom "")]
    (fn [about]
      [:form.stack
       {:on-submit (fn [e]
                     (.preventDefault e)
                     (when-not (str/blank? @text)
                       (command! (cond-> {:command/type :knowledge/add-note :text @text}
                               about (assoc :about about)))
                       (reset! text "")))}
       [:textarea {:rows        3
                   :aria-label  "Note"
                   :placeholder (if about "What do you know about this?" "An idea, a question, a decision")
                   :value       @text
                   :on-change   #(reset! text (.. % -target -value))}]
       [:button {:type "submit"} "Add note"]])))

(defn- search-results []
  (when-let [matches (<sub [:matches])]
    [:section
     [:h2 (str (count matches) (if (= 1 (count matches)) " match" " matches"))]
     [:ul.links
      (for [{:keys [id kind label]} (take 40 (sort-by :label (vals matches)))]
        ^{:key id}
        [:li [:button.link {:on-click #(rf/dispatch [:resource/select id])} [dot kind] label]])]]))

(defn- problem-group [k {:keys [title failing ids]}]
  (let [open? (= [k title] (<sub [:focus]))
        all   (<sub [:problems])]
    [:li
     [:button.link.group {:aria-expanded open?
                          :title         title
                          :on-click      #(rf/dispatch [:problems/focus [k title]])}
      [:span.dot.ring {:style {:border-color (graph/problem-color
                                              (if (pos? failing) :failing :stopped))}}]
      [:span.group-title title]
      [:span.count (count ids)]]
     (when open?
       [:ul.links.members
        (for [{:keys [id label project cause]} (sort-by :label (map all ids))]
          ^{:key id}
          [:li [:button.link {:title    (if (= k :cause) (or project label) cause)
                              :on-click #(rf/dispatch [:resource/select id])}
                label]])])]))

(defn- problems []
  (let [causes   (<sub [:problems/by-cause])
        folders  (<sub [:problems/by-folder])
        projects (<sub [:problems/by-project])
        failing  (reduce + (map :failing causes))]
    (when (seq causes)
      [:section.problems
       [:h2 (if (pos? failing) (str "Problems, " failing " failing now") "Problems")]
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
   [:h1 "Akashi"]
   [:input {:type        "search"
            :aria-label  "Search names and tags"
            :placeholder "Search names and tags"
            :value       (<sub [:search])
            :on-change   #(rf/dispatch-sync [:filter/search (.. % -target -value)])}]
   [search-results]
   [problems]
   [roots]
   [kinds]
   [adapter-problems]
   (when (<sub [:live?])
     [:section [:h2 "New note"] [new-note nil]])])

;; --- right: one resource -----------------------------------------------------

(defn- action [label command]
  [:button {:on-click #(command! command)} label])

(defn- prompt-form
  "A one-line input that turns its text into an event. The button is never
  disabled: that would swallow an Enter pressed before the next render."
  [{:keys [initial]} _]
  (let [text (r/atom (or initial ""))]
    (fn [{:keys [button placeholder]} ->event]
      [:form.inline
       {:on-submit (fn [e]
                     (.preventDefault e)
                     (when-not (str/blank? @text)
                       (rf/dispatch (->event (str/trim @text)))
                       (when-not initial (reset! text ""))))}
       [:input {:type        "text"
                :aria-label  placeholder
                :placeholder placeholder
                :value       @text
                :on-change   #(reset! text (.. % -target -value))}]
       [:button {:type "submit"} button]])))

(defn- actions [{:resource/keys [id kind label] :docker/keys [status] :git/keys [current?]
                 :process/keys [zombie?] :github/keys [url]}]
  (let [cmd (fn [type & {:as more}] (merge {:command/type type :resource/id id} more))
        run (fn [type k] #(vector :command/run (cmd type k %)))]
    (case kind
      (:file :directory)
      [:<>
       [:div.actions
        [action "Open" (cmd :file/open)]
        [action "Show in folder" (cmd :file/reveal)]
        [action "Move to trash" (cmd :file/trash)]]
       [prompt-form {:button "Rename" :placeholder "New name" :initial label} (run :file/rename :name)]]

      :process
      (if zombie?
        [:p.muted "It has already ended, so signals do nothing. It goes away when its parent, listed under Connections, collects it or ends."]
        [:div.actions
         [action "Terminate" (cmd :process/signal :signal "SIGTERM")]
         [action "Kill" (cmd :process/signal :signal "SIGKILL")]
         [action "Pause" (cmd :process/signal :signal "SIGSTOP")]
         [action "Resume" (cmd :process/signal :signal "SIGCONT")]])

      :repo
      [:<>
       [:div.actions
        [action "Stage all" (cmd :git/stage-all)]
        [action "Fetch" (cmd :git/fetch)]]
       [prompt-form {:button "Commit" :placeholder "Commit message"} (run :git/commit :message)]]

      :branch
      (when-not current?
        [:div.actions [action "Switch to branch" (cmd :git/switch)]])

      :container
      [:div.actions
       (case status
         ;; restarting: a crash loop, which only Stop can end
         ("running" "restarting" "paused")
         [:<>
          [action "Stop" (cmd :docker/stop)]
          [action "Restart" (cmd :docker/restart)]]
         "removing" nil
         [:<>
          [action "Start" (cmd :docker/start)]
          [action "Remove" (cmd :docker/remove)]])]

      (:github-repo :issue :pull-request :comment :review :workflow :run :alert)
      (when url
        [:div.actions [action "Open on GitHub" (cmd :github/open)]])

      :note
      [:div.actions [action "Delete note" (cmd :knowledge/remove-note)]]

      nil)))

(defn- format-attr [k v]
  (case k
    (:file/modified :git/committed :github/created) (date-time-of v)
    (:docker/lost-mounts :docker/lost-folders :git/conflicts
     :github/labels :github/not-shown) (str/join "\n" v)
    :project/duplicates (str/join "\n" (map #(str/replace % #"^package:npm:" "") v))
    :file/size (str (.toLocaleString v) " bytes")
    (str v)))

(defn- attributes [entity]
  [:dl
   (for [[k v] (sort-by key entity)
         :when (not (#{"resource" "note" "db"} (namespace k)))
         :when (not (#{:github/node :github/run} k))]
     ^{:key k}
     [:<> [:dt (-> (name k) (str/replace #"\?$" "") (str/replace "-" " "))] [:dd (format-attr k v)]])])

(defn- tags [id tags live?]
  [:section
   [:h2 "Tags"]
   (when (seq tags)
     [:ul.tags
      (for [t (sort tags)]
        ^{:key t}
        [:li t
         (when live?
           [:button.quiet {:aria-label (str "Remove tag " t)
                           :on-click   #(command! {:command/type :knowledge/untag
                                               :resource/id id :tag t})} "×"])])])
   (when live?
     [prompt-form {:button "Add tag" :placeholder "New tag"}
      (fn [t] [:command/run {:command/type :knowledge/tag :resource/id id :tag t}])])])

(defn- links [id live?]
  (let [all (<sub [:resource/links id])]
    [:section
     [:h2 "Connections"]
     [:ul.links
      (for [{:keys [out? rel origin other]} (take 100 all)]
        ^{:key (str out? rel origin (:id other))}
        [:li
         [:span.rel (if out? (str rel " →") (str "← " rel))]
         [:button.link.grow {:title    (:label other)
                             :on-click #(rf/dispatch [:resource/select (:id other)])}
          [dot (:kind other)] (:label other)]
         (when (and live? (= :user origin))
           [:button.quiet
            {:aria-label (str "Remove connection to " (:label other))
             :on-click   #(command! {:command/type :knowledge/unrelate
                                 :from (if out? id (:id other))
                                 :rel  rel
                                 :to   (if out? (:id other) id)})}
            "×"])])]
     (when (> (count all) 100)
       [:p.muted (str "and " (- (count all) 100) " more")])
     (when live?
       [prompt-form {:button "Connect…" :placeholder "Relation, like “depends on”"}
        (fn [rel] [:link/start id rel])])]))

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

(defn- history [id]
  [:section
   [:h2 "History"]
   [:ol.history
    (for [{:event/keys [seq at] :as e} (<sub [:resource/history id])]
      ^{:key seq}
      [:li [:button.link {:title    (str "See the graph at event " seq)
                          :on-click #(rf/dispatch [:timeline/seek-event seq])}
            [:time (time-of at)] (event-text e)]])]])

(defn- inspection []
  (when-let [{:keys [text error]} (<sub [:inspection])]
    (cond
      error [:p.problem error]
      (seq text) [:section [:h2 "Now"] [:pre {:tab-index 0} text]])))

(defn- inspector []
  (when-let [id (<sub [:selected])]
    (let [entity (<sub [:resource/entity id])
          live?  (<sub [:live?])
          {:resource/keys [kind label state] :note/keys [text]} entity]
      ;; keyed, so half-typed text never carries over to another resource
      ^{:key id}
      [:aside.inspector
       (if-not kind
         [:p.muted "This resource isn't in the graph at this point."]
         [:<>
          [:header
           [:h1 [dot kind] label]
           [:button.quiet {:aria-label "Close" :on-click #(rf/dispatch [:resource/select nil])} "×"]]
          (when (= :gone state)
            [:p.problem "Gone, or no longer watched. Kept because of what you recorded about it."])
          (when-let [{:keys [severity cause circle]} (get (<sub [:problems]) id)]
            [:<>
             [:p {:class (if (= :failing severity) "problem" "warn")} cause]
             (when circle
               [:p "This one needs, and is needed by, "
                (str/join ", " (sort (map (comp :label (<sub [:nodes-by-id])) (disj circle id)))) "."])])
          (when (= :missing kind)
            [:p "This folder is gone, but the containers below still mount it. Docker may have put an empty folder in its place."])
          (when text [:p.note text])
          (when (and live? (= :present state)) [actions entity])
          [attributes entity]
          (when live? [inspection])
          [tags id (:resource/tags entity) live?]
          (when (and live? (not= :note kind))
            [:section [:h2 "Add a note"] [new-note id]])
          [links id live?]
          [history id]])])))

;; --- bottom: time ------------------------------------------------------------

(defn- timeline []
  (let [events (<sub [:events])
        cursor (<sub [:cursor])
        total  (count events)
        start  (max 1 (<sub [:earliest]))
        shown  (or cursor total)
        event  (when (pos? shown) (nth events (dec shown)))]
    [:footer.timeline {:class (when cursor "past")}
     [:input {:type       "range"
              :min        start
              :max        (max start total)
              :value      (max start shown)
              :disabled   (<= total start)
              :aria-label "Point in time"
              :on-change  #(let [n (js/parseInt (.. % -target -value) 10)]
                             (rf/dispatch-sync (if (= n total) [:timeline/live] [:timeline/seek n])))}]
     [:div.timeline-text
      [:span.grow
       (when event
         (str (date-time-of (:event/at event)) "  " (event-text event)
              (when-let [l (:resource/label (:event/data event))] (str " " l))))]
      [:span.count (str shown " of " total " events")]
      (when cursor
        [:button {:on-click #(rf/dispatch [:timeline/live])} "Return to now"])]]))

;; --- root --------------------------------------------------------------------

(defn- banner []
  (if-let [{:keys [rel]} (<sub [:linking])]
    [:div.banner {:role "status"}
     (str "Click what it should connect to as “" rel "”")
     [:button {:on-click #(rf/dispatch [:link/cancel])} "Cancel"]]
    (when-let [{:keys [text error?]} (<sub [:toast])]
      [:div.banner {:role "alert" :class (when error? "error")}
       [:span text]
       [:button {:on-click #(rf/dispatch [:toast/dismiss])} "Dismiss"]])))

(defn- empty-state []
  (when (and (<sub [:loaded?]) (<sub [:live?]) (empty? (<sub [:roots])))
    [:div.empty
     [:p "Add a folder to see its files and repositories, and which processes and containers use them."]
     [:button.primary {:on-click #(command! {:command/type :workspace/add-root})} "Add folder…"]]))

(defn app []
  [:div.app
   [sidebar]
   [:main
    [graph/view]
    [empty-state]
    [banner]
    [timeline]]
   [inspector]])
