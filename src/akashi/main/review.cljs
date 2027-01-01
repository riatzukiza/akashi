(ns akashi.main.review
  "A closer look at one thing on GitHub: what was written, and the code it is about.
  Fetched when you select it, never recorded. Bodies are HTML as GitHub rendered it."
  (:require [akashi.main.conversations :as conversations]
            [akashi.main.github :as github :refer [gh graphql ms parse]]
            [clojure.string :as str]))

(def ^:private said "id author{login} createdAt bodyHTML")

(def ^:private thread-fields
  (str "id isResolved isOutdated path line startLine diffSide
       comments(first:50){nodes{" said " diffHunk}}"))

(def ^:private pull-query
  (str "query($id:ID!){node(id:$id){... on PullRequest{" said "
     additions deletions changedFiles baseRefName headRefName
     reviewThreads(first:100){nodes{" thread-fields "}}
     comments(first:100){pageInfo{hasNextPage endCursor} nodes{" said "}}
     reviews(first:100){pageInfo{hasNextPage endCursor} nodes{" said " state}}
     commits(last:1){nodes{commit{statusCheckRollup{contexts(first:100){nodes{
       ... on CheckRun{name conclusion status} ... on StatusContext{context state}}}}}}}}}}"))

(def ^:private node-query
  (str "query($id:ID!){node(id:$id){
     ... on Issue{" said " comments(first:100){pageInfo{hasNextPage endCursor} nodes{" said "}}}
     ... on IssueComment{" said "}
     ... on PullRequestReview{" said " state comments(first:50){nodes{" said " path line diffHunk}}}
     ... on PullRequestReviewThread{" thread-fields "}
     ... on PullRequestReviewComment{" said " path line diffHunk}}}"))

(defn- words [s] (some-> s str/lower-case (str/replace "_" " ")))

(defn- comment-of [{:keys [id author createdAt bodyHTML state]}]
  (cond-> {:id id :author (:login author "ghost") :at (ms createdAt) :body bodyHTML}
    state (assoc :state (words state))))

(defn- thread-of [{:keys [id path line startLine diffSide isResolved isOutdated comments]}]
  {:id id :path path :line line :start startLine
   :side (if (= "LEFT" diffSide) :old :new)
   :resolved? isResolved :outdated? isOutdated
   :hunk (:diffHunk (first (:nodes comments)))
   :comments (mapv comment-of (:nodes comments))})

(defn- lone-thread
  "A review comment by itself, as a thread of one."
  [{:keys [id path line diffHunk] :as c}]
  {:id id :path path :line line :side :new :hunk diffHunk :comments [(comment-of c)]})

(def ^:private most-text
  "Of all patches together. A window has to take this in at once."
  1000000)

(defn files-of
  "Leaves out the patches that are too much; the file is still listed."
  [files]
  (loop [[{:keys [filename previous_filename status additions deletions patch]} & more :as left] files
         room most-text
         done []]
    (if (empty? left)
      done
      (let [fits? (<= (count patch) (min room 150000))]
        (recur more
               (if fits? (- room (count patch)) room)
               (conj done {:path filename :was previous_filename :status status
                           :additions additions :deletions deletions
                           :patch (when fits? patch)
                           :too-large? (not fits?)}))))))

(defn talk-of
  "Comments and reviews in the order they came. A review that says nothing itself, and
  decides nothing, only holds the threads."
  [{:keys [comments reviews]}]
  (->> (concat (:nodes comments)
               (remove #(or (= "PENDING" (:state %))
                            (and (= "COMMENTED" (:state %)) (str/blank? (:bodyHTML %))))
                       (:nodes reviews)))
       (map comment-of)
       (sort-by :at)
       vec))

(defn- whole
  "`x`, an issue or pull request, with all of what was said there, however much that is."
  [type {:keys [id comments reviews] :as x}]
  (.then (js/Promise.all
          #js [(conversations/all-pages graphql type id :comments {:fields said} comments)
               (when reviews (conversations/all-pages graphql type id :reviews {:fields (str said " state")} reviews))])
         (fn [[comments reviews]] (assoc x :comments comments :reviews reviews))))

(defn- check-of [{:keys [name conclusion status context state]}]
  {:name (or name context) :state (words (or (not-empty conclusion) status state))})

(defn- pull [repo number node]
  (.then (js/Promise.all
          #js [(.then (graphql pull-query {:id node}) #(whole "PullRequest" (:node %)))
               (gh "api" (str "repos/" repo "/pulls/" number "/files?per_page=100"))])
         (fn [[pr files]]
           {:look {:talk    (into [(comment-of pr)] (talk-of pr))
                   :changes {:additions (:additions pr) :deletions (:deletions pr)
                             :total (:changedFiles pr)
                             :base (:baseRefName pr) :head (:headRefName pr)}
                   :files   (files-of (parse files))
                   :threads (mapv thread-of (get-in pr [:reviewThreads :nodes]))
                   :checks  (mapv check-of (get-in pr [:commits :nodes 0 :commit :statusCheckRollup
                                                       :contexts :nodes]))}})))

(defn- written [kind node]
  (.then (.then (graphql node-query {:id node}) #(if (= :issue kind) (whole "Issue" (:node %)) (:node %)))
         (fn [x]
           {:look (cond
                    (= :issue kind)  {:talk (into [(comment-of x)] (talk-of x))}
                    (= :review kind) {:talk    [(comment-of x)]
                                      :threads (mapv lone-thread (get-in x [:comments :nodes]))}
                    (= :thread kind) {:threads [(thread-of x)]}
                    (:path x)        {:threads [(lone-thread x)]}
                    :else            {:talk [(comment-of x)]})})))

(defn- jobs-of [{:keys [jobs]}]
  (let [state #(words (or (:conclusion %) (:status %)))]
    (vec (for [{:keys [id name started_at completed_at steps] :as job} jobs]
           {:id id :name name :state (state job)
            :seconds (when (and started_at completed_at)
                       (quot (- (ms completed_at) (ms started_at)) 1000))
            :steps (vec (for [{:keys [number name] :as step} steps]
                          {:number number :name name :state (state step)}))}))))

(defn commit-text
  "As `git show --stat` has it."
  [{:keys [sha commit files]}]
  (let [width (reduce max 0 (map (comp count :filename) files))]
    (str sha "\n" (get-in commit [:author :name]) ", " (get-in commit [:author :date]) "\n\n" (:message commit) "\n\n"
         (str/join "\n" (for [{:keys [filename additions deletions]} files
                              :let [n     (+ additions deletions)
                                    marks (fn [k c] (str/join (repeat (if (> n 40) (js/Math.ceil (/ (* 40 k) n)) k) c)))]]
                          (str " " (.padEnd filename width) " | " (.padStart (str n) 4) " " (marks additions "+") (marks deletions "-")))))))

(defn inspect [{:keys [attrs] :resource/keys [kind]}]
  (let [{:github/keys [repo node run alert number advisory file]} attrs
        at    #(str "repos/" repo "/" %)
        field (fn [endpoint jq] (gh "api" (at endpoint) "--jq" jq))]
    (case kind
      :pull-request (if node
                      (pull repo number node)
                      (.then (field (str "pulls/" number) ".node_id") #(pull repo number (str/trim %))))
      :commit       (.then (gh "api" (at (str "commits/" (:git/sha attrs)))) (comp commit-text parse))
      (:issue :comment :review :thread) (written kind node)
      :run          (.then (gh "api" (at (str "actions/runs/" run "/jobs?per_page=100")))
                           (fn [json] {:look {:jobs (jobs-of (parse json))}}))
      :workflow     (when file
                      (.then (gh "api" "-H" "Accept: application/vnd.github.raw"
                                 (at (str "contents/" (js/encodeURI file))))
                             (fn [text] {:text text :read-only "as it is on GitHub"})))
      :github-repo  (-> (gh "api" "-H" "Accept: application/vnd.github.html" (at "readme"))
                        (.then (fn [html] {:look {:page html}}))
                        (.catch (fn [e] (when-not (re-find #"HTTP 404" (ex-message e)) (throw e)))))
      :alert (case alert
               "dependabot"    (field (str "dependabot/alerts/" number) ".security_advisory.description")
               "code-scanning" (field (str "code-scanning/alerts/" number) ".most_recent_instance.message.text")
               "advisory"      (field (str "security-advisories/" advisory) ".description")
               nil)
      nil)))
