(ns akashi.main.github
  "What GitHub knows about the repositories in the workspace, through the gh CLI and
  its login. Only reads. Titles, names and states are recorded; what people wrote in
  issues, comments and alerts is only fetched on inspection."
  (:require ["path" :as path]
            [akashi.main.conversations :as conversations]
            [akashi.main.files :as files]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

;; --- ids ---------------------------------------------------------------------

(defn parse-remote
  "\"owner/name\" in lower case, as GitHub ignores case, or nil if `url` is elsewhere.
  Remote urls may contain a password, so nothing else of them is kept."
  [url]
  (let [[_ owner name]
        (re-find #"(?i)^(?:https?://(?:[^/@]*@)?(?:www\.)?github\.com/|(?:ssh|git)://(?:[^/@]*@)?(?:ssh\.)?github\.com(?::\d+)?/|(?:[^/@:]+@)?github\.com:/?)([a-z0-9][\w-]*)/([\w.-]+?)(?:\.git)?/?$"
                 url)]
    (when (and owner (not (#{"." ".."} name)))
      (str/lower-case (str owner "/" name)))))

(defn repo-id [slug] (str "github:" (str/lower-case slug)))
(defn- issue-id [slug n] (str "issue:" (str/lower-case slug) "#" n))
(defn- pr-id [slug n] (str "pr:" (str/lower-case slug) "#" n))
(defn- workflow-id [n] (str "workflow:" n))

;; --- asking GitHub -----------------------------------------------------------

(defn without-tokens
  "The environment, minus the tokens gh prefers over its own login."
  [env]
  (let [env (js/Object.assign #js {} env)]
    (js-delete env "GH_TOKEN")
    (js-delete env "GITHUB_TOKEN")
    env))

(defonce ^:private token-rejected? (atom false))

(defn gh
  "An expired token in the environment hides a login that works, so once GitHub
  rejects it, gh's own login is used."
  [& args]
  (let [run      #(util/exec "gh" args {:timeout 60000 :env %})
        env      js/process.env
        fallback #(run (without-tokens env))]
    (if @token-rejected?
      (fallback)
      (.catch (run env)
              (fn [e]
                (if (and (re-find #"HTTP 401" (ex-message e))
                         (or (.-GH_TOKEN env) (.-GITHUB_TOKEN env)))
                  (do (reset! token-rejected? true) (fallback))
                  (throw e)))))))

(defn parse [json] (js->clj (js/JSON.parse json) :keywordize-keys true))

(defn graphql
  "`vars` are sent as plain strings (-f): with -F, gh would read files named in them."
  [query vars]
  (.then (apply gh "api" "graphql" "-f" (str "query=" query)
                (mapcat (fn [[k v]] ["-f" (str (name k) "=" v)]) vars))
         (comp :data parse)))

(defn refusal
  "Why GitHub will never answer this, or nil if asking again may help."
  [message]
  (cond
    (re-find #"(?i)rate limit|abuse" message)               nil
    (re-find #"(?i)disabled|not enabled|no analysis found" message) "turned off"
    (re-find #"HTTP (403|404|410|451)" message)             "your account may not see them"))

(defn- ask
  "Resolves to {:found data}, or {:refused reason}. Rejects if it is worth retrying."
  [endpoint]
  (-> (gh "api" endpoint)
      (.then (fn [json] {:found (parse json)}))
      (.catch (fn [e]
                (if-let [reason (refusal (ex-message e))]
                  {:refused reason}
                  (throw e))))))

(def ^:private overview-query
  "query($o:String!,$n:String!){repository(owner:$o,name:$n){
     nameWithOwner url isPrivate isArchived defaultBranchRef{name target{oid}} parent{nameWithOwner}
     openIssues:issues(states:OPEN){totalCount}
     openPulls:pullRequests(states:OPEN){totalCount}}}")

(def ^:private at-a-time
  "Open pull requests. For 44 with all their checks GitHub took seven seconds, and at ten it gives up."
  25)

(defn- live-query
  "What changes about a pull request without GitHub counting it as an update: of the next `n`
  open ones, and the first time also of those merged last."
  [n after]
  (str "query($o:String!,$n:String!" (when after ",$after:String!") "){repository(owner:$o,name:$n){
     open:pullRequests(first:" n ",states:OPEN,orderBy:{field:CREATED_AT,direction:ASC}" (when after ",after:$after") "){
       pageInfo{hasNextPage endCursor}
       nodes{...pull isDraft baseRefName mergeStateStatus statusCheckRollup{contexts(first:100){totalCount nodes{
         ... on CheckRun{name status conclusion startedAt} ... on StatusContext{context state createdAt}}}}}}"
       (when-not after "
     merged:pullRequests(first:20,states:MERGED,orderBy:{field:UPDATED_AT,direction:DESC}){nodes{...pull}}")
       "}}
   fragment pull on PullRequest{
     number mergeable reviewDecision statusCheckRollup{state}
     reviewThreads(last:100){nodes{id isResolved isOutdated line}}}"))

(def ^:private rules-query
  "Everyone may see the rulesets and the rule for the default branch, but only administrators
  the other branch protection."
  "query($o:String!,$n:String!){repository(owner:$o,name:$n){
     viewerCanAdminister
     defaultBranchRef{name refUpdateRule{requiredStatusCheckContexts requiredApprovingReviewCount requiresConversationResolution}}
     branchProtectionRules(first:50){nodes{
       pattern requiresStatusChecks requiredStatusCheckContexts requiredApprovingReviewCount requiresConversationResolution}}
     rulesets(first:50){nodes{target enforcement conditions{refName{include exclude}} rules(first:50){nodes{type parameters{
       ... on RequiredStatusChecksParameters{requiredStatusChecks{context}}
       ... on PullRequestParameters{requiredApprovingReviewCount requiredReviewThreadResolution}}}}}}}}")

;; --- snapshots ---------------------------------------------------------------

(defn ms [iso] (when iso (js/Date.parse iso)))
(defn- login [x] (get-in x [:author :login] "ghost")) ; whose account was deleted
(defn- in-repo [slug] ["in" (repo-id slug)])

(defn- in-clones
  "Edges to what `->id` makes of each local clone's folder."
  [clones rel ->id]
  (for [dir clones] [rel (->id dir)]))

(defn- to-file [clones rel p]
  (when p (in-clones clones rel #(files/file-id (path/join % p)))))

(defn- to-commit [clones rel sha]
  (when sha (in-clones clones rel #(str "commit:" % "#" sha))))

(defn- comment-id [{:keys [id]}] (str "comment:" id))
(defn- review-id [{:keys [id]}] (str "review:" id))

(defn- describe-comment
  "`about` says what it is on, in words. `edges` lead to what else it belongs to."
  [slug on about edges {:keys [id url createdAt] :as c}]
  (store/snapshot (comment-id c) :comment (str (login c) " on " about)
                  {:github/repo slug :github/node id :github/url url
                   :github/author (login c) :github/created (ms createdAt)}
                  (cons ["on" on] edges)))

(defn- in-order
  "Links each of `snapshots`, which are of one conversation, to the one before it."
  [snapshots]
  (let [sorted (sort-by (juxt (comp :github/created :attrs) :resource/id) snapshots)]
    (map (fn [before s]
           (cond-> s before (update :edges conj ["follows" (:resource/id before)])))
         (cons nil sorted) sorted)))

(defn- thread-attrs [slug {:keys [id number title url state createdAt labels comments] :as x}]
  {:github/repo slug :github/node id :github/number number :github/title title :github/url url
   :github/state (str/lower-case state) :github/author (login x) :github/created (ms createdAt)
   :github/labels (not-empty (mapv :name (:nodes labels)))
   :github/comments (:totalCount comments)})

(defn- describe-issue [slug clones {:keys [number title comments] :as issue}]
  (let [id (issue-id slug number)]
    (cons (store/snapshot id :issue (str "#" number " " title)
                          (thread-attrs slug issue) [(in-repo slug)])
          (in-order (map #(describe-comment slug id (str "#" number) nil %) (:nodes comments))))))

(def ^:private verdicts
  {"APPROVED" "approved" "CHANGES_REQUESTED" "requested changes on"
   "COMMENTED" "reviewed" "DISMISSED" "had a review dismissed on"})

(defn- draft? [review] (= "PENDING" (:state review))) ; your own, not sent yet

(defn- describe-review [slug n {:keys [id url state createdAt] :as review}]
  (store/snapshot (review-id review) :review (str (login review) " " (verdicts state) " #" n)
                  {:github/repo slug :github/node id :github/url url
                   :github/author (login review) :github/created (ms createdAt)
                   :github/verdict (str/lower-case (str/replace state "_" " "))}
                  [["reviews" (pr-id slug n)]]))

(defn- describe-thread
  "Review comments about the same lines, or nil if none has been sent yet."
  [slug clones n {:keys [id isResolved isOutdated line originalLine comments] file :path}]
  (when-let [[start :as said] (seq (remove (comp draft? :pullRequestReview) (:nodes comments)))]
    (let [tid   (str "thread:" id)
          ;; outdated ones have no line in the file as it is now
          line  (or line originalLine)
          about (cond-> (path/basename file) line (str ":" line))]
      (cons (store/snapshot tid :thread about
                            {:github/repo slug :github/node id :github/url (:url start)
                             :github/state (if isResolved "resolved" "unresolved")
                             :github/outdated? (when isOutdated true)
                             :github/author (login start) :github/created (ms (:createdAt start))
                             :github/file file :github/line line
                             :github/comments (- (:totalCount comments)
                                                 (- (count (:nodes comments)) (count said)))}
                            (cons ["on" (pr-id slug n)] (to-file clones "about" file)))
            (in-order (for [{review :pullRequestReview :as c} said]
                        (describe-comment slug tid about
                                          (when review [["part of" (review-id review)]]) c)))))))

(defn- in-clone? [clones sha]
  (some #(= :git (store/source-of (str "commit:" % "#" sha))) clones))

(defn- lone-commit-id [slug sha] (str "commit:" slug "#" sha))

(defn- describe-commit
  "One of a pull request that no clone has, as when its branch is gone or in a fork. `lone?`
  says which others those are."
  [slug n lone? {:keys [oid url messageHeadline committedDate author parents]}]
  (store/snapshot (lone-commit-id slug oid) :commit (str (subs oid 0 (min 7 (count oid))) " " messageHeadline)
                  {:github/repo slug :github/url url :git/sha oid :git/subject messageHeadline
                   :git/author (or (:name author) (get-in author [:user :login])) :git/committed (ms committedDate)}
                  (cons ["only in" (pr-id slug n)]
                        (for [{p :oid} (:nodes parents) :when (lone? p)] ["child of" (lone-commit-id slug p)]))))

;; --- what a pull request waits for -------------------------------------------

(defn- in-words [answer] (some-> answer str/lower-case (str/replace "_" " ")))

(defn- covers?
  "Whether `pattern` is for a branch: * is anything but a slash in it, and ** anything."
  [pattern branch]
  (some? (re-matches (re-pattern (-> pattern
                                     (str/replace #"[.+^${}()|\[\]\\]" "\\$&")
                                     (str/replace #"\*\*/|\*\*|\*|\?" {"**/" "(?:.*/)?" "**" ".*" "*" "[^/]*" "?" "[^/]"})))
                     branch)))

(def ^:private no-hindrance
  "Rules that a finished pull request can't be held up by."
  #{"DELETION" "NON_FAST_FORWARD" "CREATION" "UPDATE" "COPILOT_CODE_REVIEW"})

(defn- protection
  "One rule in the older of the two ways that GitHub has."
  [branch {:keys [requiresStatusChecks requiredStatusCheckContexts requiredApprovingReviewCount
                  requiresConversationResolution]}]
  {:branches [branch] :approvals requiredApprovingReviewCount :threads? requiresConversationResolution
   :checks   (when-not (false? requiresStatusChecks) requiredStatusCheckContexts)})

(defn- ruleset [default-branch {:keys [conditions] {its :nodes} :rules}]
  (let [names (fn [refs] (for [r refs] (case r "~DEFAULT_BRANCH" default-branch "~ALL" "**" (str/replace r #"^refs/heads/" ""))))
        of    (fn [type] (:parameters (first (filter #(= type (:type %)) its))))
        pulls (of "PULL_REQUEST")]
    {:branches  (names (get-in conditions [:refName :include]))
     :except    (names (get-in conditions [:refName :exclude]))
     :checks    (map :context (:requiredStatusChecks (of "REQUIRED_STATUS_CHECKS")))
     :approvals (:requiredApprovingReviewCount pulls)
     :threads?  (:requiredReviewThreadResolution pulls)
     :others    (map in-words (remove (conj no-hindrance "PULL_REQUEST" "REQUIRED_STATUS_CHECKS") (map :type its)))}))

(defn rules
  "What has to be so before anything is merged: each with the :branches it is for and what it
  asks for. Where there may be more than your account can see, one is :hidden?."
  [{:keys [viewerCanAdminister defaultBranchRef branchProtectionRules rulesets]}]
  (let [main (:name defaultBranchRef)
        tidy (fn [rule] (into {} (for [[k v] rule
                                       :let [v (if (coll? v) (vec (sort (distinct (remove nil? v)))) v)]
                                       :when (not (contains? #{nil false 0 []} v))]
                                   [k v])))]
    (->> (concat (for [{:keys [pattern] :as rule} (:nodes branchProtectionRules)] (protection pattern rule))
                 (when-let [rule (and (not viewerCanAdminister) (:refUpdateRule defaultBranchRef))] [(protection main rule)])
                 (for [{:keys [target enforcement] :as found} (:nodes rulesets)
                       :when (and (= "BRANCH" target) (= "ACTIVE" enforcement))]
                   (ruleset main found)))
         (map tidy)
         (filter #(some % [:checks :threads? :approvals :others]))
         (concat (when-not viewerCanAdminister [(tidy {:branches ["**"] :except [main] :hidden? true})]))
         (sort-by pr-str)
         vec)))

(defn rules-for
  "What `rules` ask of a merge into `branch`, or nil if that isn't known."
  [rules branch]
  (when (and rules branch)
    (let [its (filter (fn [{:keys [branches except]}]
                        (and (some #(covers? % branch) branches) (not-any? #(covers? % branch) except)))
                      rules)]
      (when-not (some :hidden? its)
        {:checks (set (mapcat :checks its)) :threads? (boolean (some :threads? its))}))))

(defn stacked
  "`pulls`, each with the one :below it: the one whose branch it is to be merged into. GitHub tells
  the branch; whose it is follows from the name. Not for the default branch, nor for one that
  several were merged from: on such a branch the work of many is collected."
  [default-branch pulls]
  (let [heads (group-by :headRefName (remove :isCrossRepository pulls))]
    (for [{:keys [number baseRefName] :as pull} pulls
          :let [same  (when (not= default-branch baseRefName) (heads baseRefName))
                below (when-not (next (filter #(= "MERGED" (:state %)) same))
                        (first (sort-by (juxt #(.indexOf #js ["OPEN" "MERGED" "CLOSED"] (:state %)) (comp - :number))
                                        (remove #(= number (:number %)) same))))]]
      (cond-> pull below (assoc :below (select-keys below [:number :state]))))))

(defn check-results
  "{name :passed, :running or :failed}, by the run of each that was started last."
  [{{:keys [nodes]} :contexts}]
  (letfn [(result [{:keys [status conclusion state]}]
            (cond (#{"SUCCESS" "NEUTRAL" "SKIPPED"} (or conclusion state)) :passed
                  (or (#{"PENDING" "EXPECTED"} state)
                      (not (contains? #{nil "COMPLETED"} status)))         :running
                  :else                                                    :failed))]
    (->> nodes
         ;; one that is still in the queue has no start. Of two at once the worse one counts
         (sort-by (fn [c] [(or (:startedAt c) (:createdAt c) "later") ({:passed 0 :running 1 :failed 2} (result c))]))
         (into {} (map (juxt #(or (:name %) (:context %)) result))))))

(defn- unmet
  "The checks that `rules` ask for by what became of them, also those :missing."
  [rules results all-there?]
  (group-by #(results % (when all-there? :missing)) (sort (:checks rules))))

(defn- turns
  "Who has to do something about the open threads: #{:author :reviewer}, or one of them. It is
  the reviewer once the author had the last word, but a bot has nothing to add, and the
  author can resolve what it began. So can they what somebody began of whom older files don't
  say which of the two they are."
  [author threads]
  (set (for [{:keys [isResolved comments]} threads
             :let  [said  (remove (comp draft? :pullRequestReview) (:nodes comments))
                    begun (:author (first said))]
             :when (and (seq said) (not isResolved))]
         (if (and (= "User" (:__typename begun)) (not= author (:login begun)) (= author (login (last said))))
           :reviewer
           :author))))

(defn waits-for
  "All that keeps an open pull request from being merged, what has to come first in front, in
  words that go after \"waits for\". `below` is the state of the one below it, `required` the
  checks it needs by what became of them, `turns` whose it is to do something about open threads,
  and `rules` nil when they aren't known."
  [{:keys [below draft? conflicting? required decision turns rules merge-state]}]
  (let [free?  (contains? #{"clean" "unstable" "has hooks"} merge-state)
        ruled? (fn [x] (and x (not free?))) ; GitHub knows its rules better
        open?  (ruled? (:threads? rules))
        found  (for [[reason so?]
                     [["another pull request"      (= "OPEN" below)]
                      ["a new base"                (#{"MERGED" "CLOSED"} below)]
                      ["its author to finish it"   draft?]
                      ["conflicts to be resolved"  conflicting?]
                      ["a required check"          (ruled? (or (:failed required) (:missing required)))]
                      ["requested changes"         (= "changes requested" decision)]
                      ["threads to be resolved"    (and open? (:author turns))]
                      ["a reviewer"                (or (= "review required" decision) (and open? (= #{:reviewer} turns)))]
                      ["an update from its base"   (= "behind" merge-state)]
                      ["required checks to finish" (ruled? (:running required))]]
                     :when so?]
                 reason)]
    (cond (seq found)                  (vec found)
          free?                        ["nobody"]
          (not= "blocked" merge-state) ["unknown"]
          rules                        ["something GitHub doesn't name"]
          :else                        ["rules you can't see"])))

(def ^:private live-attrs
  [:github/conflicting? :github/merge-state :github/checks :github/failing-checks :github/failing-required
   :github/missing-required :github/waits-for :github/waits-also])

(defn- standing
  "Where an open pull request stands. Whether it can be merged GitHub only works out after being
  asked, and says UNKNOWN until then. That is no news: what was known before stands. So does all
  of it when GitHub told nothing about this one, as when it was opened a moment ago."
  [slug {:keys [number isDraft mergeable mergeStateStatus reviewDecision statusCheckRollup reviewThreads below rules]
         :as pull}]
  (let [before       (:attrs (store/resource (pr-id slug number)))
        conflicting? (if (= "UNKNOWN" mergeable) (:github/conflicting? before) (when (= "CONFLICTING" mergeable) true))
        merge-state  (if (contains? #{nil "UNKNOWN"} mergeStateStatus) (:github/merge-state before) (in-words mergeStateStatus))
        merge-state  (when (or conflicting? (not= "dirty" merge-state)) merge-state)
        results      (check-results statusCheckRollup)
        {:keys [nodes totalCount]} (:contexts statusCheckRollup)
        required     (unmet rules results (<= (or totalCount 0) (count nodes)))
        decision     (in-words reviewDecision)
        [reason & more] (waits-for {:below (:state below) :draft? isDraft :conflicting? conflicting? :required required
                                    :decision decision :turns (turns (login pull) (:nodes reviewThreads))
                                    :rules rules :merge-state merge-state})]
    (if (contains? pull :mergeable)
      {:github/conflicting?     conflicting?
       :github/merge-state      merge-state
       :github/checks           (some-> (:state statusCheckRollup) str/lower-case)
       :github/failing-checks   (not-empty (vec (sort (keep (fn [[k v]] (when (= :failed v) k)) results))))
       :github/failing-required (:failed required)
       :github/missing-required (:missing required)
       :github/decision         decision
       :github/waits-for        reason
       :github/waits-also       (some-> more vec)}
      (merge {:github/waits-for "unknown" :github/decision decision} (select-keys before live-attrs)))))

(defn- at-commit?
  "Whether a branch of a clone points to a commit. Of a pull request from `main` to `main` the one is
  in a fork, and the `main` of a clone is mostly the other."
  [clone branch sha]
  (contains? (:edges (store/resource (str "branch:" clone "#" branch))) ["points to" (str "commit:" clone "#" sha)]))

(defn describe-pull
  [slug clones {:keys [number title state isDraft viewerDidAuthor headRefName headRefOid
                       baseRefName below mergeCommit files closingIssuesReferences comments reviews
                       reviewThreads commits]
                :as pull}]
  (let [id    (pr-id slug number)
        its   (map :commit (:nodes commits))
        lone? (into #{} (comp (map :oid) (remove #(in-clone? clones %))) its)]
    (concat
     [(store/snapshot id :pull-request (str "#" number " " title)
                      (merge (thread-attrs slug pull)
                             {:github/branch headRefName
                              :github/base   baseRefName
                              :github/draft? (when isDraft true)
                              :github/yours? (when viewerDidAuthor true)}
                             (when (= "OPEN" state) (standing slug pull)))
                      (concat [(in-repo slug)]
                              (when below [["stacked on" (pr-id slug (:number below))]])
                              (to-commit clones "ends at" headRefOid)
                              (to-commit clones "merged as" (:oid mergeCommit))
                              ;; also to where it could turn up, so that the git adapter looks for it
                              (mapcat #(to-commit clones "has commit" (:oid %)) its)
                              (for [sha lone?] ["has commit" (lone-commit-id slug sha)])
                              ;; someone else's may have the name of one of yours
                              (when (and viewerDidAuthor headRefName)
                                (in-clones (cond->> clones (= headRefName baseRefName) (filter #(at-commit? % headRefName headRefOid)))
                                           "comes from" #(str "branch:" % "#" headRefName)))
                              (mapcat #(to-file clones "changes" (:path %)) (:nodes files))
                              (for [{:keys [number repository]} (:nodes closingIssuesReferences)]
                                ["closes" (issue-id (:nameWithOwner repository) number)])))]
     (in-order (concat (map #(describe-comment slug id (str "#" number) nil %) (:nodes comments))
                       (map #(describe-review slug number %) (remove draft? (:nodes reviews)))))
     (mapcat #(describe-thread slug clones number %) (:nodes reviewThreads))
     (for [c its :when (lone? (:oid c))] (describe-commit slug number lone? c)))))

(defn failing-workflows
  "Ids of workflows whose newest finished run on the default branch failed. `runs`
  are newest first. A pull request's branch in a fork may have the same name."
  [runs]
  (->> runs
       (remove #(str/starts-with? (:event %) "pull_request"))
       (filter #(#{"success" "failure" "timed_out" "startup_failure"} (:conclusion %)))
       (group-by :workflow_id)
       (keep (fn [[id [newest]]] (when (not= "success" (:conclusion newest)) id)))
       set))

(defn- describe-workflow [slug clones failing {:keys [id name path state html_url]}]
  (store/snapshot (workflow-id id) :workflow name
                  {:github/repo slug :github/url html_url :github/state state :github/file path
                   :github/failing? (when (and (failing id) (= "active" state)) true)}
                  (cons (in-repo slug)
                        ;; some are GitHub's own and have no file
                        (when (str/starts-with? path ".github/")
                          (to-file clones "defined in" path)))))

(defn- describe-run [slug clones {:keys [id name run_number event status conclusion head_branch head_sha
                                         html_url created_at workflow_id pull_requests]}]
  (store/snapshot (str "run:" id) :run (str name " " run_number)
                  {:github/repo slug :github/run id :github/url html_url :github/trigger event
                   :github/status status :github/conclusion conclusion :github/branch head_branch
                   :github/created (ms created_at)}
                  (concat [["run of" (workflow-id workflow_id)]]
                          (to-commit clones "ran on" head_sha)
                          (for [{:keys [url]} pull_requests
                                :let [[_ slug n] (re-find #"/repos/([^/]+/[^/]+)/pulls/(\d+)$" (str url))]
                                :when n]
                            ["checks" (pr-id slug n)]))))

(defn- describe-runner [slug {:keys [id name os status busy]}]
  (store/snapshot (str "runner:" slug "#" id) :runner name
                  {:github/repo slug :github/os os :github/status status :github/busy? (when busy true)}
                  [["works for" (repo-id slug)]]))

(defn- describe-alert
  "Picks named fields. A secret scanning alert can include the secret itself."
  [slug clones type {:keys [number html_url created_at] :as alert}]
  (let [[title severity file]
        (case type
          "dependabot"
          (let [{:keys [security_advisory dependency]} alert]
            [(str (get-in dependency [:package :name]) ": " (:summary security_advisory))
             (:severity security_advisory)
             (:manifest_path dependency)])
          "code-scanning"
          (let [{:keys [rule most_recent_instance]} alert]
            [(:description rule)
             (or (:security_severity_level rule) (:severity rule))
             (get-in most_recent_instance [:location :path])])
          "secret-scanning"
          [(str "Leaked secret: " (or (:secret_type_display_name alert) (:secret_type alert)))
           "critical" nil])]
    (store/snapshot (str "alert:" type ":" slug "#" number) :alert title
                    {:github/repo slug :github/alert type :github/number number :github/url html_url
                     :github/severity severity :github/created (ms created_at) :github/file file}
                    (cons (in-repo slug) (to-file clones "found in" file)))))

(defn- describe-advisory [slug {:keys [ghsa_id summary severity state html_url created_at]}]
  (store/snapshot (str "alert:advisory:" slug "#" ghsa_id) :alert summary
                  {:github/repo slug :github/alert "advisory" :github/advisory ghsa_id
                   :github/url html_url :github/severity severity :github/state state
                   :github/created (ms created_at)}
                  [(in-repo slug)]))

(defn- rules-now
  "Those that were read last stand when they can't be read now."
  [slug answers]
  (or (get-in answers [:rules :found]) (get-in (store/resource (repo-id slug)) [:attrs :github/rules])))

(defn describe-talks
  "The issues and pull requests, with all that was said in them."
  [slug clones default-branch rules {:keys [issues pulls]}]
  (concat (mapcat #(describe-issue slug clones %) issues)
          (for [pull  (stacked default-branch pulls)
                found (describe-pull slug clones (assoc pull :rules (rules-for rules (:baseRefName pull))))]
            found)))

(defn- describe-rest
  "All else about one repository. `answers` are what `ask` resolved to, by topic."
  [slug clones overview rules {:keys [workflows runs default-runs runners] :as answers}]
  (let [{:keys [nameWithOwner url isPrivate isArchived defaultBranchRef parent
                openIssues openPulls]} overview
        failing (failing-workflows (get-in default-runs [:found :workflow_runs]))]
    (concat
     [(store/snapshot (repo-id slug) :github-repo nameWithOwner
                      {:github/repo slug :github/url url :github/private? isPrivate
                       :github/archived? (when isArchived true)
                       :github/default-branch (:name defaultBranchRef)
                       ;; the git adapter says which clones don't have it
                       :github/head (get-in defaultBranchRef [:target :oid])
                       :github/open-issues (:totalCount openIssues)
                       :github/open-pull-requests (:totalCount openPulls)
                       :github/rules rules
                       ;; so that "no alerts" is not mistaken for "all clear"
                       :github/not-shown
                       (not-empty (into (cond-> [] (empty? clones) (conj "Files and branches: there is no clone of it in your folders"))
                                        cat
                                        [(cond (nil? rules)          ["Merge rules: not known yet"]
                                              (some :hidden? rules) ["Merge rules of other branches: your account may not see them"]
                                              :else                 [])
                                        (for [[k label] [[:workflows "Workflows"]
                                                         [:runs "Workflow runs"]
                                                         [:runners "Runners"]
                                                         [:dependabot "Dependabot alerts"]
                                                         [:code-scanning "Code scanning alerts"]
                                                         [:secret-scanning "Secret scanning alerts"]
                                                         [:advisories "Security advisories"]]
                                              :let [reason (:refused (answers k))]
                                              :when reason]
                                          (str label ": " reason))]))}
                      (when parent [["fork of" (repo-id (:nameWithOwner parent))]]))]
     (map #(describe-workflow slug clones failing %) (get-in workflows [:found :workflows]))
     (map #(describe-run slug clones %) (get-in runs [:found :workflow_runs]))
     (map #(describe-runner slug %) (get-in runners [:found :runners]))
     (for [type ["dependabot" "code-scanning" "secret-scanning"]
           alert (:found (answers (keyword type)))]
       (describe-alert slug clones type alert))
     (map #(describe-advisory slug %)
          (remove #(#{"closed" "withdrawn"} (:state %)) (get-in answers [:advisories :found]))))))

(defn describe
  "Everything about one repository, of which `talks` has the :issues and :pulls."
  [slug clones overview talks answers]
  (let [rules (rules-now slug answers)]
    (concat (describe-rest slug clones overview rules answers)
            (describe-talks slug clones (get-in overview [:defaultBranchRef :name]) rules talks))))

(defn- topics [slug default-branch]
  (let [at #(str "repos/" slug "/" %)]
    {:workflows       (at "actions/workflows?per_page=100")
     :runs            (at "actions/runs?per_page=20")
     :default-runs    (at (str "actions/runs?per_page=50&status=completed&branch="
                               (js/encodeURIComponent (or default-branch "main"))))
     :runners         (at "actions/runners?per_page=100")
     :dependabot      (at "dependabot/alerts?state=open&per_page=50")
     :code-scanning   (at "code-scanning/alerts?state=open&per_page=50")
     :secret-scanning (at "secret-scanning/alerts?state=open&per_page=50&hide_secret=true")
     :advisories      (at "security-advisories?per_page=30")}))

(defn up-to-date
  "`pulls`, by number, with what `live` says of them now."
  [pulls live]
  (reduce (fn [pulls {:keys [number reviewThreads] :as now}]
            (if-not (pulls number)
              pulls
              (let [state (into {} (map (juxt :id identity)) (:nodes reviewThreads))]
                (update pulls number
                        #(-> (merge % (dissoc now :reviewThreads))
                             (update-in [:reviewThreads :nodes] (partial mapv (fn [t] (merge t (state (:id t)))))))))))
          pulls live))

(defn- live
  "Resolves to what GitHub says now of every open pull request and of those merged last. Asks
  for fewer at a time if that is too much."
  ([vars] (live vars at-a-time nil []))
  ([vars n after found]
   (.then (graphql (live-query n after) (cond-> vars after (assoc :after after)))
          (fn [{{:keys [open merged]} :repository}]
            (let [found (into found cat [(:nodes open) (:nodes merged)])
                  {:keys [hasNextPage endCursor]} (:pageInfo open)]
              (if hasNextPage (live vars n endCursor found) found)))
          (fn [e]
            (if (and (< 1 n) (conversations/overloaded? e))
              (live vars (quot n 2) after found)
              (throw e))))))

(defn- besides
  "Resolves to {:found what `promise` resolves to}, or to {:trouble why it doesn't}. For what
  the rest can do without."
  [what promise]
  (.then promise
         (fn [found] {:found found})
         (fn [e] {:trouble (str what ": " (ex-message e))})))

(defn- catch-up!
  "Resolves to how many conversations are :left to be read, and the :trouble there was with
  what older files lack."
  [slug]
  (.then (conversations/catch-up! graphql slug)
         (fn [left]
           (.then (besides "branches of pull requests" (conversations/fill-in! graphql slug))
                  #(assoc % :left left)))))

(defn- author-of [{:keys [attrs]}]
  (let [who (:github/author attrs)]
    (when (not= "ghost" who) who))) ; many accounts, all deleted

(defn- person-id [who] (str "person:" (str/lower-case who)))
(defn- person [who] (store/snapshot (person-id who) :person who {} []))
(defn- with-author [s] (let [who (author-of s)] (cond-> s who (update :edges conj ["written by" (person-id who)]))))

(defn with-people
  "Links each of `snapshots` to who wrote it, and adds those people. They belong to no
  repository, so this is for all of them together."
  [snapshots]
  (concat (map with-author snapshots) (map person (distinct (keep author-of snapshots)))))

;; A sync mostly finds nothing new, and describing thousands of conversations again to see that
;; took it most of its time. So of what was described it remembers from what, and the ids.
;; {:version of all that GitHub told, :slugs, :parts {[slug what] {:from :ids :authors}}}
(defonce ^:private told (atom nil))

(defn- part
  "What is to be known of some snapshots, one after the other a repository at a time, as all of
  them take a lot of memory: their :ids, their :authors, and those that are :news."
  [snapshots from]
  (let [all (vals (into {} (map (juxt :resource/id with-author)) snapshots))]
    {:from from :ids (mapv :resource/id all) :authors (into #{} (keep author-of) all) :news (store/news :github all)}))

(defn- last-known [slug]
  (->> (store/of-repo :github slug)
       (map #(dissoc % :source))))

(defn with-unread
  "`snapshots`, and while some conversations are `left` to be read also what was known of
  this repository before: the first time, those that changed last come in last."
  [slug left snapshots]
  (if (pos? left)
    (let [read? (into #{} (map :resource/id) snapshots)]
      (concat snapshots (remove (comp read? :resource/id) (last-known slug))))
    snapshots))

(defn- talks-part
  "Of the conversations. The same as `before` if nothing that they are described from changed."
  [slug clones overview rules now left before]
  (let [branch (get-in overview [:defaultBranchRef :name])
        from   [(conversations/revision slug) now branch rules
                ;; which commits and branches are in a clone
                (into {} (for [c clones] [c (store/mark-of-repo :git c [:commit :branch])]))]]
    (if (and (zero? left) before (= from (:from before)))
      before
      (let [{:keys [issues pulls]} (conversations/of-repo slug)
            found (part (with-unread slug left (describe-talks slug clones branch rules {:issues (vals issues) :pulls (vals (up-to-date pulls now))}))
                        (when (zero? left) from))]
        (conversations/release! slug)
        found))))

(defn- scan
  "Resolves to {:parts, :left, :troubles}: :left is how many conversations are still to be read, and
  :troubles what went wrong with what isn't needed for the rest. `before` has the parts of the last
  time that still go."
  [slug clones before]
  (let [[owner name] (str/split slug #"/")
        vars {:o owner :n name}]
    (-> (graphql overview-query vars)
        (.then
         (fn [{overview :repository}]
           (let [asked (seq (topics slug (get-in overview [:defaultBranchRef :name])))]
             (.then (js/Promise.all
                     (into-array (list* (catch-up! slug)
                                        (live vars)
                                        (besides "merge rules" (.then (graphql rules-query vars) (comp rules :repository)))
                                        (map (comp ask val) asked))))
                    (fn [[caught-up now rules & answers]]
                      (let [answers (assoc (zipmap (map key asked) answers) :rules rules)
                            rules   (rules-now slug answers)
                            left    (:left caught-up)]
                        {:left     left
                         :troubles (keep :trouble [caught-up (:rules answers)])
                         :parts    {[slug :rest]  (part (describe-rest slug clones overview rules answers) nil)
                                    [slug :talks] (talks-part slug clones overview rules now left (before [slug :talks]))}}))))))
        (.catch
         (fn [e]
           (if (str/includes? (ex-message e) "Could not resolve to a Repository")
             {:left 0
              :parts {[slug :rest] (part [(store/snapshot (repo-id slug) :github-repo slug
                                                          {:github/repo slug
                                                           :github/not-shown ["Everything: it doesn't exist, or your account may not see it"]}
                                                          [])] nil)}}
             (throw e)))))))

;; --- polling -----------------------------------------------------------------

(defn clones
  "{\"owner/name\" [folder ...]}, from the remotes the git adapter found."
  []
  (reduce (fn [m [slug dir]] (update m slug (fnil conj []) dir))
          (sorted-map)
          (sort (for [{:keys [edges attrs]} (store/resources-from :git [:repo])
                      [rel to] edges
                      :when (= "hosted at" rel)]
                  [(subs to (count "github:")) (:git/repo attrs)]))))

(defn- wait-ms
  "Two minutes, or longer with many repositories: GitHub allows 5,000 requests an hour."
  [repos]
  (max 120000 (* 30000 (count repos))))

(defn- not-cloned [[slug {:keys [nameWithOwner url isPrivate isArchived]}]]
  (store/snapshot (repo-id slug) :github-repo nameWithOwner
                  {:github/repo slug :github/url url :github/private? isPrivate :github/archived? (when isArchived true)
                   :github/not-shown ["Issues, pull requests and all else: it isn't yours, and there is no clone of it in your folders"]}
                  []))

;; Survives a hot reload, which would otherwise ask for everything again.
(defonce ^:private asked (atom {:repos nil :at 0}))

(defn- record!
  "Has the log be about these parts, which are in order. What is in several is as the last one has it,
  as a renamed repository can be found under both names. They were made from `version` on."
  [parts slugs version]
  (let [owner (js/Map.) same? (= version (store/version :github))]
    (doseq [[k {:keys [ids]}] parts, id ids] (.set owner id k))
    (let [people  (map person (into #{} (mapcat (comp :authors val)) parts))
          news    (for [[k {:keys [news]}] parts, s news :when (= k (.get owner (:resource/id s)))] s)]
      (doseq [p people] (.set owner (:resource/id p) :people))
      (store/update! :github (into (vec news) people) (store/gone :github owner))
      ;; if someone else took any of it meanwhile, all is compared the next time
      (reset! told (when same?
                     {:version (store/version :github) :slugs slugs
                      :parts   (into {} (for [[k part] parts] [k (dissoc part :news)]))})))))

(defn poll!
  "Cheap to call often: asks GitHub when it is time to, or when remotes changed. `others` is {slug repository}
  of some without a clone. Of those that aren't yours only the name is shown: they can have tens of thousands of issues."
  ([on-status] (poll! on-status {}))
  ([on-status others]
   (let [repos  (into (clones) (comp (filter (comp :mine? val)) (remove (comp (clones) key)) (map (fn [[slug]] [slug []]))) others)
         others (into (sorted-map) (remove (comp repos key)) others)
         now    (js/Date.now)]
     (when (or (not= repos (:repos @asked)) (not= others (:others @asked)) (> (- now (:at @asked)) (wait-ms repos)))
       (reset! asked {:repos repos :others others :at now})
       (let [slugs   (vec (keys repos))
             version (store/version :github)
             {:keys [parts] :as before} @told
             ;; if anyone else told of what was GitHub's, all is compared
             before  (if (and (= version (:version before)) (= slugs (:slugs before))) parts {})]
         ;; one repository at a time, which is what GitHub asks of its clients
         (-> (reduce (fn [waiting [slug dirs]]
                       (.then waiting
                              (fn [acc]
                                (-> (scan slug dirs before)
                                    (.then (fn [{:keys [parts left troubles]}]
                                             (-> acc
                                                 (update :troubles into (map #(str slug ": " %)) troubles)
                                                 (update :parts into (sort-by key parts))
                                                 (update :left + left))))
                                    (.catch (fn [e]
                                              (-> acc
                                                  (update :parts into (or (seq (filter (fn [[[s]]] (= s slug)) before))
                                                                          {[slug :talks] (part (last-known slug) nil)}))
                                                  (update :errors conj (str slug ": " (ex-message e))))))))))
                     (js/Promise.resolve {:parts [] :errors [] :troubles [] :left 0})
                     repos)
             (.then (fn [{:keys [parts errors troubles left]}]
                      ;; a long history comes in parts, each shown before the next is asked for
                      (when (and (pos? left) (empty? errors)) (swap! asked assoc :at 0))
                      ;; first, as one that was renamed may have a clone under its other name
                      (record! (concat {[:others :rest] (part (map not-cloned others) nil)} parts) slugs version)
                      (if-let [all (seq (concat errors troubles))]
                        (on-status :unavailable (str/join "\n" all))
                        (on-status :ok nil))))))))))

;; --- one resource ------------------------------------------------------------

(defn url
  "Where it is on github.com. Checked, because the system opens whatever it is given."
  [{:keys [attrs]}]
  (let [u (:github/url attrs)]
    (if (and u (str/starts-with? u "https://github.com/"))
      u
      (throw (js/Error. "It has no page on GitHub")))))
