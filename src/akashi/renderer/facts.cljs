(ns akashi.renderer.facts
  "What the inspector says about a resource, as data: a tone, which has a color and a
  shape of its own, or an icon, each with few words and the full story in a tooltip."
  (:require [akashi.classes :as classes]
            [akashi.health :as health]
            [clojure.string :as str]))

(defn ago
  "How long before `now`, in the largest unit that fits."
  [ms now]
  (let [s (quot (- now ms) 1000)]
    (or (some (fn [[unit n]] (when (>= s n) (str (quot s n) unit)))
              [["y" 31536000] ["mo" 2592000] ["d" 86400] ["h" 3600] ["m" 60]])
        "now")))

(defn size [bytes]
  (loop [n bytes [unit & more] ["B" "KB" "MB" "GB" "TB"]]
    (if (and more (>= n 1000))
      (recur (/ n 1000) more)
      (str (if (or (>= n 10) (= "B" unit)) (js/Math.round n) (.toFixed n 1)) " " unit))))

(def ^:private tones
  "What the words that Docker and GitHub use amount to."
  (into {} (for [[tone words] {:ok   ["running" "open" "active" "online" "success" "approved"]
                               :bad  ["restarting" "dead" "failure" "error" "timed_out" "timed out" "startup_failure" "startup failure"
                                      "critical" "high"]
                               :warn ["changes requested" "action_required" "action required" "triage" "medium" "moderate"
                                      "warning"]
                               :busy ["pending" "expected" "in_progress" "in progress" "queued" "waiting" "requested"
                                      "paused" "removing" "unresolved" "staged"]
                               :done ["merged" "published" "resolved" "proven optimal"]}
                 word words]
             [word tone])))

(defn tone [word] (tones word :off))

(defn- words [s] (str/replace s "_" " "))

(defn- state
  ([v] (state v (words v)))
  ([v text] {:in :states :tone (tone v) :text text}))

(defn- detail [icon text & [title]] {:in :details :icon icon :text (str text) :title title})
(defn- where [path] {:in :where :text path})
(defn- listed [tone items] {:in :lists :tone tone :items (vec items)})

(defn- not-shown
  "\"what: why\" lines as one item per reason, since the reasons are few and long."
  [lines]
  (let [split #(let [[what why] (str/split % #": " 2)] {:what what :why why :line %})
        parts (map split lines)
        by    (group-by :why parts)]
    (for [why (distinct (map :why parts))
          :let [short (cond (= "turned off" why)                           "Off"
                            (= "your account may not see them" why)        "No access")
                these (by why)]]
      {:text  (if short
                (str short ": " (str/join ", " (map #(str/replace (:what %) #" alerts$" "") these)))
                (str/join ", " (map :line these)))
       :title (str/join "\n" (map :line these))})))

(defn- waits
  "What an open pull request waits for. GitHub only says whether it can be merged, so the title
  tells that apart from what follows from it."
  [reason {:github/keys [yours? waits-also merge-state]}]
  (let [move? (health/authors-move reason)]
    {:in    :states
     :tone  (cond (= "nobody" reason) :ok move? :warn (= "required checks to finish" reason) :busy :else :off)
     :text  (case reason
              "nobody"                  "can be merged"
              "unknown"                 "not known if it can be merged"
              "its author to finish it" (str "waits for " (if yours? "you" "its author") " to finish it")
              (str "waits for " (when (and move? yours?) "you: ") reason))
     :title (str/join "\n" (cond-> ["Worked out from what GitHub says, the branches and the rules of the repository."]
                             (seq waits-also) (conj (str "After that: " (str/join ", " waits-also)))
                             merge-state      (conj (str "GitHub itself says: " merge-state))))}))

(defn- rule-lines
  "What the rules of a repository ask for, a line for each."
  [rules]
  (for [{:keys [branches except checks threads? approvals others hidden?]} rules :when (not hidden?)]
    (str (str/join ", " (map #(if (= "**" %) "all branches" %) branches))
         (when except (str " but " (str/join ", " except))) ": "
         (str/join " · " (concat checks
                                 (when threads? ["threads resolved"])
                                 (when approvals [(str approvals (if (= 1 approvals) " approval" " approvals"))])
                                 others)))))

(defn- far-behind
  "What is said of a branch: `n` commits on it aren't in what is checked out, or nobody knows. GitHub is
  only asked about its default branch, and until it says that nothing is newer, what was fetched may be old."
  [n branch {:git/keys [shallow? out-of-date?]} default?]
  (if n
    (let [newest? (and default? (false? out-of-date?))]
      (detail :commit (str n " behind " branch (when-not newest? ", as last fetched"))
              (str "Commits there that aren't in this" (when newest? ". GitHub had none that are newer when last asked"))))
    (detail :commit (str "unknown how far behind " branch)
            (if shallow? "Cloned without all of its history, so commits can't be counted" "Never fetched, or gone"))))

(defn- pins
  "How far behind each submodule is pinned, furthest first. Often on purpose, so it is no warning."
  [behind]
  (for [[path n] (sort-by (fn [[path n]] [(if n 0 1) (- n) path]) behind)]
    (if n
      {:text  (str path " pinned " n " behind")
       :title (str n " commits on the default branch of " path ", as last fetched, aren't in the commit that is pinned")}
      {:text  (str path " pinned, unknown how far behind")
       :title (str path " isn't cloned, doesn't have the commit that is pinned, or was cloned without all of its history")})))

(def ^:private order
  "What comes first. The rest follows by name."
  (zipmap [:session/state :docker/status :docker/oom? :docker/unhealthy? :process/zombie?
           :race/state :race/busy? :race/record? :race/yours? :race/beaten? :race/overtaken? :race/superseded?
           :race/cost :race/record :race/holder :race/reference :race/baseline :race/lower-bound :race/known :race/chance :race/tried
           :github/severity :github/state :github/waits-for :github/draft? :github/outdated? :github/failing? :github/status
           :github/conclusion :github/busy? :github/verdict :github/checks :github/conflicting?
           :github/decision :github/failing-required :github/missing-required :github/failing-checks
           :github/archived? :git/current? :git/changes
           :git/head :git/branch :github/branch :github/base :github/default-branch
           :git/out-of-date? :git/shallow? :git/default-branch :git/behind-default :git/upstream :git/behind :git/ahead
           :github/author :git/author :github/created :git/committed :file/modified]
          (range)))

(defn- fact
  "One attribute, or nil when something else in the inspector already says it."
  [k v {:resource/keys [label] :as entity} now]
  (let [on    (fn [tone text] (when v {:in :states :tone tone :text text}))
        at    #(detail :clock (ago v now) (.toLocaleString (js/Date. v)))
        path  #(when (not= v label) (where v))]
    (case k
      ;; in the title, in what the buttons do, or in another fact
      (:process/name :git/subject :git/branch :package/name :namespace/name :github/title
       :github/number :github/url :github/node :github/run :github/advisory :github/yours?
       :github/merge-state :github/waits-also
       :race/race :race/case :race/url :race/clone :race/contract :race/terms :race/sha :race/folder :race/dir :race/pr
       ;; in what was tried
       :race/worked-in :race/tried-best :race/tried-hits :race/tried-runs :race/tried-each :race/tried-seconds
       :docker/exit-code :docker/lost-mounts) nil

      (:file/path :process/exe :git/repo :project/path :namespace/path :missing/path
       :github/repo :github/file) (path)

      (:file/modified :git/committed :github/created) (at)
      :file/size (detail :size (size v) (str (.toLocaleString v) " bytes"))

      :process/pid     (detail :number v "Process id")
      :process/zombie? (on :warn "zombie")

      :git/current?      (on :ok "current")
      :git/changes       (if (pos? v)
                           {:in :states :tone :busy :text (str v " uncommitted")}
                           {:in :states :tone :ok :text "clean"})
      :git/head          (if (:git/detached? entity)
                           (detail :commit (str "at " v ", on no branch") "Checked out")
                           (detail :branch v "Checked out"))
      :git/detached?     nil
      :git/default-branch (when-not (:git/behind-default entity) (far-behind nil v entity true))
      :git/behind-default (far-behind v (:git/default-branch entity "the default branch") entity true)
      ;; the default branch may be its upstream too, and was counted already
      :git/upstream      (when-not (or (:git/behind entity) (= v (:git/default-branch entity))) (far-behind nil v entity false))
      :git/behind        (when-not (and (:git/behind-default entity) (= (:git/upstream entity) (:git/default-branch entity)))
                           (far-behind v (:git/upstream entity) entity false))
      :git/ahead         (when (pos? v)
                           (detail :commit (str v " ahead of " (:git/upstream entity)) "Commits that weren't there yet when it was last fetched"))
      :git/shallow?      (on :off "shallow")
      :git/out-of-date?  (some-> (on :warn "out of date")
                                 (assoc :title "GitHub has newer commits on the default branch than were fetched. How many shows once you fetch"))
      :git/pins          (listed nil (pins v))
      :git/sha           (detail :commit (subs v 0 7) v)
      :github/head       (detail :commit (subs v 0 7) "Newest commit on the default branch")
      :git/files-changed (detail :file v "Files changed")
      :git/author        (detail :person v "Author")
      :git/conflicts     (listed :bad v)

      :docker/status
      (let [code (:docker/exit-code entity)]
        (cond-> (state v (cond-> v code (str " " code)))
          (and (= "exited" v) (not (#{nil 0 130 137 143} code))) (assoc :tone :warn)
          code (assoc :title (str "Exit code " code))))
      :docker/oom?         (on :bad "out of memory")
      :docker/unhealthy?   (on :bad "unhealthy")
      :docker/image        (detail :image v "Image")
      :docker/project      (detail :project v "Compose project")
      :docker/size         (detail :size v "Size")
      :docker/id           (detail :number (subs (str/replace v "sha256:" "") 0 12) v)
      :docker/lost-folders (listed :warn v)

      :desktop/output   (detail :desktop v "Screen")
      :desktop/visible? (on :ok "on screen")
      :desktop/layout   (let [n (count (filter string? (tree-seq :parts :parts v)))]
                          (detail (keyword (:layout v "window"))
                                  (str n (if (= 1 n) " window" " windows"))
                                  ({"splith" "Side by side" "splitv" "One below the other"
                                    "tabbed" "As tabs" "stacked" "As a stack"} (:layout v))))
      :window/floating? (on :off "floating")

      :layer/used?      (on :ok "you use it")
      :elisp/loaded?    (on :ok "loaded")
      :shortcut/in      (detail :shortcut (str "in " v))
      :shortcut/does    (detail :command v "What it does")

      :buffer/mode      (detail :buffer v "Mode")
      :buffer/modified? (on :warn "unsaved changes")
      :frame/terminal?  (on :off "in a terminal")
      :frame/layout     (let [n (count (remove :parts (tree-seq :parts :parts v)))]
                          (detail :frame (str n (if (= 1 n) " window" " windows")) "In Emacs"))

      :session/program  (detail :session v "Program")
      :session/state    (case v "working" (on :busy "working") "waiting" (on :warn "waits for you") nil)
      :session/folder   (path)
      :session/branch   (detail :branch v "Branch")
      :session/model    (detail :number v "Model")
      :session/started  (detail :clock (str "began " (ago v now)) (.toLocaleString (js/Date. v)))
      :session/active   (detail :clock (str "active " (ago v now)) "To within ten minutes")

      :project/packages       (detail :package v "Packages")
      :project/packages-shown (detail :eye (str v " shown") "Only these packages are on the graph")
      :project/duplicates     (listed :warn (map #(str/replace % #"^package:npm:" "") v))
      :package/version        (detail :tag v "Version")
      :package/from           (detail :package v "Registry")

      (:github/state :github/verdict :github/decision :github/severity) (state v)
      ;; once it has completed only how it ended matters
      :github/status       (when-not (:github/conclusion entity) (state v))
      :github/conclusion   (state v)
      :github/checks       (assoc (state v "checks") :title (str "Checks: " (words v)))
      :github/waits-for    (waits v entity)
      :github/failing-required (listed :bad (for [c v] {:text c :title (str "Failed, and required: " c)}))
      :github/missing-required (listed :warn (for [c v] {:text c :title (str "Required, but it didn't run: " c)}))
      :github/failing-checks   (when-let [others (seq (remove (set (:github/failing-required entity)) v))]
                                 (listed :off (for [c others] {:text c :title (str "Failed: " c)})))
      :github/draft?       (on :off "draft")
      :github/outdated?    (on :off "outdated")
      :github/failing?     (on :bad "failing")
      :github/conflicting? (on :warn "conflicts")
      :github/busy?        (on :busy "busy")
      :github/archived?    (on :off "archived")
      :github/private?     (if v (detail :lock "private") (detail :eye "public"))
      :github/author       (detail :person (cond-> v (:github/yours? entity) (str " (you)")) "Author")
      :github/branch       (detail :branch v "Branch")
      :github/base               (detail :branch (str "into " v) "The branch it is to be merged into")
      :github/default-branch     (detail :branch v "Default branch")
      :github/line               (detail :number (str "line " v) "Line in the file")
      :github/comments           (detail :comment v "Comments")
      :github/open-issues        (detail :issue v "Open issues")
      :github/open-pull-requests (detail :pull-request v "Open pull requests")
      :github/trigger            (detail :workflow (words v) "Started by")
      :github/os                 (detail :process v "Operating system")
      :github/alert              (detail :alert (words v) "Found by")
      :github/labels             (listed nil v)
      :github/not-shown          (listed :off (not-shown v))
      :github/rules              (when-let [lines (seq (rule-lines v))]
                                   (listed nil (for [l lines] {:text l :title (str "Before a merge into " l)})))

      :race/state       (state v)
      :race/record?     (on :ok "holds the record")
      :race/superseded? (on :off "superseded")
      :race/overtaken?  (on :warn "no longer beats the record")
      :race/beaten?     (on :warn "your record was beaten")
      :race/yours?      (on :ok (if (= :case (:resource/kind entity)) "your record" "yours"))
      :race/cost        (detail :size (str "cost " v) "Claimed cost: lower is better")
      :race/record      (let [from (:race/reference entity)]
                          (detail :size (str "record " v (when (and from (pos? from) (< v from))
                                                           (str " (−" (.toFixed (* 100 (/ (- from v) from)) 1) "%)")))
                                  "Lowest merged cost, and how far that is below the reference"))
      :race/reference   (detail :size (str "reference " v) "Cost of the solution the race came with")
      :race/baseline    (detail :size (str "baseline " v) "Cost of the plain solution")
      :race/lower-bound (detail :lock (str "at least " v) "Proven lower bound")
      :race/holder      (detail :person v "Holds the record")
      :race/by          (detail :person v "Author")
      :race/at          (at)
      :race/version     (detail :tag (str "v" v) "Version of the race")
      :race/unit        (detail :number v "What is counted")
      :race/structure   (detail :project v "What the problem is, whatever the race calls it")
      :race/kind        (detail :category v "Kind of problem")
      :race/topic       (detail :category v "What it is about")
      :race/scope       (detail :eye v "What a solution is good for")
      :race/origin      (detail :tag v "Where the race comes from")
      :race/methods     (listed nil (for [m v] {:text m :title "How it was found, as its notes say"}))
      :race/agent       (detail :person v "The agent that wrote it, by the name it goes by")
      :race/authorship  (detail :person v "How it was written, as its metadata says")
      :race/step        (detail :project v (classes/steps v))
      :race/lowered     (detail :size (str "−" v "%") "Below the record before, or below the reference if there was none")
      :category/sort    (detail :category v "What this is a class of")
      :race/family      (detail :project v "Family, as the race calls it")
      :race/checker     (detail :check v "Checker")
      :race/headroom    (detail :eye v "Room for improvement")
      :race/chance      (detail :eye (str v " chance") "That a record falls soon, by what fell before")
      :race/known       (detail :size (str v " is the best known") "By anyone, in the races or not")
      :race/tried       (detail :clock (str v " in " (:race/tried-runs entity) " runs")
                                (str "Best " (:race/tried-best entity) ", where " (:race/tried-hits entity) " got by themselves, in "
                                     (js/Math.ceil (/ (:race/tried-seconds entity) 60)) " minutes"))
      :race/tried-with  (listed nil v)
      :race/worked-at   (detail :clock (str "worked on " (ago v now)) (str "In " (:race/worked-in entity) ", by the files named after it"))
      :race/busy?       (detail :clock "being worked on" "A file named after it changed, or a search of it was noted, in the last half hour")
      :race/tried-at    (detail :clock (str "tried " (ago v now)) (.toLocaleString (js/Date. v)))
      :race/kept        (detail :solution (str v "% kept") "How much of its plan was in the one it improves on already")
      :race/resembles   (listed nil v)
      :race/parent      (detail :solution v "Improves on")

      :discord/url      nil
      :discord/author   (detail :member v "Author")
      :discord/created  (at)
      :discord/bot?     (on :off "bot")
      :discord/sort     (detail :channel v "Kind of channel")
      :discord/category (detail :category v "Category")
      :discord/size     (detail :size (size v) (str (.toLocaleString v) " bytes"))
      :discord/type     (detail :file v "Type")
      :discord/files    (listed nil v)

      ;; nobody chose how to show it, which must not hide it
      (let [k (-> (name k) (str/replace #"\?$" "") (str/replace "-" " "))]
        (detail nil (str k " " (if (coll? v) (str/join ", " v) v)))))))

(defn facts
  "{:where, :states, :details, :lists}: vectors of what to show, in order."
  [entity now]
  (->> entity
       (remove (fn [[k]] (#{"resource" "note" "db"} (namespace k))))
       (sort-by (fn [[k]] [(order k 99) (str k)]))
       (keep (fn [[k v]] (some-> (fact k v entity now) (assoc :key k))))
       (group-by :in)))

(defn event-tone [{:event/keys [type]}]
  (case type
    :command/succeeded :ok
    :command/failed    :bad
    :resource/removed  :warn
    :resource/observed :off
    :done))

(defn line-tone
  "For a line of `git status --short`."
  [line]
  (let [code (subs line 0 (min 2 (count line)))]
    (cond
      (= "##" code)              :head
      (= "??" code)              :off
      (re-find #"U|AA|DD" code)  :bad
      (str/includes? code "D")   :bad
      (re-find #"[ARC]" code)    :ok
      :else                      :warn)))
