(ns akashi.github-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.command :as command]
            [akashi.event :as event]
            [akashi.health :as health]
            [akashi.main.files :as files]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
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
    :openIssues {:totalCount 1} :openPulls {:totalCount 1}
    :issues {:nodes [{:id "I1" :number 7 :title "Broken" :url "https://github.com/O/n/issues/7"
                      :state "OPEN" :author nil :labels {:nodes [{:name "bug"}]}
                      :comments {:totalCount 1 :nodes [{:id "C1" :author someone :body "private words"}]}}]}}
   {:open {:nodes [{:id "P1" :number 8 :title "Fix" :state "OPEN" :author someone :viewerDidAuthor true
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
                                                  :pullRequestReview {:id "R2" :state "PENDING"}}]}}]}}]}}
   {:workflows       {:found {:workflows [{:id 1 :name "CI" :state "active" :path ".github/workflows/ci.yml"}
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
    (is (= {:github-repo 1 :issue 1 :comment 4 :pull-request 1 :review 1 :thread 1 :workflow 2 :run 1
            :runner 1 :alert 2}
           (frequencies (map :resource/kind all))))
    (is (= (count all) (count by-id)))
    (doseq [s all]
      (is (event/check {:event/seq 1 :event/at 1 :event/source :github
                        :event/type :resource/observed :event/data s})))
    (is (= #{["in" "github:o/n"] ["closes" "issue:o/n#7"] ["ends at" "commit:/w/n#abc"] ["comes from" "branch:/w/n#fix"]
             ["changes" (files/file-id "/w/n/src/a.clj")]}
           (edges "pr:o/n#8")))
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
    (is (= ["Dependabot alerts: turned off"] (get-in by-id ["github:o/n" :attrs :github/not-shown])))
    (is (= "ghost" (get-in by-id ["issue:o/n#7" :attrs :github/author])))
    (testing "neither secrets nor what people wrote are recorded"
      (is (not (re-find #"hunter2|private words" (pr-str all)))))
    (testing "problems"
      (is (= {"pr:o/n#8" :stopped "workflow:1" :failing "alert:secret-scanning:o/n#1" :failing}
             (into {} (keep (fn [s] (when-let [p (health/problem (:attrs s))]
                                      [(:resource/id s) (:severity p)])))
                   all))))))

(deftest threads-are-asked-for-in-groups
  (async done
    (let [graphql github/graphql
          ask     @#'github/with-threads
          sizes   (atom [])
          pull    (fn [n] {:id (str "P" n) :reviewThreads {:totalCount (if (= 3 n) 0 1)}})]
      (set! github/graphql
            (fn [_ vars]
              (swap! sizes conj (count vars))
              (js/Promise.resolve {:nodes (for [[_ id] vars] {:id id :reviewThreads {:nodes [id]}})})))
      (-> (js/Promise.resolve {:open {:nodes (map pull (range 50))} :merged {:nodes (map pull (range 50 70))}})
          (.then ask)
          (.then (fn [{:keys [open merged]}]
                   (is (= [20 20 20 9] @sizes) "one has none")
                   (is (= (for [n (range 70)] (when (not= 3 n) [(str "P" n)]))
                          (map (comp :nodes :reviewThreads) (concat (:nodes open) (:nodes merged)))))))
          (.catch #(is (nil? %)))
          (.then (fn [] (set! github/graphql graphql) (done)))))))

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
    (store/open! (path/join dir "events.edn"))
    (is (nil? (flag (pull "UNKNOWN"))))
    (store/reconcile! :github [(pull "CONFLICTING")])
    (is (true? (flag (pull "UNKNOWN"))))
    (is (nil? (flag (pull "MERGEABLE"))))
    (fs/rmSync dir #js {:recursive true})))

(deftest only-github-pages-are-opened
  (let [at (fn [u] {:attrs {:github/url u}})]
    (is (str/ends-with? (github/url (at "https://github.com/a/b")) "/a/b"))
    (doseq [u ["file:///etc/passwd" "https://github.com.evil.com/" nil]]
      (is (thrown? js/Error (github/url (at u)))))
    (is (nil? (command/problems {:command/type :github/open :resource/id "issue:o/n#7"})))))

(deftest other-problems
  (is (nil? (health/problem {:github/state "open" :github/checks "failure"})) "not yours")
  (is (nil? (health/problem {:github/yours? true :github/state "merged" :github/checks "failure"})))
  (is (= :failing (:severity (health/problem {:github/alert "dependabot" :github/severity "high"}))))
  (is (= :stopped (:severity (health/problem {:github/alert "dependabot" :github/severity "low"})))))
