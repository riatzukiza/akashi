(ns akashi.main.sessions
  "Sessions of agents, past and running: where each works, and which files it read and changed. Reads
  what Claude Code, OpenCode and Antigravity write anyway, and only what was added since. What was said
  in them never gets into the log: titles, paths and times do."
  (:require ["fs" :as fs]
            ["node:sqlite" :refer [DatabaseSync]]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.origins :as origins]
            [akashi.main.processes :as processes]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [akashi.sessions :as sessions]
            [clojure.string :as str]))

(def ^:private version "Of what is kept. With another one all is read again." 2)
(def ^:private piece "Bytes read at a time, so that nobody waits for long." (* 1024 1024))
(def ^:private longest-line (* 32 1024 1024))

(defn- home [& more] (apply path/join (os/homedir) more))

(def ^:private usual
  {:claude      (home ".claude")
   :opencode    (path/join (or js/process.env.XDG_DATA_HOME (home ".local" "share")) "opencode" "opencode.db")
   :antigravity [(home ".gemini" "antigravity") (home ".gemini" "antigravity-cli")]})

;; :sessions {id session}, :offsets {file bytes}, :seen of OpenCode by session, and what isn't kept: :file,
;; :dirty? with what was added since it was saved, :told {id what its snapshot was made from}
(defonce ^:private state (atom {}))

(defn- attempt [f] (try (f) (catch :default _ nil)))
(defn- stat [p] (attempt #(fs/statSync p #js {:throwIfNoEntry false})))
(defn- names [dir] (or (attempt #(vec (fs/readdirSync dir))) []))
(defn- parse [text] (attempt #(js->clj (js/JSON.parse text) :keywordize-keys true)))
(defn- millis [x] (let [n (if (number? x) x (js/Date.parse x))] (when-not (js/isNaN n) n)))

;; --- paths ------------------------------------------------------------------------

(defn- full [folder p]
  (let [p (str/replace p #"^~(?=/|$)" (os/homedir)) folder (some-> folder (str/replace #"^~(?=/|$)" (os/homedir)))]
    (cond (path/isAbsolute p) (path/normalize p)
          folder              (path/join folder p))))

(defonce ^:private copies (atom {})) ; {folder of a worktree, or one above: the checkout it was made from, or nil}

(defn- original
  "[worktree checkout] if a path is in a worktree of git, by its .git file."
  [p]
  (loop [dir p, below []]
    (let [up (path/dirname dir)]
      (if (or (contains? @copies dir) (= up dir))
        (let [found (get @copies dir)] (swap! copies into (map #(vector % found)) below) found)
        (let [at (path/join dir ".git") ^js s (stat at)]
          (if s
            (let [[_ main] (when (.isFile s)
                             (re-find #"^gitdir: (.+)/\.git/worktrees/[^/]+\s*$" (or (attempt #(fs/readFileSync at "utf8")) "")))
                  found    (when main [dir main])]
              (swap! copies into (map #(vector % found)) (conj below dir))
              found)
            (recur up (conj below dir))))))))

(defn place
  "[id copy?] of a file or folder in the folders you added, or nil. One in a worktree that is elsewhere
  stands for the same in the checkout you have there, which is then a copy."
  [p]
  (if (files/root-of p)
    (when (files/reachable? p) [(files/file-id p) false])
    (when-let [[tree main] (original p)]
      (let [there (path/join main (path/relative tree p))]
        (when (files/reachable? there) [(files/file-id there) true])))))

(defn- there
  "Full paths of what of this is a file in a folder you added, or a copy of one. Asks the disk only about those."
  [found]
  (into [] (comp (keep (fn [[folder p]] (full folder p)))
                 (distinct)
                 (filter #(some-> ^js (when (or (files/root-of %) (original (path/dirname %))) (stat %)) .isFile)))
        found))

(defn- changed-between?
  "Whether a file was last written then. Of what is long past this finds only the last time."
  [p from to]
  (let [at (some-> ^js (stat p) .-mtimeMs)] (boolean (and at from to (<= (- from 50) at (+ to 50))))))

(def ^:private disk {:resolve-path full :found there :changed? changed-between?})

(defn- take-in! [id base fact]
  (when fact
    (let [fact (-> fact
                   (cond-> (:at fact) (update :at millis))
                   (cond-> (:ended fact) (update :ended (partial mapv (fn [[id at]] [id (millis at)])))))]
      (swap! state (fn [s] (-> (update-in s [:sessions id] #(sessions/add (merge base %) fact disk))
                               (assoc :dirty? true)))))))

;; --- files that only grow ------------------------------------------------------------

(defn- read-at [^js handle from size]
  (let [buffer (js/Buffer.alloc size)]
    (.then (.read handle buffer 0 size from) (fn [^js r] (.subarray buffer 0 (.-bytesRead r))))))

(defn- new-lines!
  "Calls `f` with each line added to a file since, and lets others go first in between. A line that isn't
  ended yet is left for later. A file that got shorter is another one, and read anew."
  [file f]
  (let [size (some-> ^js (stat file) .-size) from (get-in @state [:offsets file] 0) from (if (and size (< size from)) 0 from)]
    (if (or (nil? size) (= size from))
      (js/Promise.resolve nil)
      (-> (fs/promises.open file "r")
          (.then
           (fn [^js handle]
             (letfn [(go [from n]
                       (.then (read-at handle from n)
                              (fn [^js found]
                                (let [end (.lastIndexOf found 10)]
                                  (cond
                                    (<= 0 end)
                                    (do (run! f (str/split (.toString found "utf8" 0 end) #"\n"))
                                        (swap! state #(-> (assoc-in % [:offsets file] (+ from end 1)) (assoc :dirty? true)))
                                        (when (= n (.-length found)) (pause #(go (+ from end 1) piece))))
                                    (and (= n (.-length found)) (< n longest-line)) (go from (* 2 n)))))))
                     (pause [f] (.then (js/Promise. (fn [done] (js/setImmediate done))) f))]
               (-> (go from piece) (.finally #(.close handle))))))
          ;; gone in between, or not ours to read
          (.catch (constantly nil))))))

(defn- each! "Calls `f`, which gives a promise, with each in turn." [f xs]
  (reduce (fn [before x] (.then before #(f x))) (js/Promise.resolve nil) xs))

;; --- Claude Code ------------------------------------------------------------------------

(defn- claude-id [session] (str "session:claude:" session))

(defn- claude-files
  "[file id base] of each session, and of the helpers each started."
  [dir]
  (for [project (names (path/join dir "projects"))
        :let [project (path/join dir "projects" project)]
        entry (names project)
        found (if-let [[_ session] (re-matches #"(.+)\.jsonl" entry)]
                [[(path/join project entry) (claude-id session) nil]]
                (let [helpers (path/join project entry "subagents")]
                  (for [file (names helpers) :let [[_ agent] (re-matches #"(.+)\.jsonl" file)] :when agent]
                    [(path/join helpers file) (str (claude-id entry) "/" agent) {:parent (claude-id entry)}])))]
    found))

(defn- helper-title [file]
  (:description (parse (or (attempt #(fs/readFileSync (str/replace file #"\.jsonl$" ".meta.json") "utf8")) "{}"))))

(defn- claude! [dir]
  (each! (fn [[file id base]]
           (let [new? (nil? (get-in @state [:sessions id]))
                 base (assoc base :program "claude" :file file)
                 base (if (and new? (:parent base)) (assoc base :title (helper-title file)) base)]
             (new-lines! file #(let [ended (when (seq (get-in @state [:sessions id :open])) (sessions/claude-ended %))]
                                 (when (seq ended) (take-in! id base {:ended ended}))
                                 (when (sessions/claude-says? %) (take-in! id base (sessions/claude (parse %))))))))
         (claude-files dir)))

(defn- claude-live
  "{id [state pid]} of those that run now. Each tells of itself in a file, which stays if it is killed."
  [dir]
  (into {} (for [file (names (path/join dir "sessions")) :when (str/ends-with? file ".json")
                 :let [{:keys [sessionId pid status procStart]} (parse (attempt #(fs/readFileSync (path/join dir "sessions" file) "utf8")))]
                 :when (and sessionId (processes/running? pid procStart))]
             [(claude-id sessionId) [(if (= "busy" status) "working" "waiting") pid]])))

;; --- OpenCode ------------------------------------------------------------------------------

(defn- with-db [file f]
  (when-let [^js db (when (stat file) (attempt #(DatabaseSync. file #js {:readOnly true :timeout 2000})))]
    (try (f (fn [sql & args] (let [^js s (.prepare db sql)] (.apply (.-all s) s (into-array args)))))
         (finally (.close db)))))

(defn- opencode-id [session] (str "session:opencode:" session))

(def ^:private busy-for "One that began to work longer ago than this, and told nothing since, was stopped, in ms." (* 30 60 1000))

(defn- opencode-calls!
  "Of some sessions, over one connection: opening it for each takes longer than reading."
  [file some-of-them]
  (with-db file
    (fn [q]
      (doseq [[id session seen] some-of-them
              ^js r (q "select m.time_created at, m.time_updated updated, json_extract(p.value, '$.name') tool, json_extract(p.value, '$.state.input') input,
                               json_extract(p.value, '$.time.ran') ran, json_extract(p.value, '$.time.created') made, json_extract(p.value, '$.time.completed') ended
                        from session_message m, json_each(m.data, '$.content') p
                        where m.session_id = ? and m.type = 'assistant' and m.time_updated > ? and json_extract(p.value, '$.type') = 'tool'
                        order by m.seq" session seen)]
        (take-in! id nil (-> (merge {:at (or (.-ran r) (.-made r) (.-at r))} (sessions/did (.-tool r) (parse (.-input r))))
                             (update :commands (partial mapv #(assoc % :ended (.-ended r))))))))))

(defn- opencode! [file]
  (let [^js s (stat (str file "-wal")) ^js s (or s (stat file)) mark (when s (.-mtimeMs s))]
    (when (and s (not= mark (:opencode-mark @state)))
      (let [now  (js/Date.now)
            rows (vec (with-db file #(% "select id, project_id, parent_id, directory, title, model, time_created, time_updated, time_busy, time_idle from session_v2")))
            talked (into #{} (map (fn [^js r] (.-id r))) (with-db file #(% "select distinct session_id id from session_message")))
            news (doall
                  (for [^js r rows
                        :let [id (opencode-id (.-id r)) before (get-in @state [:sessions id]) updated (.-time_updated r)
                              model (.-model r)
                              project (when (not= "global" (.-project_id r)) (.-project_id r))] ; that is for no repository
                        :when (or (not= [updated (.-time_idle r)] (:mark before)) (not= project (:project before)))]
                    (do (swap! state (fn [st]
                                       (-> (update-in st [:sessions id] merge
                                                      (cond-> {:program "opencode" :cwd (.-directory r) :project project :started (.-time_created r) :active updated
                                                               :mark [updated (.-time_idle r)]
                                                               :busy? (and (some? (.-time_busy r)) (> (.-time_busy r) (or (.-time_idle r) 0)))}
                                                        (.-title r) (assoc :title (.-title r))
                                                        model (assoc :model (or (:id (parse model)) model))
                                                        (.-parent_id r) (assoc :parent (opencode-id (.-parent_id r)))))
                                           (assoc :dirty? true))))
                        [id (.-id r) (or (first (:mark before)) 0)])))]
        (.then (each! (fn [some-of-them]
                        (js/Promise. (fn [done] (js/setImmediate (fn [] (attempt #(opencode-calls! file some-of-them)) (done nil))))))
                      ;; most have no messages any more
                      (partition-all 10 (filter (fn [[_ session]] (contains? talked session)) news)))
               (fn [] (swap! state assoc :opencode-mark mark
                             :opencode-live (into #{} (comp (filter (fn [^js r] (< (- now (.-time_updated r)) busy-for))) (map #(opencode-id (.-id ^js %)))) rows))))))))

;; --- Antigravity ------------------------------------------------------------------------------

(defn- antigravity-id [session] (str "session:antigravity:" session))

(defn- plain [v] (if (string? v) (let [found (attempt #(js/JSON.parse v))] (if (string? found) found v)) v))

(defn- folder-of [uris]
  (let [uri (first (parse uris))] (when (and (string? uri) (str/starts-with? uri "file://")) (js/decodeURIComponent (subs uri 7)))))

(defn- antigravity! [dirs]
  (each! (fn [dir]
           (doseq [^js r (attempt #(with-db (path/join dir "conversation_summaries.db")
                                     (fn [q] (q "select conversation_id id, title, workspace_uris uris, last_modified_time at, status, has_waiting_steps waiting,
                                                 parent_conversation_id parent from conversation_summaries"))))]
             (let [id     (antigravity-id (.-id r))
                   before (get-in @state [:sessions id])
                   parent (not-empty (.-parent r))
                   new    (cond-> {:program "antigravity" :busy? (boolean (re-find #"RUNNING|BUSY" (.-status r))) :waiting? (= 1 (.-waiting r))}
                            (not-empty (.-title r)) (assoc :title (.-title r))
                            (folder-of (.-uris r))  (assoc :cwd (folder-of (.-uris r)))
                            (millis (.-at r))       (assoc :active (max (millis (.-at r)) (:active before 0)))
                            parent                  (assoc :parent (antigravity-id parent)))]
               (when (not= new (select-keys before (keys new)))
                 (swap! state #(-> (update-in % [:sessions id] merge new) (assoc :dirty? true))))))
           (each! (fn [session]
                    (let [file (path/join dir "brain" session ".system_generated" "logs" "transcript.jsonl")]
                      (new-lines! file #(take-in! (antigravity-id session) {:program "antigravity" :file file}
                                                  (sessions/antigravity (parse %) plain)))))
                  (names (path/join dir "brain"))))
         dirs))

;; --- commits ------------------------------------------------------------------------------------

(defn- repo-of
  "The folder of the repository around a folder, which for a worktree elsewhere is the checkout it was made from."
  [folder]
  (if-let [[_ main] (when-not (files/root-of folder) (original folder))]
    main
    (loop [dir folder]
      (cond (stat (path/join dir ".git")) dir
            (= dir (path/dirname dir))    nil
            :else                         (recur (path/dirname dir))))))

(defn- made-by
  "Ids of the commits made in `made`, [[folder from to]]. Git has whole seconds. One that was amended since is
  another commit, and isn't there."
  [made]
  (into #{} (mapcat (fn [[folder from to]]
                      (when-let [repo (repo-of folder)]
                        (git/made-between repo (js/Math.floor (/ from 1000)) (js/Math.ceil (/ to 1000))))))
        made))

(defonce ^:private own-commits (atom {})) ; {id [made, version of what git told, commits]}

(defn- commits-of [id made]
  (when (seq made)
    (let [now [(count made) (store/version :git)] [before known] (get @own-commits id)]
      (if (= now before)
        known
        (let [found (made-by made)] (swap! own-commits assoc id [now found]) found)))))

;; --- on the graph --------------------------------------------------------------------------------

(defn- at-times "Ten minutes, or each step of an agent would be an event." [ms] (when ms (* 600000 (js/Math.floor (/ ms 600000)))))

(defonce ^:private asking (atom #{})) ; those that wait for a permission or an answer, as their hooks say

(defn- state-of [id {:keys [busy? waiting? active]} live opencode-live]
  (cond (and (live id) (@asking id))                         "waiting"
        (live id)                                            (first (live id))
        waiting?                                             "waiting"
        (and busy? (@asking id))                             "waiting"
        (and busy? (or (contains? opencode-live id)
                       (< (- (js/Date.now) (or active 0)) busy-for))) "working"))

(defn- describe [id {:keys [program title cwd project branch model parent prs files started active made]} state pid]
  (let [in (some-> cwd place)]
    (store/snapshot id :session (or (not-empty title) (str (sessions/programs program) (when cwd (str " in " (path/basename cwd)))))
                    {:session/program (sessions/programs program)
                     :session/state   state
                     :session/folder  cwd
                     :session/branch  branch
                     :session/model   model
                     :session/started started
                     :session/active  (at-times active)}
                    (concat (when in [["works in" (first in)]])
                            (when-let [slug (origins/of project cwd)] [["worked in a clone of" (github/repo-id slug)]])
                            (when parent [["started by" parent]])
                            (when-let [p (some-> pid processes/id-of)] [["runs as" p]])
                            (for [c (commits-of id made)] ["made" c])
                            (for [[slug n] prs] ["works on" (str "pr:" (str/lower-case slug) "#" n)])
                            (for [[p [does]] files :let [[id copy?] (place p)] :when id]
                              [(if (and copy? (not= "ran a command on" does)) (str does " a copy of") does) id])))))

(defn- now-of
  "{id what its snapshot is made from}"
  [live]
  (let [{:keys [sessions opencode-live]} @state roots (store/roots)]
    (into {} (for [[id s] sessions
                   :let [pid (second (live id))]]
               ;; :n stands for the files, which would take long to compare
               [id [(-> (dissoc s :now :files :mark :file :open :made) (assoc :commits (commits-of id (:made s))) (update :active at-times)) (state-of id s live opencode-live) pid (some-> pid processes/id-of) roots (origins/of (:project s) (:cwd s))]]))))

(defn- record!
  "Describes only those of which something changed, a few at a time: there are thousands the first time."
  [live]
  (let [told (:told @state {})
        now  (now-of live)
        news (filter (fn [[id from]] (not= from (get told id))) now)]
    (.then (each! (fn [some-of-them]
                    (js/Promise. (fn [done fail]
                                   (js/setImmediate
                                    #(try (store/update! :sessions (mapv (fn [[id [_ doing pid]]] (describe id (get-in @state [:sessions id]) doing pid)) some-of-them) [])
                                          (swap! state update :told (fnil into {}) some-of-them)
                                          (done nil)
                                          (catch :default e (fail e)))))))
                  (partition-all 50 news))
           (fn []
             (when (or (empty? told) (not= (count told) (count now)))
               (let [present (js/Set.)]
                 (run! #(.add present %) (keys now))
                 (store/update! :sessions [] (store/gone :sessions present))))
             (swap! state assoc :told now)))))

;; --- what it is at right now, never logged -------------------------------------------------------------

(def ^:private tail (* 512 1024))

(defn- last-lines [file]
  (let [^js s (stat file) from (max 0 (- (.-size s) tail)) fd (fs/openSync file "r") buffer (js/Buffer.alloc (- (.-size s) from))]
    (try (fs/readSync fd buffer 0 (.-length buffer) from) (finally (fs/closeSync fd)))
    (cond-> (str/split (.toString buffer "utf8") #"\n") (pos? from) rest)))

(defn inspect
  "The last that was said and done in it, newest first."
  [{:resource/keys [id]}]
  (let [{:keys [program file]} (get-in @state [:sessions id])
        found (case program
                "claude"      (mapcat #(sessions/claude-said (parse %)) (last-lines file))
                "antigravity" (when file (mapcat #(sessions/antigravity-said (parse %) plain) (last-lines file)))
                "opencode"    (with-db (:opencode usual)
                                (fn [q] (mapcat (fn [^js r] (sessions/opencode-said (.-type r) (parse (.-data r))))
                                                (reverse (q "select type, data from session_message where session_id = ? order by seq desc limit 30"
                                                            (subs id (count (opencode-id "")))))))))]
    (or (not-empty (str/join "\n\n" (reverse (take-last 30 found)))) "Nothing of what was said in it is kept.")))

(defn look-at
  "The text of a file in a worktree, for what shows the checkout's."
  [p]
  (when-not (place p) (throw (js/Error. "That file is in none of your folders")))
  (let [^js s (stat p)]
    (cond (nil? s)                         {:text "It is gone."}
          (> (.-size s) (* 256 1024))      {:text "It is too large to show here."}
          :else {:text (fs/readFileSync p "utf8") :read-only "a copy in a worktree" :copy p})))

;; --- what is kept ------------------------------------------------------------------------------------

(defn- to-keep [{:keys [sessions offsets]}]
  (js/JSON.stringify (clj->js {:version version :offsets (vec offsets)
                               :sessions (for [[id s] sessions] [id (-> s (dissoc :now) (update :files vec) (update :prs vec))])})))

(defn- from-kept "JSON, as it is read several times as fast as EDN, which would hold up the start." [text]
  (let [^js kept (js/JSON.parse text)]
    (when (= version (.-version kept))
      {:offsets  (into {} (map vec) (.-offsets kept))
       :sessions (into {} (for [[id s] (.-sessions kept)]
                            [id (-> (js->clj s :keywordize-keys true)
                                    (update :files #(into {} (map vec) %))
                                    (update :prs set))]))})))

(defn save! []
  (let [{:keys [file dirty?] :as s} @state]
    (when (and file dirty?)
      (let [next (str file ".next")]
        (fs/writeFileSync next (to-keep s) #js {:mode 0600})
        (fs/renameSync next file)
        (swap! state assoc :dirty? false :saved-at (js/Date.now))))))

(defn open!
  "`dir` is where to keep how far each was read."
  [dir]
  (let [file (path/join dir "sessions.json")]
    (reset! copies {})
    (reset! own-commits {})
    (reset! state (merge {:file file :saved-at 0} (attempt #(from-kept (fs/readFileSync file "utf8")))))))

(defn projects "{id folders} of the projects that OpenCode tells apart." []
  (reduce (fn [m {:keys [project cwd]}] (cond-> m (and project cwd) (update project (fnil conj #{}) cwd))) {} (vals (:sessions @state))))

(defn hooked!
  "What a hook of an agent tells: which session, and what happened in it."
  [program session event]
  (case program
    "claude"   (swap! asking (if (#{"PermissionRequest" "Notification"} event) conj disj) (claude-id session))
    "opencode" (cond
                 (#{"permission.asked" "form.created"} event) (swap! asking conj (opencode-id session))
                 ;; other tools may go on while one waits
                 (re-find #"^session\.(?!tool)|^permission|^form" event) (swap! asking disj (opencode-id session)))
    nil)) ; Antigravity notes by itself what waits

(defn- touched
  "[id [[file-id path-of-a-copy]]] of what sessions touched since they had got as far as `before`, the last at the end."
  [before]
  (for [[id {:keys [n files]}] (:sessions @state)
        :let [from (get before id 0)]
        :when (and n (> n from))]
    [id (into [] (comp (filter (fn [[_ [_ at]]] (>= at from)))
                       (keep (fn [[p]] (when-let [[file copy?] (place p)] [file (when copy? p)]))))
              (sort-by (comp second val) files))]))

(defn poll!
  "Hands `on-touched` which files were just read or changed."
  ([on-touched] (poll! on-touched usual))
  ([on-touched {:keys [claude opencode antigravity]}]
   (let [before (when (:told @state) (update-vals (:sessions @state) #(:n % 0)))]
     (-> (claude! claude)
         (.then #(opencode! opencode))
         (.then #(antigravity! antigravity))
         (.then #(record! (claude-live claude)))
         (.then (fn []
                  (when before (on-touched (doall (touched before))))
                  (when (< 30000 (- (js/Date.now) (:saved-at @state))) (save!))))))))
