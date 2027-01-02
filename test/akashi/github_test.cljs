(ns akashi.github-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.command :as command]
            [akashi.event :as event]
            [akashi.health :as health]
            [akashi.main.conversations :as conversations]
            [akashi.main.files :as files]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(deftest remotes
  (doseq [url ["https://github.com/Some-Org/my.repo-x.git"
               "https://github.com/some-org/my.repo-x"
               "https://user:hunter2@github.com/some-org/my.repo-x.git"
               "git@github.com:some-org/my.repo-x.git"
               "ssh://git@github.com/some-org/my.repo-x.git"
               "ssh://git@ssh.github.com:443/some-org/my.repo-x.git"]]
    (is (= "some-org/my.repo-x" (github/parse-remote url)) url))
  (doseq [url ["https://gitlab.com/a/b.git" "https://evil.com/github.com/a/b" "/srv/github.com/a/b"
               "https://github.com/a/.." "https://github.com/a/b/c" "https://notgithub.com/a/b"]]
    (is (nil? (github/parse-remote url)) url)))

(deftest a-rejected-token-is-left-out
  (let [env #js {:GH_TOKEN "a" :GITHUB_TOKEN "b" :HOME "/h"}]
    (is (= {"HOME" "/h"} (js->clj (github/without-tokens env))))
    (is (= "a" (.-GH_TOKEN env)) "the original is untouched")))

(deftest refusals-are-not-outages
  (is (= "turned off" (github/refusal "gh: Dependabot alerts are disabled for this repository. (HTTP 403)")))
  (is (= "your account may not see them" (github/refusal "gh: Not Found (HTTP 404)")))
  (is (nil? (github/refusal "gh: API rate limit exceeded (HTTP 403)")))
  (is (nil? (github/refusal "gh: Bad Gateway (HTTP 502)")))
  (is (nil? (github/refusal "gh: Bad credentials (HTTP 401)"))))

(deftest workflows-are-judged-by-their-newest-finished-run
  (let [run (fn [id conclusion & [event]]
              {:workflow_id id :conclusion conclusion :event (or event "push")})]
    (is (= #{1 4}
           (github/failing-workflows
            [(run 1 "cancelled") (run 1 "failure") (run 1 "success")
             (run 2 "success") (run 2 "failure")
             (run 3 "failure" "pull_request") (run 3 "success")
             (run 4 "timed_out")])))))

(def ^:private someone {:login "alice"})

(defn- described []
  (github/describe
   "o/n" ["/w/n"]
   {:nameWithOwner "O/n" :url "https://github.com/O/n" :isPrivate false :parent {:nameWithOwner "Up/n"}
    :openIssues {:totalCount 1} :openPulls {:totalCount 1}}
   {:issues [{:id "I1" :number 7 :title "Broken" :url "https://github.com/O/n/issues/7"
                      :state "OPEN" :author nil :labels {:nodes [{:name "bug"}]}
                      :comments {:totalCount 1 :nodes [{:id "C1" :author someone :body "private words"}]}}]
    :pulls [{:id "P1" :number 8 :title "Fix" :state "OPEN" :author someone :viewerDidAuthor true
                    :mergeable "CONFLICTING" :headRefOid "abc" :headRefName "fix" :files {:nodes [{:path "src/a.clj"}]}
                    :closingIssuesReferences {:nodes [{:number 7 :repository {:nameWithOwner "O/n"}}]}
                    :comments {:totalCount 1 :nodes [{:id "C4" :author someone :createdAt "2026-01-02T00:00:00Z"}]}
                    :reviews {:nodes [{:id "R1" :state "APPROVED" :author someone :createdAt "2026-01-01T00:00:00Z"}
                                      {:id "R2" :state "PENDING" :author someone}]}
                    :reviewThreads
                    {:nodes [{:id "T1" :isResolved true :isOutdated true :path "src/a.clj" :originalLine 12
                              :comments {:totalCount 3
                                         :nodes [{:id "C2" :author someone :createdAt "2026-01-01T00:00:00Z"
                                                  :pullRequestReview {:id "R1" :state "APPROVED"}}
                                                 {:id "C3" :author {:login "bob"} :createdAt "2026-01-03T00:00:00Z"
                                                  :pullRequestReview {:id "R3" :state "COMMENTED"}}
                                                 {:id "C5" :author someone
                                                  :pullRequestReview {:id "R2" :state "PENDING"}}]}}
                             {:id "T2" :isResolved false :path "src/a.clj"
                              :comments {:totalCount 1
                                         :nodes [{:id "C6" :author someone
                                                  :pullRequestReview {:id "R2" :state "PENDING"}}]}}]}
                    :commits {:nodes [{:commit {:oid "abc" :messageHeadline "Fix it" :author {:name "Al"}
                                                :url "https://github.com/O/n/commit/abc"
                                                :parents {:nodes [{:oid "main1"}]}}}
                                      {:commit {:oid "def" :messageHeadline "More" :author {:name "Al"}
                                                :parents {:nodes [{:oid "abc"}]}}}]}}]}
   {:rules           {:found []}
    :workflows       {:found {:workflows [{:id 1 :name "CI" :state "active" :path ".github/workflows/ci.yml"}
                                          {:id 2 :name "Pages" :state "active" :path "dynamic/pages"}]}}
    :default-runs    {:found {:workflow_runs [{:workflow_id 1 :conclusion "failure" :event "push"}]}}
    :runs            {:found {:workflow_runs [{:id 5 :name "CI" :run_number 3 :workflow_id 1 :head_sha "abc"
                                               :pull_requests [{:url "https://api.github.com/repos/O/n/pulls/8"}]}]}}
    :runners         {:found {:runners [{:id 1 :name "box" :os "Linux" :status "online" :busy false}]}}
    :dependabot      {:refused "turned off"}
    :code-scanning   {:found []}
    :secret-scanning {:found [{:number 1 :secret "hunter2" :secret_type "x" :secret_type_display_name "X Token"}]}
    :advisories      {:found [{:ghsa_id "GHSA-1" :summary "Old" :severity "low" :state "published"}
                              {:ghsa_id "GHSA-2" :summary "Dropped" :severity "low" :state "closed"}]}}))

(deftest a-repository-is-described
  (let [all   (vec (described))
        by-id (into {} (map (juxt :resource/id identity)) all)
        edges #(:edges (by-id %))]
    (is (= {:github-repo 1 :issue 1 :comment 4 :pull-request 1 :review 1 :thread 1 :workflow 2 :run 1 :commit 2
            :runner 1 :alert 2}
           (frequencies (map :resource/kind all))))
    (is (= (count all) (count by-id)))
    (doseq [s all]
      (is (event/check {:event/seq 1 :event/at 1 :event/source :github
                        :event/type :resource/observed :event/data s})))
    (is (= #{["in" "github:o/n"] ["closes" "issue:o/n#7"] ["ends at" "commit:/w/n#abc"] ["comes from" "branch:/w/n#fix"]
             ["changes" (files/file-id "/w/n/src/a.clj")]
             ["has commit" "commit:/w/n#abc"] ["has commit" "commit:o/n#abc"]
             ["has commit" "commit:/w/n#def"] ["has commit" "commit:o/n#def"]}
           (edges "pr:o/n#8")))
    (testing "commits that aren't in the clone are told of, linked to each other"
      (is (= #{["only in" "pr:o/n#8"]} (edges "commit:o/n#abc")))
      (is (= #{["only in" "pr:o/n#8"] ["child of" "commit:o/n#abc"]} (edges "commit:o/n#def")))
      (is (= {:github/repo "o/n" :git/sha "abc" :git/subject "Fix it" :git/author "Al"
              :github/url "https://github.com/O/n/commit/abc"}
             (:attrs (by-id "commit:o/n#abc")))))
    (testing "a conversation keeps its threads and its order, without drafts"
      (is (= #{["on" "pr:o/n#8"] ["about" (files/file-id "/w/n/src/a.clj")]} (edges "thread:T1")))
      (is (= #{["on" "thread:T1"] ["part of" "review:R1"]} (edges "comment:C2")))
      (is (= #{["on" "thread:T1"] ["part of" "review:R3"] ["follows" "comment:C2"]} (edges "comment:C3")))
      (is (= #{["on" "pr:o/n#8"] ["follows" "review:R1"]} (edges "comment:C4")))
      (is (= "a.clj:12" (:resource/label (by-id "thread:T1"))))
      (is (= {:github/state "resolved" :github/outdated? true :github/comments 2 :github/line 12}
             (select-keys (:attrs (by-id "thread:T1"))
                          [:github/state :github/outdated? :github/comments :github/line]))))
    (is (= #{["run of" "workflow:1"] ["ran on" "commit:/w/n#abc"] ["checks" "pr:o/n#8"]} (edges "run:5")))
    (is (= #{["in" "github:o/n"]} (edges "workflow:2")) "has no file")
    (is (= #{["fork of" "github:up/n"]} (edges "github:o/n")))
    (is (= [] (get-in by-id ["github:o/n" :attrs :github/rules])) "there are none, which is something else than not known")
    (is (= ["Dependabot alerts: turned off"] (get-in by-id ["github:o/n" :attrs :github/not-shown])))
    (is (= "ghost" (get-in by-id ["issue:o/n#7" :attrs :github/author])))
    (testing "neither secrets nor what people wrote are recorded"
      (is (not (re-find #"hunter2|private words" (pr-str all)))))
    (testing "problems"
      (is (= {"pr:o/n#8" :stopped "workflow:1" :failing "alert:secret-scanning:o/n#1" :failing}
             (into {} (keep (fn [s] (when-let [p (health/problem (:attrs s))]
                                      [(:resource/id s) (:severity p)])))
                   all))))))

(deftest commits-in-a-clone-are-linked-there
  (let [dir (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))]
    (store/open! (path/join dir "journal"))
    (store/reconcile! :git [(store/snapshot "commit:/w/n#abc" :commit "abc" {} [])])
    (let [all (described) pr (first (filter #(= :pull-request (:resource/kind %)) all))]
      (is (= ["commit:o/n#def"] (map :resource/id (filter #(= :commit (:resource/kind %)) all))))
      (is (= #{"commit:/w/n#abc" "commit:/w/n#def" "commit:o/n#def"}
             (set (for [[rel to] (:edges pr) :when (= "has commit" rel)] to)))))
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))

(deftest nothing-disappears-while-history-is-read
  (let [dir (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
        pr  (fn [n title] (store/snapshot (str "pr:o/n#" n) :pull-request title {:github/repo "o/n"} []))
        all (fn [left] (into #{} (map :resource/label) (github/with-unread "o/n" left [(pr 1 "new")])))]
    (store/open! (path/join dir "journal"))
    (store/reconcile! :github [(pr 1 "old") (pr 2 "open") (store/snapshot "pr:x/y#3" :pull-request "elsewhere" {:github/repo "x/y"} [])])
    (is (= #{"new" "open"} (all 5)))
    (is (= #{"new"} (all 0)))
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))

(deftest what-changes-without-an-update-is-laid-over
  (let [thread (fn [id done?] {:id id :isResolved done? :path "a"})]
    (is (= {1 {:number 1 :title "t" :mergeable "CONFLICTING" :reviewThreads {:nodes [(thread "T1" true) (thread "T2" false)]}}
            2 {:number 2}}
           (github/up-to-date
            {1 {:number 1 :title "t" :reviewThreads {:nodes [(thread "T1" false) (thread "T2" false)]}} 2 {:number 2}}
            [{:number 1 :mergeable "CONFLICTING" :reviewThreads {:nodes [{:id "T1" :isResolved true}]}}
             {:number 3 :mergeable "MERGEABLE"}])))))

(deftest people-are-shared-between-repositories
  (let [by  (fn [id who] (store/snapshot id :comment id {:github/author who} [["on" "x#1"]]))
        all (github/with-people [(by "c:1" "Ann") (by "c:2" "Ann") (by "c:3" "ghost")
                                 (store/snapshot "github:o/n" :github-repo "o/n" {} [])])]
    (is (= [["person:ann" "Ann"]]
           (map (juxt :resource/id :resource/label) (filter #(= :person (:resource/kind %)) all))))
    (is (= [#{["on" "x#1"] ["written by" "person:ann"]} #{["on" "x#1"] ["written by" "person:ann"]}
            #{["on" "x#1"]} #{}]
           (map :edges (take 4 all))))
    (is (= (set all) (set (github/with-people (remove #(= :person (:resource/kind %)) all))))
        "what was known before can go through again")))

(deftest unknown-mergeability-changes-nothing
  (let [dir  (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
        pull (fn [answer] (first (github/describe-pull "o/n" [] {:number 1 :title "t" :state "OPEN"
                                                                 :mergeable answer})))
        flag #(get-in % [:attrs :github/conflicting?])]
    (store/open! (path/join dir "journal"))
    (is (nil? (flag (pull "UNKNOWN"))))
    (store/reconcile! :github [(pull "CONFLICTING")])
    (is (true? (flag (pull "UNKNOWN"))))
    (is (nil? (flag (pull "MERGEABLE"))))
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))

(deftest what-a-pull-request-waits-for
  (let [ruled {:checks #{"Test"} :threads? true}]
    (doseq [[what reasons facts]
            [["nothing in the way" ["nobody"] {:merge-state "clean" :rules ruled}]
             ["a check fails, but GitHub says it can be merged" ["nobody"] {:merge-state "unstable" :rules ruled :required {:failed ["Test"]}}]
             ["the same without knowing the rules" ["nobody"] {:merge-state "unstable"}]
             ["stacked, with conflicts" ["another pull request" "conflicts to be resolved"] {:below "OPEN" :conflicting? true :merge-state "dirty"}]
             ["stacked on a merged one" ["a new base" "conflicts to be resolved"] {:below "MERGED" :conflicting? true :merge-state "dirty"}]
             ["stacked on one that was given up" ["a new base"] {:below "CLOSED" :merge-state "clean"}]
             ["draft with conflicts" ["its author to finish it" "conflicts to be resolved"] {:draft? true :conflicting? true :merge-state "dirty"}]
             ["a required check failed" ["a required check"] {:merge-state "blocked" :rules ruled :required {:failed ["Test"]}}]
             ["it never ran" ["a required check"] {:merge-state "blocked" :rules ruled :required {:missing ["Test"]}}]
             ["it still runs" ["required checks to finish"] {:merge-state "blocked" :rules ruled :required {:running ["Test"]}}]
             ["changes requested, whoever could merge it anyway" ["requested changes"] {:merge-state "clean" :decision "changes requested"}]
             ["open threads" ["threads to be resolved"] {:merge-state "blocked" :rules ruled :turns #{:author :reviewer}}]
             ["open threads that nobody asks to be resolved" ["nobody"] {:merge-state "clean" :rules {:checks #{}} :turns #{:author}}]
             ["all of them answered" ["a reviewer"] {:merge-state "blocked" :rules ruled :turns #{:reviewer}}]
             ["no review yet" ["a reviewer" "an update from its base"] {:merge-state "behind" :decision "review required"}]
             ["blocked by what isn't told" ["something GitHub doesn't name"] {:merge-state "blocked" :rules ruled}]
             ["blocked, rules not visible" ["rules you can't see"] {:merge-state "blocked"}]
             ["not visible, but this is" ["conflicts to be resolved"] {:merge-state "dirty" :conflicting? true}]
             ["GitHub doesn't know yet" ["unknown"] {:rules ruled}]
             ["not yet, but this fails" ["a required check"] {:rules ruled :required {:failed ["Test"]}}]]]
      (is (= reasons (github/waits-for facts)) what))))

(deftest whose-turn-it-is
  (let [said  (fn [who & [bot?]] {:author {:login who :__typename (if bot? "Bot" "User")}})
        turns (fn [& threads] (@#'github/turns "me" (for [[done? & said] threads] {:isResolved done? :comments {:nodes said}})))]
    (is (= #{:author} (turns [false (said "ann")])))
    (is (= #{:reviewer} (turns [false (said "ann") (said "me")])) "answered")
    (is (= #{:author} (turns [false (said "rabbit" true) (said "me")])) "a bot won't come back to it")
    (is (= #{:author} (turns [false (said "me")])) "a note to oneself")
    (is (= #{:author} (turns [false {:author {:login "ann"}} (said "me")])) "from before the type was asked for")
    (is (= #{} (turns [true (said "ann")] [false (assoc (said "me") :pullRequestReview {:state "PENDING"})])))))

(deftest the-one-below
  (let [pull  (fn [n head base state & [fork?]] {:number n :headRefName head :baseRefName base :state state :isCrossRepository fork?})
        below (fn [& pulls] (into {} (for [{:keys [number below]} (github/stacked "main" pulls)] [number (:number below)])))]
    (is (= {1 nil 2 1 3 2} (below (pull 1 "a" "main" "OPEN") (pull 2 "b" "a" "OPEN") (pull 3 "c" "b" "CLOSED"))))
    (is (= {1 nil 2 nil} (below (pull 1 "main" "x" "OPEN") (pull 2 "b" "main" "OPEN"))) "the default branch is nobody's")
    (is (= {1 nil 2 nil 3 nil} (below (pull 1 "staging" "main" "MERGED") (pull 2 "staging" "main" "MERGED") (pull 3 "b" "staging" "OPEN")))
        "a branch that is merged again and again")
    (is (= {1 nil 2 nil 3 nil 4 2} (below (pull 1 "a" "main" "MERGED") (pull 2 "a" "main" "OPEN") (pull 3 "a" "main" "CLOSED") (pull 4 "b" "a" "OPEN")))
        "the open one of several")
    (is (= {1 nil 2 nil} (below (pull 1 "a" "main" "OPEN" true) (pull 2 "b" "a" "OPEN"))) "a branch in a fork is another one")
    (is (= {1 nil 2 nil} (below (pull 1 "a" "main" "OPEN") {:number 2 :state "OPEN"})) "not known what it is for")))

(deftest rules-of-both-kinds
  (let [rules  (github/rules
                {:viewerCanAdminister true
                 :defaultBranchRef {:name "main" :refUpdateRule {:requiredStatusCheckContexts ["Old"]}}
                 :branchProtectionRules {:nodes [{:pattern "release/*" :requiresStatusChecks true :requiredStatusCheckContexts ["Old"]}
                                                 {:pattern "idle" :requiresStatusChecks false :requiredStatusCheckContexts ["Old"] :requiredApprovingReviewCount 0}]}
                 :rulesets {:nodes [{:target "BRANCH" :enforcement "ACTIVE"
                                     :conditions {:refName {:include ["~DEFAULT_BRANCH" "refs/heads/release/**"] :exclude ["refs/heads/release/old"]}}
                                     :rules {:nodes [{:type "PULL_REQUEST" :parameters {:requiredApprovingReviewCount 1 :requiredReviewThreadResolution true}}
                                                     {:type "REQUIRED_STATUS_CHECKS" :parameters {:requiredStatusChecks [{:context "Test"} {:context "Build"}]}}
                                                     {:type "DELETION"} {:type "CODE_SCANNING" :parameters {}}]}}
                                    {:target "BRANCH" :enforcement "DISABLED" :conditions {:refName {:include ["~ALL"]}}
                                     :rules {:nodes [{:type "REQUIRED_STATUS_CHECKS" :parameters {:requiredStatusChecks [{:context "Off"}]}}]}}
                                    {:target "TAG" :enforcement "ACTIVE" :conditions {:refName {:include ["~ALL"]}}
                                     :rules {:nodes [{:type "CODE_SCANNING"}]}}]}})
        hidden (github/rules {:viewerCanAdminister false
                              :defaultBranchRef {:name "main" :refUpdateRule {:requiredStatusCheckContexts ["Screen"] :requiredApprovingReviewCount 1}}})
        of     #(github/rules-for %1 %2)]
    (is (= #{{:branches ["release/*"] :checks ["Old"]}
             {:branches ["main" "release/**"] :except ["release/old"] :checks ["Build" "Test"] :approvals 1 :threads? true :others ["code scanning"]}}
           (set rules)))
    (is (= {:checks #{"Build" "Test"} :threads? true} (of rules "main")))
    (is (= {:checks #{"Build" "Test" "Old"} :threads? true} (of rules "release/1.0")))
    (is (= {:checks #{"Build" "Test"} :threads? true} (of rules "release/1/x")) "one star stops at a slash")
    (is (= {:checks #{"Old"} :threads? false} (of rules "release/old")))
    (is (= {:checks #{} :threads? false} (of rules "feature")))
    (testing "what isn't known is nil"
      (is (= {:checks #{"Screen"} :threads? false} (of hidden "main")))
      (is (nil? (of hidden "feature")) "only administrators would be told")
      (is (nil? (of nil "main")))
      (is (nil? (of rules nil))))))

(deftest the-last-run-of-a-check-counts
  (is (= {"a" :passed "b" :failed "c" :running "d" :running "e" :failed "f" :passed "g" :failed}
         (github/check-results
          {:contexts {:nodes [{:name "a" :status "COMPLETED" :conclusion "FAILURE" :startedAt "2026-01-01T01"}
                              {:name "a" :status "COMPLETED" :conclusion "SUCCESS" :startedAt "2026-01-01T02"}
                              {:name "b" :status "COMPLETED" :conclusion "CANCELLED" :startedAt "2026-01-01T02"}
                              {:name "b" :status "COMPLETED" :conclusion "SUCCESS" :startedAt "2026-01-01T01"}
                              {:name "c" :status "QUEUED"}
                              {:name "c" :status "COMPLETED" :conclusion "FAILURE" :startedAt "2026-01-01T01"}
                              {:context "d" :state "PENDING" :createdAt "2026-01-01T01"}
                              {:context "e" :state "ERROR" :createdAt "2026-01-01T01"}
                              {:name "f" :status "COMPLETED" :conclusion "SKIPPED" :startedAt "2026-01-01T01"}
                              {:name "g" :status "COMPLETED" :conclusion "FAILURE" :startedAt "2026-01-01T01"}
                              {:name "g" :status "COMPLETED" :conclusion "SUCCESS" :startedAt "2026-01-01T01"}]}})))
  (is (= {} (github/check-results nil))))

(defn- gh-with
  "A gh that knows the repository o/n: `pulls` is an atom of {number node}, of which it lists two
  open ones at once, or one if that is too much. Those in `fails` it can't answer: the others still
  come in. Notes in `asked` what it was asked for."
  [pulls fails asked]
  (fn [_ args & _]
    (let [[_ endpoint & more] args
          vars   (into {} (map #(let [i (.indexOf % "=")] [(subs % 0 i) (subs % (inc i))])) (take-nth 2 (rest more)))
          query  (get vars "query" endpoint)
          has?   #(str/includes? query %)
          kept   [:id :number :title :url :state :isDraft :updatedAt :author :viewerDidAuthor :headRefName :headRefOid]
          topic  (cond (has? "found:issues") :issues (has? "found:pull") :list (has? "open:pull") :live (has? "nodes(ids") :read
                       (has? "viewerCanAdminister") :rules (has? "openIssues") :overview :else :rest)
          open   (sort-by :number (filter #(= "OPEN" (:state %)) (vals @pulls)))
          from   (js/parseInt (get vars "after" "0"))
          n      (min 2 (js/parseInt (or (second (re-find #"first:(\d+),states:OPEN" query)) 0)))
          one    {:totalCount 1 :pageInfo {:hasNextPage false}}]
      (swap! asked conj topic)
      (if (or (@fails topic) (and (@fails :many) (= :live topic) (not (has? "(first:1,"))))
        (js/Promise.reject (js/Error. "gh: HTTP 502"))
        (js/Promise.resolve
         (js/JSON.stringify
          (clj->js
           {:data
            (case topic
              :overview {:repository {:nameWithOwner "o/n" :url "https://github.com/o/n" :defaultBranchRef {:name "main"}}}
              :issues   {:repository {:found (assoc one :totalCount 0 :nodes [])}}
              :list     {:repository {:found (assoc one :totalCount (count @pulls) :nodes (map #(select-keys % [:id :number :updatedAt]) (vals @pulls)))}}
              :read     {:nodes (for [{:keys [id] :as p} (vals @pulls) :when (some #{(str "ids[]=" id)} args)]
                                  (merge (select-keys p (conj kept :baseRefName))
                                         (zipmap [:comments :reviews :files :closingIssuesReferences :commits :reviewThreads] (repeat (assoc one :nodes [])))))}
              :live     {:repository {:open {:pageInfo {:hasNextPage (< (+ from n) (count open)) :endCursor (str (+ from n))}
                                             :nodes    (map #(apply dissoc % (disj (set kept) :number :isDraft)) (take n (drop from open)))}
                                      :merged {:nodes []}}}
              :rules    {:repository {:viewerCanAdminister true :defaultBranchRef {:name "main"}
                                      :branchProtectionRules {:nodes [{:pattern "main" :requiresStatusChecks true :requiredStatusCheckContexts ["Test"]}]}}}
              :rest     nil)})))))))

(deftest what-github-says-now-reaches-the-graph
  (async done
    (let [exec   util/exec
          dir    (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
          pull   (fn [n head base more]
                   [n (merge {:id (str "P" n) :number n :title head :state "OPEN" :updatedAt "2026-01-01" :author {:login "me"} :viewerDidAuthor true
                              :headRefName head :baseRefName base :mergeable "MERGEABLE" :mergeStateStatus "CLEAN"} more)])
          checks (fn [result] {:state result :contexts {:totalCount 1 :nodes [{:name "Test" :status "COMPLETED" :conclusion result}]}})
          pulls  (atom (into {} [(pull 1 "a" "main" {:mergeable "CONFLICTING" :mergeStateStatus "DIRTY"})
                                 (pull 2 "b" "a" {})
                                 (pull 3 "c" "main" {:mergeStateStatus "BLOCKED" :statusCheckRollup (checks "FAILURE")})]))
          fails  (atom #{})
          asked  (atom [])
          status (atom nil)
          attrs  #(:attrs (store/resource (str "pr:o/n#" %)))
          waits  #(mapv (comp :github/waits-for attrs) [1 2 3])
          once!  (fn []
                   (let [n (count (store/events))]
                     (reset! asked [])
                     (reset! @#'github/asked {:repos nil :at 0})
                     (.then (github/poll! (fn [& s] (reset! status s))) #(subvec (store/events) n))))
          ;; resolves to what that added to the log. Then compares everything, which must not find
          ;; anything that was missed.
          poll!  (fn []
                   (.then (once!)
                          (fn [new]
                            (is (= {} @@#'conversations/known) "what was said is on disk")
                            (let [what @asked how @status]
                              (reset! @#'github/told nil)
                              (.then (once!) (fn [more] (is (= [] more)) (reset! asked what) (reset! status how) new))))))
          gh     (gh-with pulls fails asked)]
      (store/open! (path/join dir "journal"))
      (conversations/open! (path/join dir "github"))
      (store/reconcile! :git [(store/snapshot "repo:/w/n" :repo "n" {:git/repo "/w/n"} [["hosted at" "github:o/n"]])])
      (set! util/exec (fn ([p args] (gh p args)) ([p args _] (gh p args))))
      (-> (poll!)
          (.then (fn [_]
                   (is (= [:ok nil] @status))
                   (is (= {:github/conflicting? true :github/merge-state "dirty" :github/base "main"}
                          (select-keys (attrs 1) [:github/conflicting? :github/merge-state :github/base])))
                   (is (= {:github/checks "failure" :github/failing-checks ["Test"] :github/failing-required ["Test"]}
                          (select-keys (attrs 3) [:github/checks :github/failing-checks :github/failing-required]))
                       "also the one on the second page")
                   (is (= ["conflicts to be resolved" "another pull request" "a required check"] (waits)))
                   (is (contains? (:edges (store/resource "pr:o/n#2")) ["stacked on" "pr:o/n#1"]))
                   (is (= 2 (count (filter #{:live} @asked))))
                   (poll!)))
          (.then (fn [new]
                   (is (= [] new) "the same answers are no news")
                   (doseq [n [1 2 3]] (swap! pulls update n assoc :mergeable "UNKNOWN" :mergeStateStatus "UNKNOWN"))
                   (poll!)))
          (.then (fn [new]
                   (is (= [] new) "nor is that it doesn't know yet")
                   (reset! fails #{:rules :many})
                   (poll!)))
          (.then (fn [new]
                   (is (= [] new) "the rules stand that were read before, and one at a time isn't too much")
                   (is (= [:unavailable "o/n: merge rules: gh: HTTP 502"] @status))
                   (reset! fails #{})
                   (swap! pulls update 1 assoc :state "MERGED" :updatedAt "2026-01-02")
                   (poll!)))
          (.then (fn [_]
                   (is (= "a new base" (second (waits))))
                   (is (nil? (:github/waits-for (attrs 1))) "it is done")
                   (swap! pulls update 2 assoc :baseRefName "main" :mergeable "MERGEABLE" :mergeStateStatus "CLEAN")
                   (poll!)))
          (.then (fn [_]
                   (is (= ["main" "nobody"] ((juxt :github/base :github/waits-for) (attrs 2))) "moved to another base, which isn't an update")
                   (store/update! :git [(store/snapshot "commit:/w/n#abc" :commit "abc" {:git/repo "/w/n"} [])] [])
                   (swap! pulls update 3 assoc :headRefOid "abc" :updatedAt "2026-01-03")
                   (poll!)))
          (.then (fn [_]
                   (is (contains? (:edges (store/resource "pr:o/n#3")) ["ends at" "commit:/w/n#abc"]))
                   (let [described (atom 0) before github/describe-talks]
                     (set! github/describe-talks (fn [& args] (swap! described inc) (apply before args)))
                     (-> (once!)
                         (.then (fn [new] (is (= [[] 0] [new @described]) "nothing is described again for nothing")
                                  (store/update! :git [(store/snapshot "branch:/w/n#c" :branch "c" {:git/repo "/w/n"} [["points to" "commit:/w/n#abc"]])] [])
                                  (once!)))
                         (.then (fn [new]
                                  (is (= 1 @described) "but it is when a clone has another branch")
                                  (is (= [] new) "though this one makes no difference")
                                  (is (contains? (:edges (store/resource "pr:o/n#3")) ["comes from" "branch:/w/n#c"]))
                                  (store/update! :other [(dissoc (store/resource "pr:o/n#1") :source)] [])
                                  (once!)))
                         (.then (fn [_] (is (= :github (store/source-of "pr:o/n#1")) "nobody else keeps it")))
                         (.finally #(set! github/describe-talks before))))))
          (.then (fn [_]
                   (reset! asked [])
                   (let [others {"o/n" {:nameWithOwner "O/N"} "o/gone" {:nameWithOwner "O/Gone" :url "https://github.com/O/Gone" :isPrivate true}
                                 "o/far" {:nameWithOwner "o/far" :mine? true}}
                         before (store/resource "github:o/n")]
                     (.then (github/poll! (fn [& _]) others)
                            (fn []
                              (is (= ["O/Gone" true] ((juxt :resource/label (comp :github/private? :attrs)) (store/resource "github:o/gone"))) "one without a clone is shown")
                              (is (= before (store/resource "github:o/n")) "one with a clone stays as it is")
                              (is (= ["main" nil] ((juxt :github/base :github/conflicting?) (:attrs (store/resource "pr:o/far#2")))) "of one that is yours all is read")
                              (is (str/includes? (str (:github/not-shown (:attrs (store/resource "github:o/far")))) "no clone"))
                              (is (not (str/includes? (str (:github/not-shown (:attrs before))) "no clone")))
                              (is (nil? (store/resource "pr:o/gone#2")))
                              (is (nil? (github/poll! (fn [& _]) others)) "and it isn't asked again for the same")
                              (.then (github/poll! (fn [& _])) #(is (nil? (store/resource "github:o/gone")))))))))
          (.then (fn [_]
                   (is (not-any? #(= "stacked on" (first %)) (:edges (store/resource "pr:o/n#2"))))))
          (.catch #(is (nil? %)))
          (.finally (fn []
                      (set! util/exec exec)
                      (conversations/open! nil)
                      (do (store/close!) (fs/rmSync dir #js {:recursive true}))
                      (done)))))))

(deftest only-github-pages-are-opened
  (let [at (fn [u] {:attrs {:github/url u}})]
    (is (str/ends-with? (github/url (at "https://github.com/a/b")) "/a/b"))
    (doseq [u ["file:///etc/passwd" "https://github.com.evil.com/" nil]]
      (is (thrown? js/Error (github/url (at u)))))
    (is (nil? (command/problems {:command/type :github/open :resource/id "issue:o/n#7"})))))

(deftest other-problems
  (is (= :failing (:severity (health/problem {:github/alert "dependabot" :github/severity "high"}))))
  (is (= :stopped (:severity (health/problem {:github/alert "dependabot" :github/severity "low"})))))

(deftest whose-main-it-is
  (let [dir   (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
        from  (fn [head]
                (let [pull {:number 1 :title "x" :state "MERGED" :viewerDidAuthor true :headRefName head :baseRefName "main" :headRefOid "abc"}]
                  (set (keep (fn [[rel to]] (when (= "comes from" rel) to)) (:edges (first (github/describe-pull "o/n" ["/w/n" "/w/fork"] pull)))))))]
    (store/open! (path/join dir "journal"))
    (store/reconcile! :git (for [[clone sha] [["/w/n" "other"] ["/w/fork" "abc"]]]
                             (store/snapshot (str "branch:" clone "#main") :branch "main" {} [["points to" (str "commit:" clone "#" sha)]])))
    (is (= #{"branch:/w/n#fix" "branch:/w/fork#fix"} (from "fix")))
    (is (= #{"branch:/w/fork#main"} (from "main")) "from a fork, so not any branch of that name")
    (store/open! (path/join dir "empty"))
    (do (store/close!) (fs/rmSync dir #js {:recursive true}))))
