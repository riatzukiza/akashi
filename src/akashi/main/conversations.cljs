(ns akashi.main.conversations
  "Every issue and pull request of a repository, with who said what kind of thing in it
  when, and the commits of each. A file for each repository keeps what GitHub told, so
  only what changed since is asked for again. What people wrote is never asked for."
  (:require ["fs" :as fs]
            ["path" :as path]
            [clojure.string :as str]))

(def ^:private version "Of what is asked. Files with another one are not used." 1)

(def ^:private most "Of a repository, the issues and the pull requests changed last." 10000)
(def ^:private at-once "How many to read before showing them." 400)
(def ^:private in-one-go "More takes GitHub too long." 20)

;; --- what is asked -----------------------------------------------------------

(def ^:private said "The type tells people from bots." "id url createdAt author{login __typename}")

(def ^:private replies
  {:comments {:first 50 :fields (str said " pullRequestReview{id state}")}})

(def ^:private added-since
  "Of pull requests, what older files don't have. It is asked for by itself, as another
  `version` would have everything read again."
  "baseRefName isCrossRepository")

(def ^:private kinds
  "`:first` is how many come along at once. The rest is asked for one by one, as GitHub
  charges for what there could have been."
  {:issues
   {:type   "Issue"
    :fields "id number title url state createdAt updatedAt author{login} labels(first:20){nodes{name}}"
    :lists  {:comments {:first 100 :fields said}}}
   :pulls
   {:type   "PullRequest"
    :fields (str "id number title url state isDraft createdAt updatedAt author{login} viewerDidAuthor
             reviewDecision headRefName headRefOid mergeCommit{oid} labels(first:20){nodes{name}} " added-since)
    :lists  {:comments      {:first 100 :fields said}
             :reviews       {:first 100 :fields (str said " state")}
             :files         {:first 100 :fields "path"}
             :closingIssuesReferences {:first 20 :fields "number repository{nameWithOwner}"}
             :commits       {:first 10 :fields "commit{oid url messageHeadline committedDate
                                                author{name user{login}} parents(first:5){nodes{oid}}}"}
             :reviewThreads {:first  10
                             :fields "id isResolved isOutdated path line originalLine"
                             :lists  replies}}}})

(defn- selection [{:keys [fields lists]}]
  (str/join " " (cons fields
                      (for [[k {n :first :as l}] lists]
                        (str (name k) "(first:" n "){totalCount pageInfo{hasNextPage endCursor} nodes{" (selection l) "}}")))))

(defn- one-by-one
  "Calls `f`, which gives a promise, with what came of the last and each of `xs` in turn."
  [f init xs]
  (reduce (fn [before x] (.then before #(f % x))) (js/Promise.resolve init) xs))

(defn all-pages
  "Resolves to `found`, the list `k` of the node `id`, with the pages after it."
  [graphql type id k {:keys [fields lists]} found]
  (let [{:keys [hasNextPage endCursor]} (:pageInfo found)]
    (if-not hasNextPage
      (js/Promise.resolve (dissoc found :pageInfo))
      (.then (graphql (str "query($id:ID!,$after:String!){node(id:$id){... on " type "{" (name k)
                           "(first:100,after:$after){totalCount pageInfo{hasNextPage endCursor} nodes{"
                           (selection {:fields fields :lists lists}) "}}}}}")
                      {:id id :after endCursor})
             (fn [answer]
               (let [more (get-in answer [:node k])]
                 (all-pages graphql type id k {:fields fields :lists lists}
                            (assoc more :nodes (into (vec (:nodes found)) (:nodes more))))))))))

(defn- complete [graphql {:keys [type lists]} node]
  (one-by-one (fn [node [k l]]
                (-> (all-pages graphql type (:id node) k l (node k))
                    (.then (fn [found]
                             (if (:lists l)
                               (.then (one-by-one (fn [done x]
                                                    (.then (complete graphql (assoc l :type "PullRequestReviewThread") x) #(conj done %)))
                                                  [] (:nodes found))
                                      #(assoc found :nodes %))
                               found)))
                    (.then #(assoc node k %))))
              node lists))

(defn overloaded? "Whether it may work with less at a time." [e] (boolean (re-find #"(?i)HTTP 50\d|timeout|timed out|something went wrong" (str (ex-message e)))))

(defn- read-all!
  "Hands `took!` all about the issues or pull requests with these `ids`. Asks for fewer at a
  time if that is too much, and what came in before one fails was handed over."
  [graphql kind took! ids]
  (-> (graphql (str "query($ids:[ID!]!){nodes(ids:$ids){... on " (:type kind) "{" (selection kind) "}}}")
               (map #(vector "ids[]" %) ids))
      (.then (fn [{:keys [nodes]}]
               (one-by-one (fn [done node] (.then (complete graphql kind node) #(conj done %)))
                           [] (filter :number nodes))))
      (.then took!)
      (.catch (fn [e]
                (if (and (next ids) (overloaded? e))
                  (one-by-one (fn [_ half] (read-all! graphql kind took! half))
                              nil (split-at (quot (count ids) 2) ids))
                  (throw e))))))

;; --- what is known -----------------------------------------------------------

(defonce ^:private folder (atom nil))
;; What people said of thousands takes half a gigabyte, so it is only in memory while it is used.
(defonce ^:private known (atom {}))    ; {slug {:issues {number node} :pulls {number node}}}
(defonce ^:private unsaved (atom #{})) ; those of them that aren't like that in their file
(defonce ^:private digests (atom {}))  ; {slug what it takes to find out what is new, see `digest`}
(defonce ^:private versions (atom {})) ; {slug how often anything in it changed}
(defonce ^:private complete-at (atom {})) ; {[slug kind] how many more GitHub counted than there are, when nothing was left to read}

(defn open!
  "Keeps the files in `dir`. The same one again, as after a hot reload, changes nothing:
  something may be reading meanwhile."
  [dir]
  (when (not= dir @folder)
    (doseq [state [known digests complete-at]] (reset! state {}))
    (reset! unsaved #{})
    (swap! versions update-vals inc)
    (reset! folder dir)))

(defn- file-of [slug] (path/join @folder (str (str/replace slug "/" "+") ".json")))

(defn- by-number [nodes] (into {} (map (juxt :number identity)) nodes))

(defn- read-file [slug]
  (try
    (let [found (js->clj (js/JSON.parse (fs/readFileSync (file-of slug) "utf8")) :keywordize-keys true)]
      (when (= version (:version found))
        {:issues (by-number (:issues found)) :pulls (by-number (:pulls found))}))
    (catch :default _ nil))) ; there is none yet, or it can be asked for again

(defn of-repo
  "{:issues {number node} :pulls {number node}}, as last told."
  [slug]
  (or (@known slug)
      (let [found (or (when @folder (read-file slug)) {:issues {} :pulls {}})]
        (swap! known assoc slug found)
        found)))

(defn- digest [{:keys [issues pulls]}]
  {:issues  (update-vals issues :updatedAt)
   :pulls   (update-vals pulls :updatedAt)
   :lacking (into [] (comp (remove :baseRefName) (map :id)) (vals pulls))})

(defn- digest-of [slug]
  (or (@digests slug)
      (let [found (digest (of-repo slug))] (swap! digests assoc slug found) found)))

(defn revision "Another one once anything in a repository is different." [slug] (get @versions slug 0))

(defn- change! [slug f & args]
  (of-repo slug)
  (swap! known update slug #(apply f % args))
  (swap! unsaved conj slug)
  (swap! digests dissoc slug)
  (swap! versions update slug (fnil inc 0)))

(defn release!
  "Takes a repository out of memory. Its file has it, or else it stays."
  [slug]
  (when (and @folder (not (@unsaved slug)))
    (digest-of slug)
    (swap! known dissoc slug)))

(defn- save! [slug]
  (when (and @folder (@unsaved slug))
    (let [file (file-of slug) tmp (str file ".tmp")]
      (fs/mkdirSync @folder #js {:recursive true :mode 0700})
      (fs/writeFileSync tmp (js/JSON.stringify (clj->js (assoc (update-vals (@known slug) vals) :version version)))
                        #js {:mode 0600})
      (fs/renameSync tmp file)
      (swap! unsaved disj slug))))

;; --- catching up -------------------------------------------------------------

(defn- list-query [k]
  (str "query($o:String!,$n:String!,$after:String){repository(owner:$o,name:$n){found:"
       (case k :issues "issues" :pulls "pullRequests")
       "(first:100,after:$after,orderBy:{field:UPDATED_AT,direction:DESC}){
          totalCount pageInfo{hasNextPage endCursor} nodes{id number updatedAt}}}}"))

(defn- news
  "What has to be read, the one changed longest ago first, and the numbers that are gone.
  Those changed last are listed first, and what is read is always the oldest of what is
  left. So below one that didn't change nothing did, unless some were never read or are gone,
  which shows in how many there are."
  [graphql slug k]
  (let [[owner repo] (str/split slug #"/")
        before (k (digest-of slug))
        same?  #(= (:updatedAt %) (get before (:number %) ::none))]
    (letfn [(page [after found]
              (.then (graphql (list-query k) (cond-> {:o owner :n repo} after (assoc :after after)))
                     (fn [answer]
                       (let [{:keys [totalCount pageInfo nodes]} (get-in answer [:repository :found])
                             found (into found nodes)
                             n     (count (into (set (keys before)) (map :number) found))
                             end?  (not (:hasNextPage pageInfo))]
                         (if (or end?
                                 (>= (count found) most)
                                 (and (some same? nodes)
                                      (or (= n totalCount) (>= n most) (= (- totalCount n) (@complete-at [slug k])))))
                           {:total totalCount
                            :stale (sort-by (juxt :updatedAt :number) (vals (by-number (remove same? found))))
                            :gone  (when end? (remove (into #{} (map :number) found) (keys before)))}
                           (page (:endCursor pageInfo) found))))))]
      (page nil []))))

(defn catch-up!
  "Reads what is new in a repository, and resolves to how much is still left to read."
  [graphql slug]
  (-> (one-by-one
       (fn [left k]
         (.then (news graphql slug k)
                (fn [{:keys [total stale gone]}]
                  (when (seq gone) (change! slug update k #(apply dissoc % gone)))
                  (let [listed (into {} (map (juxt :number :updatedAt)) stale)
                        ;; one that changed since the list was made counts as not read yet: it would be
                        ;; listed above others that weren't, and hide them
                        as-of (fn [{:keys [number] :as node}] (assoc node :updatedAt (listed number (:updatedAt node))))
                        now   (take at-once stale)
                        later (- (count stale) (count now))]
                    (.then (one-by-one (fn [_ some-of]
                                         (read-all! graphql (kinds k)
                                                    #(change! slug update k into (by-number (map as-of %)))
                                                    (map :id some-of)))
                                       nil (partition-all in-one-go now))
                           (fn []
                             (when (zero? later) (swap! complete-at assoc [slug k] (- total (count (k (digest-of slug))))))
                             (when (or (seq now) (seq gone)) (save! slug))
                             (+ left later)))))))
       0 [:issues :pulls])
      ;; what did come in need not be asked for again
      (.catch (fn [e] (save! slug) (throw e)))))

(defn fill-in!
  "Asks for what the pull requests in an older file lack, a hundred at a time. What came in
  before one fails is kept."
  [graphql slug]
  (let [missing (:lacking (digest-of slug))
        add     (fn [pulls {:keys [number] :as found}]
                  (cond-> pulls (contains? pulls number) (update number merge found)))]
    (if (empty? missing)
      (js/Promise.resolve)
      (-> (one-by-one (fn [_ some-of]
                        (.then (graphql (str "query($ids:[ID!]!){nodes(ids:$ids){... on PullRequest{number " added-since "}}}")
                                        (map #(vector "ids[]" %) some-of))
                               (fn [{:keys [nodes]}] (change! slug update :pulls #(reduce add % nodes)))))
                      nil (partition-all 100 missing))
          (.finally #(save! slug))))))
