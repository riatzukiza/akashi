(ns akashi.main.github
  "What GitHub knows about the repositories in the workspace, through the gh CLI and
  its login. Only reads. Titles, names and states are recorded; what people wrote in
  issues, comments and alerts is only fetched on inspection."
  (:require ["path" :as path]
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

(defn- gh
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

(defn- parse [json] (js->clj (js/JSON.parse json) :keywordize-keys true))

(defn- graphql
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
     nameWithOwner url isPrivate isArchived defaultBranchRef{name} parent{nameWithOwner}
     openIssues:issues(states:OPEN){totalCount}
     openPulls:pullRequests(states:OPEN){totalCount}
     issues(first:50,states:OPEN,orderBy:{field:UPDATED_AT,direction:DESC}){nodes{
       id number title url state createdAt author{login}
       labels(first:10){nodes{name}}
       comments(last:5){totalCount nodes{id url createdAt author{login}}}}}}}")

(def ^:private pulls-query
  "query($o:String!,$n:String!){repository(owner:$o,name:$n){
     open:pullRequests(first:50,states:OPEN,orderBy:{field:UPDATED_AT,direction:DESC}){nodes{...pull}}
     merged:pullRequests(first:20,states:MERGED,orderBy:{field:UPDATED_AT,direction:DESC}){nodes{...pull}}}}
   fragment pull on PullRequest{
     id number title url state isDraft createdAt author{login} viewerDidAuthor
     mergeable reviewDecision headRefName headRefOid mergeCommit{oid}
     statusCheckRollup{state}
     labels(first:10){nodes{name}}
     files(first:50){nodes{path}}
     closingIssuesReferences(first:5){nodes{number repository{nameWithOwner}}}
     comments(last:5){totalCount nodes{id url createdAt author{login}}}
     reviews(last:10){nodes{id url state createdAt author{login}
       comments(first:5){nodes{id url path createdAt author{login}}}}}}")

;; --- snapshots ---------------------------------------------------------------

(defn- ms [iso] (when iso (js/Date.parse iso)))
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

(defn- describe-comment [slug clones n on {:keys [id url createdAt] :as c}]
  (store/snapshot (str "comment:" id) :comment (str (login c) " on #" n)
                  {:github/repo slug :github/node id :github/url url
                   :github/author (login c) :github/created (ms createdAt)
                   :github/file (:path c)}
                  (cons ["on" on] (to-file clones "about" (:path c)))))

(defn- thread-attrs [slug {:keys [id number title url state createdAt labels comments] :as x}]
  {:github/repo slug :github/node id :github/number number :github/title title :github/url url
   :github/state (str/lower-case state) :github/author (login x) :github/created (ms createdAt)
   :github/labels (not-empty (mapv :name (:nodes labels)))
   :github/comments (:totalCount comments)})

(defn- describe-issue [slug clones {:keys [number title comments] :as issue}]
  (let [id (issue-id slug number)]
    (cons (store/snapshot id :issue (str "#" number " " title)
                          (thread-attrs slug issue) [(in-repo slug)])
          (map #(describe-comment slug clones number id %) (:nodes comments)))))

(def ^:private verdicts
  {"APPROVED" "approved" "CHANGES_REQUESTED" "requested changes on"
   "COMMENTED" "reviewed" "DISMISSED" "had a review dismissed on"})

(defn- describe-review [slug clones n {:keys [id url state createdAt comments] :as review}]
  (let [rid (str "review:" id)]
    (cons (store/snapshot rid :review (str (login review) " " (verdicts state) " #" n)
                          {:github/repo slug :github/node id :github/url url
                           :github/author (login review) :github/created (ms createdAt)
                           :github/verdict (str/lower-case (str/replace state "_" " "))}
                          [["reviews" (pr-id slug n)]])
          (map #(describe-comment slug clones n rid %) (:nodes comments)))))

(defn- mergeable
  "GitHub works this out after being asked and says UNKNOWN until then, which is
  no news: what was known before stands."
  [id answer]
  (case answer
    "CONFLICTING" true
    "UNKNOWN"     (get-in (store/resource id) [:attrs :github/conflicting?])
    nil))

(defn describe-pull
  [slug clones {:keys [number title state isDraft viewerDidAuthor reviewDecision headRefName headRefOid
                       mergeCommit statusCheckRollup files closingIssuesReferences comments reviews]
                :as pull}]
  (let [id    (pr-id slug number)
        open? (= "OPEN" state)]
    (concat
     [(store/snapshot id :pull-request (str "#" number " " title)
                      (merge (thread-attrs slug pull)
                             {:github/branch headRefName
                              :github/draft? (when isDraft true)
                              :github/yours? (when viewerDidAuthor true)}
                             (when open?
                               {:github/conflicting? (mergeable id (:mergeable pull))
                                :github/checks (some-> (:state statusCheckRollup) str/lower-case)
                                :github/decision (some-> reviewDecision str/lower-case
                                                         (str/replace "_" " "))}))
                      (concat [(in-repo slug)]
                              (to-commit clones "ends at" headRefOid)
                              (to-commit clones "merged as" (:oid mergeCommit))
                              (mapcat #(to-file clones "changes" (:path %)) (:nodes files))
                              (for [{:keys [number repository]} (:nodes closingIssuesReferences)]
                                ["closes" (issue-id (:nameWithOwner repository) number)])))]
     (map #(describe-comment slug clones number id %) (:nodes comments))
     (->> (:nodes reviews)
          (remove #(= "PENDING" (:state %))) ; your own, not sent yet
          (mapcat #(describe-review slug clones number %))))))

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

(defn describe
  "Everything about one repository. `answers` are what `ask` resolved to, by topic."
  [slug clones overview pulls {:keys [workflows runs default-runs runners] :as answers}]
  (let [{:keys [nameWithOwner url isPrivate isArchived defaultBranchRef parent
                openIssues openPulls issues]} overview
        failing (failing-workflows (get-in default-runs [:found :workflow_runs]))]
    (concat
     [(store/snapshot (repo-id slug) :github-repo nameWithOwner
                      {:github/repo slug :github/url url :github/private? isPrivate
                       :github/archived? (when isArchived true)
                       :github/default-branch (:name defaultBranchRef)
                       :github/open-issues (:totalCount openIssues)
                       :github/open-pull-requests (:totalCount openPulls)
                       ;; so that "no alerts" is not mistaken for "all clear"
                       :github/not-shown
                       (not-empty (vec (for [[k label] [[:workflows "Workflows"]
                                                        [:runs "Workflow runs"]
                                                        [:runners "Runners"]
                                                        [:dependabot "Dependabot alerts"]
                                                        [:code-scanning "Code scanning alerts"]
                                                        [:secret-scanning "Secret scanning alerts"]
                                                        [:advisories "Security advisories"]]
                                             :let [reason (:refused (answers k))]
                                             :when reason]
                                         (str label ": " reason))))}
                      (when parent [["fork of" (repo-id (:nameWithOwner parent))]]))]
     (mapcat #(describe-issue slug clones %) (:nodes issues))
     (mapcat #(describe-pull slug clones %) (mapcat :nodes [(:open pulls) (:merged pulls)]))
     (map #(describe-workflow slug clones failing %) (get-in workflows [:found :workflows]))
     (map #(describe-run slug clones %) (get-in runs [:found :workflow_runs]))
     (map #(describe-runner slug %) (get-in runners [:found :runners]))
     (for [type ["dependabot" "code-scanning" "secret-scanning"]
           alert (:found (answers (keyword type)))]
       (describe-alert slug clones type alert))
     (map #(describe-advisory slug %)
          (remove #(#{"closed" "withdrawn"} (:state %)) (get-in answers [:advisories :found]))))))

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

(defn- scan [slug clones]
  (let [[owner name] (str/split slug #"/")
        vars {:o owner :n name}]
    (-> (graphql overview-query vars)
        (.then
         (fn [{overview :repository}]
           (let [asked (seq (topics slug (get-in overview [:defaultBranchRef :name])))]
             (.then (js/Promise.all
                     (into-array (cons (graphql pulls-query vars) (map (comp ask val) asked))))
                    (fn [[{pulls :repository} & answers]]
                      (doall (describe slug clones overview pulls
                                       (zipmap (map key asked) answers))))))))
        (.catch
         (fn [e]
           (if (str/includes? (ex-message e) "Could not resolve to a Repository")
             [(store/snapshot (repo-id slug) :github-repo slug
                              {:github/repo slug
                               :github/not-shown ["Everything: it doesn't exist, or your account may not see it"]}
                              [])]
             (throw e)))))))

;; --- polling -----------------------------------------------------------------

(defn clones
  "{\"owner/name\" [folder ...]}, from the remotes the git adapter found."
  []
  (reduce (fn [m [slug dir]] (update m slug (fnil conj []) dir))
          (sorted-map)
          (sort (for [{:keys [edges attrs]} (store/resources-from :git)
                      [rel to] edges
                      :when (= "hosted at" rel)]
                  [(subs to (count "github:")) (:git/repo attrs)]))))

(defn- last-known [slug]
  (->> (store/resources-from :github)
       (filter #(= slug (get-in % [:attrs :github/repo])))
       (map #(dissoc % :source))))

(defn- wait-ms
  "Two minutes, or longer with many repositories: GitHub allows 5,000 requests an hour."
  [repos]
  (max 120000 (* 30000 (count repos))))

;; Survives a hot reload, which would otherwise ask for everything again.
(defonce ^:private asked (atom {:repos nil :at 0}))

(defn poll!
  "Cheap to call often: asks GitHub when it is time to, or when remotes changed."
  [on-status]
  (let [repos (clones)
        now   (js/Date.now)]
    (when (or (not= repos (:repos @asked)) (> (- now (:at @asked)) (wait-ms repos)))
      (reset! asked {:repos repos :at now})
      ;; one repository at a time, which is what GitHub asks of its clients
      (-> (reduce (fn [before [slug dirs]]
                    (.then before
                           (fn [acc]
                             (-> (scan slug dirs)
                                 (.then #(update acc :snapshots into %))
                                 (.catch (fn [e]
                                           (-> acc
                                               (update :snapshots into (last-known slug))
                                               (update :errors conj (str slug ": " (ex-message e))))))))))
                  (js/Promise.resolve {:snapshots [] :errors []})
                  repos)
          (.then (fn [{:keys [snapshots errors]}]
                   ;; a renamed repository can be found under both names
                   (store/reconcile! :github (vals (into {} (map (juxt :resource/id identity)) snapshots)))
                   (if (seq errors)
                     (on-status :unavailable (str/join "\n" errors))
                     (on-status :ok nil))))))))

;; --- one resource ------------------------------------------------------------

(defn url
  "Where it is on github.com. Checked, because the system opens whatever it is given."
  [{:keys [attrs]}]
  (let [u (:github/url attrs)]
    (if (and u (str/starts-with? u "https://github.com/"))
      u
      (throw (js/Error. "It has no page on GitHub")))))

(defn- body-of [node]
  (.then (graphql "query($id:ID!){node(id:$id){... on Issue{body} ... on PullRequest{body}
                   ... on IssueComment{body} ... on PullRequestReview{body}
                   ... on PullRequestReviewComment{body}}}"
                  {:id node})
         (comp :body :node)))

(defn inspect [{:keys [attrs] :resource/keys [kind]}]
  (let [{:github/keys [repo node run alert number advisory]} attrs
        field (fn [endpoint jq] (gh "api" (str "repos/" repo "/" endpoint) "--jq" jq))]
    (case kind
      (:issue :pull-request :comment :review) (body-of node)
      :run   (gh "run" "view" (str run) "--repo" repo)
      :alert (case alert
               "dependabot"    (field (str "dependabot/alerts/" number) ".security_advisory.description")
               "code-scanning" (field (str "code-scanning/alerts/" number) ".most_recent_instance.message.text")
               "advisory"      (field (str "security-advisories/" advisory) ".description")
               nil)
      nil)))
