(ns akashi.renderer.facts
  "What the inspector says about a resource, as data: a tone, which has a color and a
  shape of its own, or an icon, each with few words and the full story in a tooltip."
  (:require [akashi.classes :as classes]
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

(def ^:private order
  "What comes first. The rest follows by name."
  (zipmap [:docker/status :docker/oom? :docker/unhealthy? :process/zombie?
           :race/state :race/busy? :race/record? :race/yours? :race/beaten? :race/overtaken? :race/superseded?
           :race/cost :race/record :race/holder :race/reference :race/baseline :race/lower-bound :race/known :race/chance :race/tried
           :github/severity :github/state :github/draft? :github/outdated? :github/failing? :github/status
           :github/conclusion :github/busy? :github/verdict :github/checks :github/conflicting?
           :github/decision :github/archived? :git/current? :git/changes
           :git/head :git/branch :github/branch :github/default-branch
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
      :git/head          (detail :branch v "Checked out")
      :git/sha           (detail :commit (subs v 0 7) v)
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
      :github/draft?       (on :off "draft")
      :github/outdated?    (on :off "outdated")
      :github/failing?     (on :bad "failing")
      :github/conflicting? (on :warn "conflicts")
      :github/busy?        (on :busy "busy")
      :github/archived?    (on :off "archived")
      :github/private?     (if v (detail :lock "private") (detail :eye "public"))
      :github/author       (detail :person (cond-> v (:github/yours? entity) (str " (you)")) "Author")
      :github/branch       (detail :branch v "Branch")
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
