(ns akashi.main.discord
  "What a bot can read on Discord, with the token in DISCORD_BOT_TOKEN. Only reads. The whole
  history is read in the background, a page at a time and no quicker than Discord allows, into
  messages.cljs. On the graph are the servers and channels, and of the messages those that link to
  something or come with a file. What people wrote is never in the log."
  (:require [akashi.main.address :as address]
            [akashi.main.documents :as documents]
            [akashi.main.github :as github]
            [akashi.main.messages :as messages]
            [akashi.main.store :as store]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn- one-by-one [f xs]
  (reduce (fn [before x] (.then before #(f x))) (js/Promise.resolve) xs))

;; --- asking Discord ----------------------------------------------------------

(def ^:private base "https://discord.com/api/v10")

(defn- wait [ms] (js/Promise. (fn [resolve] (if (pos? ms) (js/setTimeout resolve ms) (resolve)))))

(defn client
  "Gives a function that asks for a path, and resolves to {:found data} or, when the bot isn't
  let in, to {:refused status}. Waits its turn: Discord says how many more requests of a kind
  it takes, and a bot that goes on regardless is shut out. `route` is that kind. A token that
  isn't accepted rejects with :rejected?."
  ([token] (client token {}))
  ([token {get-it :fetch wait-for :wait}]
   ;; a local called fetch would hide that of JavaScript from itself
   (let [get-it   (or get-it js/fetch)
         wait-for (or wait-for wait)
         free-at (atom {}) ; {route ms}, and :all for every one of them
         hold!   (fn [k seconds] (swap! free-at update k (fnil max 0) (+ (js/Date.now) (* 1000 seconds))))]
     (fn [route p]
       (letfn [(attempt [failed]
                 (let [at (max (get @free-at route 0) (get @free-at :all 0))]
                   (-> (wait-for (- at (js/Date.now)))
                       (.then #(get-it (str base p) #js {:headers #js {"Authorization" (str "Bot " token)
                                                                      "User-Agent"    "DiscordBot (https://example.com, 1.0)"}
                                                        :signal  (js/AbortSignal.timeout 30000)}))
                       (.then #(answered % failed)))))
               (again [failed seconds]
                 (if (< failed 5)
                   (.then (wait-for (* 1000 seconds)) #(attempt (inc failed)))
                   (throw (js/Error. "Discord keeps failing. It is asked again later."))))
               (answered [^js res failed]
                 (let [header #(.get (.-headers res) %) status (.-status res)]
                   (when (= "0" (header "x-ratelimit-remaining"))
                     (hold! route (js/Number (or (header "x-ratelimit-reset-after") 1))))
                   (cond
                     (= 200 status) (.then (.json res) (fn [data] {:found (js->clj data :keywordize-keys true)}))
                     (= 401 status) (throw (ex-info "Discord doesn't accept the token in DISCORD_BOT_TOKEN. It may have been reset." {:rejected? true}))
                     (#{403 404} status) {:refused status}
                     (= 429 status) (-> (.json res)
                                        (.catch (fn [_] #js {}))
                                        (.then (fn [^js data]
                                                 (let [seconds (or (unchecked-get data "retry_after") 5)]
                                                   (hold! (if (unchecked-get data "global") :all route) seconds)
                                                   (again failed 0)))))
                     (<= 500 status) (again failed (js/Math.pow 2 failed))
                     :else (throw (js/Error. (str "Discord answered " status))))))]
         (attempt 0))))))

;; --- what is in a message ----------------------------------------------------

(defn- addresses
  "The web addresses in a text, without what only stands behind them."
  [text]
  (for [url (re-seq #"(?i)https?://[^\s<>\"'`|\\]+" text)
        :let [url (str/replace url #"[.,;:!?*_~\]]+$" "")]]
    (if (str/includes? url "(") url (str/replace url #"\).*$" ""))))

(def ^:private not-on-graph
  "Addresses that let in whoever has them, files of Discord itself, which change all the time,
  and moving pictures."
  #"(?i)^https?://(([\w-]+\.)*(discord(app)?\.com/api/|discordapp\.(com|net)/|discord\.gg/|tenor\.com/|giphy\.com/)|discord(app)?\.com/invite/|hooks\.slack\.com/)")

(defn refs-of
  "Ids on the graph of what an address leads to."
  [url]
  (let [[_ to-channel to-message] (re-find #"(?i)^https?://(?:\w+\.)?discord(?:app)?\.com/channels/(?:\d+|@me)/(\d+)(?:/(\d+))?" url)
        [_ slug more]             (re-find #"(?i)^https?://(?:www\.)?github\.com/([\w-]+/[\w.-]+?)(?:\.git)?(/[^?#]*)?(?:[?#].*)?$" url)
        [_ sha]                   (re-find #"(?i)^/(?:commit|pull/\d+/commits)/([0-9a-f]{40})/?$" (or more ""))]
    (cond
      to-message                     [(str "discord:message:" to-message)]
      to-channel                     [(str "discord:channel:" to-channel)]
      (re-find not-on-graph url)     nil
      sha                            [(str "commit:" (str/lower-case slug) "#" (str/lower-case sha))]
      :else
      (let [ids (vec (address/graph-ids url))]
        ;; a run or a release is only a page to us, but still of a repository
        (cond-> ids
          (and slug (str/starts-with? (str (first ids)) "web:") (address/graph-ids (str "https://github.com/" slug)))
          (into (address/graph-ids (str "https://github.com/" slug))))))))

(defn- mentioned
  "Like owner/name#12."
  [text]
  (for [[whole slug n] (re-seq #"(?<![\w/.#-])([A-Za-z0-9][\w-]*/[\w.-]+)#(\d{1,9})(?!\w)" text)]
    {:url (str "https://github.com/" slug "/issues/" n) :text whole}))

(defn- readable
  "With names where Discord has ids."
  [text mentions channel-name]
  (let [names (into {} (map (juxt :id #(or (:global_name %) (:username %)))) mentions)]
    (-> text
        (str/replace #"<@!?(\d+)>" (fn [[_ id]] (str "@" (names id "someone"))))
        (str/replace #"<@&\d+>" "@role")
        (str/replace #"<#(\d+)>" (fn [[_ id]] (str "#" (or (channel-name id) "channel"))))
        (str/replace #"<a?(:\w+:)\d+>" "$1"))))

(defn parse
  "A message as Discord gives it, as what is kept of it. What a bot like that of GitHub says is in
  its embeds, and what was forwarded in snapshots."
  [{:keys [id author timestamp message_reference mentions message_snapshots] :as m} channel-name]
  (let [parts  (cons m (map :message message_snapshots))
        embeds (filter #(= "rich" (:type %)) (mapcat :embeds parts))
        text   (str/join "\n" (remove str/blank? (concat (map :content parts)
                                                         (mapcat (fn [{:keys [title description fields]}]
                                                                   (list* title description (mapcat (juxt :name :value) fields)))
                                                                 embeds))))
        found  (concat (for [url (concat (addresses text) (mapcat (juxt :url (comp :url :author)) embeds)) :when url] {:url url})
                       (mentioned text))
        links  (vec (vals (reduce (fn [all {:keys [url] :as link}]
                                    (if (contains? all url) all (assoc all url (assoc link :ids (vec (distinct (refs-of url)))))))
                                  (array-map) found)))]
    {:id      id
     :author  (:id author)
     :name    (or (:global_name author) (:username author) "someone")
     :bot?    (boolean (:bot author))
     :at      (js/Date.parse timestamp)
     :reply   (when (#{nil 0} (:type message_reference)) (:message_id message_reference))
     :text    (readable text (mapcat :mentions parts) channel-name)
     :files   (vec (for [{:keys [id filename size content_type]} (mapcat :attachments parts)]
                     {:id id :name filename :size size :type content_type}))
     :links   links
     :github? (boolean (some #(re-find #"^(issue|pr|github|github-file|commit):" %) (mapcat :ids links)))}))

;; --- what there is -----------------------------------------------------------

(def ^:private with-messages #{0 2 5 10 11 12 13})
(def ^:private with-threads #{0 5 15 16})
(def ^:private page "As many as Discord gives at once." 100)

(defn- found! [what {:keys [found refused]}]
  (if refused (throw (js/Error. (str "Discord doesn't let the bot see " what))) found))

(defn- all-guilds [ask]
  (letfn [(more [after so-far]
            (.then (ask :guilds (str "/users/@me/guilds?limit=200" (when after (str "&after=" after))))
                   (fn [answer]
                     (let [found (found! "its servers" answer) all (into so-far found)]
                       (if (= 200 (count found)) (more (:id (peek found)) all) all)))))]
    (more nil [])))

(defn- as-channel [guild categories {:keys [id name type position parent_id last_message_id]}]
  (let [thread? (#{10 11 12} type)]
    {:id id :guild guild :name (or name id) :type type :position position :last last_message_id
     :parent   (when thread? parent_id)
     :category (when-not thread? (categories parent_id))}))

(defn- list-guild! [ask {:keys [id] :as guild}]
  (messages/keep-guild! guild)
  (.then (js/Promise.all #js [(ask [:channels id] (str "/guilds/" id "/channels"))
                              (ask [:active id] (str "/guilds/" id "/threads/active"))])
         (fn [[listed active]]
           (let [all        (:found listed)
                 categories (into {} (comp (filter #(= 4 (:type %))) (map (juxt :id :name))) all)]
             (messages/keep-channels! (map #(as-channel id categories %)
                                           (concat (filter (comp (into with-messages with-threads) :type) all)
                                                   (:threads (:found active)))))))))

;; --- reading it --------------------------------------------------------------

(def ^:private day (* 24 60 60 1000))

(defn- shut?
  "Whether the bot wasn't let in lately. Its rights may change, so it tries again the next day."
  [{:keys [refused refused_at]}]
  (and refused (< (- (js/Date.now) refused_at) day)))

(defn next-page
  "What to ask for next of a channel: its :latest messages, those :newer than what was read, those
  :older, or nil when all was read."
  [{:keys [type last seen newest done] :as channel}]
  (let [news? (pos? (compare (or last "") (or seen "")))]
    (when (and (with-messages type) (not (shut? channel)))
      (cond (nil? newest)  (when news? :latest)
            news?          :newer
            (not= 1 done)  :older))))

(defn- read-page!
  "Asks for one page of a channel and saves it."
  [ask {:keys [id last newest oldest] :as channel}]
  (let [which (next-page channel)
        names (fn [id] (:name (messages/channel id)))]
    (.then (ask [:messages id] (str "/channels/" id "/messages?limit=" page
                                    (case which :latest "" :newer (str "&after=" (messages/bare newest)) :older (str "&before=" (messages/bare oldest)))))
           (fn [{:keys [found refused]}]
             (if refused
               (messages/refuse! id refused)
               (let [end? (< (count found) page)]
                 (messages/save! channel (map #(parse % names) found)
                                 (case which
                                   :latest {:done? end? :seen last}
                                   :newer  (when end? {:seen last})
                                   :older  {:done? end?}))))))))

(def ^:private archive-again (* 6 60 60 1000))

(defn- old-threads!
  "Finds the threads of a channel that were archived. The first time all of them, and later until
  it meets only those that are known: they come with the one archived last first."
  [ask {:keys [id guild type threads_done]}]
  (letfn [(more [sort before]
            (.then (ask [:archived id] (str "/channels/" id "/threads/archived/" sort "?limit=100" (when before (str "&before=" (js/encodeURIComponent before)))))
                   (fn [{:keys [found]}] ; the private ones only who manages threads may list
                     (let [{:keys [threads has_more]} found
                           known? (and (= 1 threads_done) (every? #(messages/channel (:id %)) threads))
                           before (get-in (last threads) [:thread_metadata :archive_timestamp])]
                       (when (seq threads) (messages/keep-channels! (map #(as-channel guild {} %) threads)))
                       (when (and has_more before (not known?)) (more sort before))))))]
    (-> (more "public" nil)
        (.then #(when (= 0 type) (more "private" nil)))
        (.then #(messages/threads-read! id true)))))

(def ^:private at-a-time "Channels. Each has its own limit, and five a second in all is far below that of all together." 3)

(defn- rank
  "News first, then channels of which nothing was read, and then where the least far back was read,
  so that all go back in time together."
  [{:keys [oldest] :as channel}]
  (case (next-page channel) :newer [0 ""] :latest [1 ""] [2 oldest]))

(defn- next-one [taken]
  (let [all (remove (comp taken :id) (messages/channels))]
    (or (some (fn [{:keys [type threads_at] :as c}]
                (when (and (with-threads type) (not (shut? c)) (< archive-again (- (js/Date.now) threads_at))) [:threads c]))
              all)
        (when-let [left (seq (filter next-page all))]
          ;; of those read equally far the one with the most recent messages
          [:page (reduce (fn [a b] (let [[i x] (rank a) [j y] (rank b)] (if (or (< j i) (and (= i j) (pos? (compare y x)))) b a))) left)]))))

(defn read-on!
  "Reads for about `ms`. Resolves to whether anything is left."
  [ask ms]
  (let [taken (atom #{}) end (+ (js/Date.now) ms)]
    (letfn [(work []
              (when (< (js/Date.now) end)
                (when-let [[what {:keys [id] :as channel}] (next-one @taken)]
                  (swap! taken conj id)
                  (-> (case what :threads (old-threads! ask channel) :page (read-page! ask channel))
                      (.finally #(swap! taken disj id))
                      (.then work)))))]
      (.then (js/Promise.all (into-array (repeatedly at-a-time #(.then (js/Promise.resolve) work))))
             (fn [_] (some? (next-one #{})))))))

;; --- on the graph ------------------------------------------------------------

(defn- server-id [id] (str "discord:server:" id))
(defn- channel-id [id] (str "discord:channel:" id))
(defn- message-id [id] (str "discord:message:" id))
(defn- member-id [id] (str "discord:member:" id))
(defn- url [& parts] (str "https://discord.com/channels/" (str/join "/" parts)))

(def ^:private sorts
  {0 "text" 2 "voice" 5 "announcements" 10 "thread" 11 "thread" 12 "private thread" 13 "stage" 15 "forum" 16 "media"})

(defn- describe-guild [{:keys [id name]}]
  (store/snapshot (server-id id) :server name {:discord/url (url id)} nil))

(defn- describe-channel [{:keys [id guild parent category name type]}]
  (store/snapshot (channel-id id) :channel (str "#" name)
                  {:discord/url (url guild id) :discord/sort (sorts type) :discord/category category}
                  [["in" (if parent (channel-id parent) (server-id guild))]]))

(defn- file-id [message {:keys [id]}] (str "discord:file:" message ":" id))

(defn- describe-file [{:keys [id channel guild name at]} {:keys [size type] :as file}]
  (store/snapshot (file-id id file) :attachment (:name file)
                  {:discord/url (url guild channel id) :discord/size size :discord/type type :discord/author name :discord/created at}
                  [["attached to" (message-id id)]]))

(defn- in-clones
  "A commit is on the graph by the clone it is in, if there is one."
  [clones id]
  (let [[_ slug sha] (re-matches #"commit:([^#]+/[^#]+)#([0-9a-f]{40})" id)]
    (or (seq (for [dir (clones slug)] (str "commit:" dir "#" sha))) [id])))

(defn- describe-message [clones channel-name {:keys [id channel guild author name bot? at reply files links]}]
  (store/snapshot (message-id id) :message (str name " in #" (channel-name channel))
                  {:discord/url (url guild channel id) :discord/author name :discord/created at
                   :discord/bot? (when bot? true) :discord/files (not-empty (mapv :name files))}
                  (concat [["in" (channel-id channel)] ["written by" (member-id author)]]
                          (when reply [["replies to" (message-id reply)]])
                          (for [id (mapcat :ids links), id (in-clones clones id)] ["mentions" id]))))

(defn- describe-link
  "What messages link to, if nobody else says what that is. An issue may turn out to be a pull request."
  [clones all id]
  (let [as-issue (address/same id)
        [_ slug sha] (re-matches #"commit:([^#]+/[^#]+)#([0-9a-f]{40})" id)]
    (cond
      (str/starts-with? id "discord:") nil
      sha (when-not (clones slug)
            [(store/snapshot id :commit (subs sha 0 7)
                             {:github/repo slug :github/url (str "https://github.com/" slug "/commit/" sha) :git/sha sha}
                             [["only in" (github/repo-id slug)]])
             (store/snapshot (github/repo-id slug) :github-repo slug {:github/repo slug :github/url (str "https://github.com/" slug)} nil)])
      (and (str/starts-with? id "issue:") (store/resource (str/replace id #"^issue:" "pr:"))) nil
      (and (str/starts-with? id "pr:") (contains? all as-issue) (nil? (store/resource id)))   nil
      :else (documents/elsewhere (:clones @documents/library) id))))

(defn- describe-links
  "Of `ids`, where `all` also has the other ids that the same links gave."
  ([clones ids] (describe-links clones ids ids))
  ([clones ids all]
   (let [all (set all)]
     (->> (mapcat #(describe-link clones all %) (distinct ids))
         (into {} (map (juxt :resource/id identity)))
         vals
         (store/unclaimed :discord)))))

(defonce ^{:doc "Goes up when the graph got more of it."} on-graph (r/atom 0))
(defonce ^:private mended (atom 0))

(def ^:private at-once "Messages. Each takes the graph about a millisecond, in which no window responds." 250)
(def ^:private mend-ms (* 10 60 1000))

(defn- tell! [snapshots gone]
  (when (seq (store/update! :discord snapshots gone)) (swap! on-graph inc)))

(defn mend!
  "Puts back what messages link to once whoever else reported it no longer does, and takes away the
  issues that are known to be pull requests by now."
  [clones]
  (let [refs (messages/refs)
        gone (for [id refs :when (and (str/starts-with? id "issue:") (= :discord (:source (store/resource id)))
                                      (not= :discord (:source (store/resource (str/replace id #"^issue:" "pr:")) :discord)))]
               id)
        lost (remove #(or (store/resource %) (str/starts-with? % "discord:")) refs)]
    (tell! (describe-links clones lost refs) gone)))

(defn record!
  "Puts the next messages on the graph, the newest first."
  []
  (when (messages/open?)
    (let [channels (messages/channels)
          names    (into {} (map (juxt :id :name)) channels)
          ;; the log was begun anew, or another one is used
          _        (when (and (seq channels) (empty? (store/resources-from :discord))) (messages/ungraph!))
          found    (messages/to-graph at-once)
          clones   (if (or (seq found) (< mend-ms (- (js/Date.now) @mended))) (github/clones) {})]
      (tell! (concat (map describe-guild (messages/guilds))
                     (map describe-channel (remove :refused channels))
                     (vals (into {} (for [{:keys [author name bot?]} (reverse found) :let [id (member-id author)]]
                                      [id (store/snapshot id :member name {:discord/bot? (when bot? true)} nil)])))
                     (map #(describe-message clones names %) found)
                     (for [m found, file (:files m)] (describe-file m file))
                     (describe-links clones (mapcat :ids (mapcat :links found))))
             nil)
      (when (seq found) (messages/graphed! found))
      (when (< mend-ms (- (js/Date.now) @mended))
        (reset! mended (js/Date.now))
        (mend! clones)))))

;; --- in the background -------------------------------------------------------

(defn- token [] (not-empty (str/trim (or (.. js/process -env -DISCORD_BOT_TOKEN) ""))))

(def ^:private reads-messages "Flags of an application that is given what people write." (bit-or (bit-shift-left 1 18) (bit-shift-left 1 19)))

(defn- check!
  "Without this Discord gives messages with nothing in them, and the history would be read in vain."
  [ask]
  (.then (ask :self "/applications/@me")
         (fn [answer]
           (when (zero? (bit-and reads-messages (:flags (found! "its own application" answer) 0)))
             (throw (js/Error. (str "Discord hides what messages say from this bot. Turn on “Message Content Intent” for it, "
                                    "under Bot on discord.com/developers, and reading starts within a minute.")))))))

(def ^:private look-again "How often to ask what is new, in ms." 60000)
(def ^:private turn-ms 15000)

;; Survives a hot reload, in which one turn may still be going on.
(defonce ^:private state (atom {:busy nil :client nil :rejected nil :checked? false :listed 0 :failed 0}))

(defn- turn! [on-status]
  (let [token (token) now (js/Date.now)]
    (cond
      (nil? token)                                  (do (on-status :off nil) (js/Promise.resolve))
      (= token (:rejected @state))                  (js/Promise.resolve)
      (< (- now (:failed @state)) look-again)       (js/Promise.resolve)
      :else
      (let [ask (or (:client @state) (:client (swap! state assoc :client (client token))))]
        (-> (if (:checked? @state) (js/Promise.resolve) (.then (check! ask) #(swap! state assoc :checked? true)))
            (.then (fn []
                     (when (< look-again (- now (:listed @state)))
                       (-> (all-guilds ask)
                           (.then (fn [all] (one-by-one #(list-guild! ask %) all)))
                           (.then #(swap! state assoc :listed now))))))
            (.then #(read-on! ask turn-ms))
            (.then (fn [more?] (on-status (if more? :reading :ok) nil)))
            (.catch (fn [e]
                      (if (:rejected? (ex-data e))
                        (swap! state assoc :rejected token) ; asking on with it gets the whole address shut out
                        (swap! state assoc :failed (js/Date.now)))
                      (on-status :unavailable (ex-message e)))))))))

(defn poll!
  "Cheap to call often. Reads for a while if there is anything to read."
  [on-status]
  (or (:busy @state)
      (let [busy (.finally (turn! on-status) #(swap! state assoc :busy nil))]
        (swap! state assoc :busy busy)
        busy)))

;; --- one resource ------------------------------------------------------------

(defn- parts [id] (re-matches #"discord:(server|channel|message|file|member):(\d+)(?::(\d+))?" (str id)))

(defn place
  "{:server :channel :message} that an id is about."
  [id]
  (let [[_ sort a] (parts id)]
    (case sort
      "server"           {:server a}
      "channel"          (when-let [{:keys [guild]} (messages/channel a)] {:server guild :channel a})
      ("message" "file") (when-let [{:keys [guild channel]} (messages/by-id a)] {:server guild :channel channel :message a})
      nil)))

(defn resource
  "A message or file as the graph would have it, as most messages aren't on it."
  [id]
  (let [[_ sort a b] (parts id)]
    (when (#{"message" "file"} sort)
      (when-let [m (messages/by-id a)]
        (if (= "message" sort)
          (describe-message {} #(:name (messages/channel %)) m)
          (some #(when (= b (:id %)) (describe-file m %)) (:files m)))))))

(defn inspect [{:resource/keys [id]}]
  (let [[_ _ a] (parts id)] {:text (:text (messages/by-id a))}))

(defn address
  "Where it is on Discord. Checked, because the system opens whatever it is given."
  [{:keys [attrs]}]
  (let [u (:discord/url attrs)]
    (if (re-matches #"https://discord\.com/channels/[\d/]+" (str u)) u (throw (js/Error. "It has no place on Discord")))))

(defn file-address
  "Resolves to where a file can be had. Its address only works for a day, so that is asked for anew."
  [{:resource/keys [id]}]
  (let [[_ _ message file] (parts id) {:keys [channel]} (place id)]
    (when-not (token) (throw (js/Error. "Set DISCORD_BOT_TOKEN to open files from Discord")))
    (.then ((or (:client @state) (client (token))) [:message channel] (str "/channels/" channel "/messages/" message))
           (fn [{:keys [found]}]
             (let [found (some #(when (= file (:id %)) (:url %)) (mapcat :attachments (cons found (map :message (:message_snapshots found)))))]
               (if (re-find #"^https://(cdn\.discordapp\.com|media\.discordapp\.net)/" (str found))
                 found
                 (throw (js/Error. "Discord no longer has this file"))))))))
