(ns akashi.renderer.discord
  "What the bot can read on Discord: servers and channels on the left, and beside them the
  messages, the newest first, or a graph of what those lead to."
  (:require [akashi.renderer.facts :as facts]
            [akashi.renderer.graph :as graph]
            [akashi.renderer.icons :refer [icon]]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.ties :as ties]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn- number [n] (.toLocaleString (or n 0)))
(defn- percent [x] (str (js/Math.floor (* 100 x)) "%"))
(defn- go! [id] (dispatch! [:discord/go id]))
(defn- select! [id] (dispatch! [:resource/select id :discord]))
(defn- command! [type id & {:as more}] (dispatch! [:command/run (merge {:command/type type :resource/id id} more)]))

(defn section []
  (let [{{:keys [messages channels read]} :totals} (<sub [:discord/view])
        {:keys [state]} (:discord (<sub [:status]))]
    [:section
     [:h2.with-button [:span.grow "Discord"] [detach-button :discord]]
     [:p.muted (cond (= :reading state)      (str "Reading the history: " (number messages) " messages, " (percent read))
                     (= :unavailable state)  "Can't be read now. Open it to see why."
                     (pos? (or channels 0))  (str (number messages) " messages in " channels " channels")
                     (= :off state)          "Set DISCORD_BOT_TOKEN before you start Akashi to read it."
                     :else                   "Nothing read yet.")]]))

;; --- where -------------------------------------------------------------------

(defn- channel-row [{:keys [id name type n read refused? threads]} at]
  [:li
   [:button.row {:class    [(when (= id at) "selected") (when refused? "shut")]
                 :title    (cond refused?   "The bot isn't let in"
                                 (< read 1) (str "Read back " (percent read) " of the way"))
                 :on-click #(go! (str "discord:channel:" id))}
    [icon (if (#{10 11 12} type) :thread :channel)]
    [:span.row-text.grow name]
    (when (and (not refused?) (< read 1)) [:span.part {:aria-hidden true} [:i {:style {:width (percent read)}}]])
    [:span.count (when-not refused? (number n))]]
   (when (seq threads)
     [:details {:open (boolean (some #(= at (:id %)) threads))}
      [:summary.muted (str (count threads) (if (= 1 (count threads)) " thread" " threads"))]
      [:ul (for [t threads] ^{:key (:id t)} [channel-row t at])]])])

(defn- places [servers {:keys [server channel]}]
  [:nav.places {:aria-label "Servers and channels"}
   [:button.row {:class (when-not server "selected") :on-click #(go! nil)} [icon :server] "All servers"]
   (for [{:keys [id name channels]} servers
         :let [threads (group-by :parent (filter :parent channels))]]
     ^{:key id}
     [:section
      [:button.row.server {:class (when (and (= id server) (nil? channel)) "selected") :on-click #(go! (str "discord:server:" id))}
       [icon :server (get-in kinds/style [:server :color])] [:strong.row-text name]]
      (for [[category all] (sort-by (comp some? key) (group-by :category (remove :parent channels)))]
        ^{:key (str category)}
        [:<> (when category [:h2 category])
         [:ul (for [c all] ^{:key (:id c)} [channel-row (assoc c :threads (threads (:id c))) channel])]])])])

;; --- messages ----------------------------------------------------------------

(defn- link-chip [message {:keys [url text node]}]
  (if-let [{:keys [id kind label]} node]
    [:button.chip {:title (str (or text url) "\nShow it on the graph") :on-click #(select! id)}
     [icon kind (get-in kinds/style [kind :color])] [:span.row-text label]]
    [:button.chip.away {:title (str url "\nOpen in your browser") :on-click #(command! :github/open-link message :url url)}
     [icon :open] [:span.row-text (or text (str/replace url #"(?i)^https?://(www\.)?" ""))]]))

(defn- message-view [_ _ _]
  (let [el (atom nil)]
    (r/create-class
     {:display-name "discord-message"
      :component-did-mount (fn [this] (when (:here? (r/props this)) (some-> ^js @el (.scrollIntoView #js {:block "center"}))))
      :reagent-render
      (fn [{:keys [here? place?]} {:keys [id name bot? at text files links known? channel in reply]}]
        (let [node (str "discord:message:" id)]
          [:li.message {:ref #(when % (reset! el %)) :class (when here? "here")}
           [:header
            [:strong name] (when bot? [:span.muted "bot"])
            (when place? [:button.link.muted {:on-click #(go! (str "discord:channel:" channel))} "#" in])
            [:time.count {:title (.toLocaleString (js/Date. at))} (facts/ago at (js/Date.now))]
            (when reply [:button.link.muted {:on-click #(go! (str "discord:message:" reply))} "↩ reply"])
            [:span.grow]
            (when known? [:button.tool {:title "Show it on the graph" :aria-label "Show it on the graph" :on-click #(select! node)} [icon :around]])
            [:button.tool {:title "Open in Discord" :aria-label "Open in Discord" :on-click #(command! :discord/open node)} [icon :open]]]
           (when-not (str/blank? text) [:p text])
           (when (or (seq files) (seq links))
             [:div.chips
              (for [{:keys [id name size node]} files]
                ^{:key id} [:button.chip {:title (str name ", " (facts/size size) "\nOpen it in your browser") :on-click #(command! :discord/open-file node)}
                            [icon :attachment (get-in kinds/style [:attachment :color])] [:span.row-text name] [:span.count (facts/size size)]])
              (for [[n link] (map-indexed vector links)] ^{:key n} [link-chip node link])])]))})))

(def ^:private page 60)

(defn- messages
  "`asked` as messages/found takes it. Another question starts from the top again."
  [_]
  (r/with-let [limit (r/atom page) last-one (atom nil)]
    (fn [{:keys [around channel] :as asked}]
      (let [found (<sub [:discord/messages (assoc asked :limit @limit)])
            {:keys [all more? later?]} (or found @last-one)] ; while more of it is on its way
        (when found (reset! last-one found))
        [:div.messages
         (when later? [:p.notice [:button {:on-click #(go! (str "discord:channel:" channel))} "Show the newest"]])
         (cond (nil? all)   [:p.muted {:role "status"} "Loading…"]
               (empty? all) [:p.muted "No messages like that so far."])
         [:ol (for [{:keys [id channel] :as m} all]
                ^{:key id} [message-view {:here? (= id around) :place? (not= channel (:channel asked))} m])]
         (when (and more? (< @limit 500)) [:button {:on-click #(swap! limit + page)} "Show older"])]))))

;; --- together ----------------------------------------------------------------

(def ^:private sorts [[nil "Everything"] [:github "GitHub" :github] [:files "Files" :files] [:links "Links" :links]])

(defn- progress [{:keys [read done channels messages refused]}]
  [:p.notice {:role "status"}
   [:progress {:value read :max 1}]
   (str " Reading the history in the background: " (number messages) " messages so far, " done " of " channels " channels complete"
        (when (pos? refused) (str ", " refused " closed to the bot")))])

(defn panel []
  (r/with-let [only (r/atom nil) text (r/atom "") graph? (r/atom false)]
    (let [{:keys [servers totals at visit] :as view} (<sub [:discord/view])
          {:keys [state detail]} (:discord (<sub [:status]))
          {:keys [server channel message]} at
          asked (cond-> {:server server :channel channel :only @only :text @text}
                  (and message (nil? @only) (str/blank? @text)) (assoc :around message))]
      [:aside.desktop.discord
       [:header.bar-above
        [:h1 "Discord"]
        [:div.toolbar {:role "group" :aria-label "Show"}
         (for [[k label total] sorts]
           ^{:key label} [:button {:aria-pressed (and (not @graph?) (= k @only)) :on-click #(do (reset! only k) (reset! graph? false))}
                          label (when total [:<> " " [:span.count (number (total totals))]])])
         [:button {:aria-pressed @graph? :on-click #(swap! graph? not)} "Graph"]]
        [:input {:type "search" :placeholder "Find in messages and file names" :aria-label "Find in messages and file names"
                 :value @text :on-change #(do (reset! text (.. % -target -value)) (reset! graph? false))}]
        [:span.grow]
        [ties/of-view :discord]]
       (case state
         :unavailable [:p.notice.problem detail]
         :reading     [progress totals]
         :off         [:p.notice "DISCORD_BOT_TOKEN isn't set, so nothing new is read. Start Akashi from where it is."]
         nil)
       (if (nil? view)
         [:p.muted {:role "status"} "Loading…"]
         [:div.with-places
          [places servers at]
          (if @graph?
            [:div.discord-graph [graph/about "discord" {:source :discord :name "Graph of Discord" :selected (<sub [:selected])
                                                 :choose #(dispatch! [:discord/choose %])
                                                 :here "What is selected" :all "All of it"}]]
            ^{:key (pr-str [(dissoc asked :text) visit])} [messages asked])])])))
