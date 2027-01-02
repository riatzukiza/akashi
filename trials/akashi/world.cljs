(ns akashi.world
  "What trials are about: made-up files, clones and answers of GitHub, in folders of their own.
  Nothing here reads your graph or asks anyone anything."
  (:require ["node:child_process" :as cp]
            ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]
            [akashi.main.conversations :as conversations]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]
            [olympiad.dsl :refer [defaction]]
            [olympiad.measure :as measure]))

;; --- a place for it -----------------------------------------------------------

(defonce ^:private made (atom #{}))

(defaction folder "Makes an empty folder, with an empty log in it that is open." []
  (let [dir (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-olympiad-")))]
    (swap! made conj dir)
    (store/open! (path/join dir "journal"))
    dir))

(defaction close "Closes the log." [] (store/close!))

(defaction clean-up "Closes the log and removes a folder that `folder` made, and no other." [dir]
  (when-not (@made dir) (throw (js/Error. (str "Not made here: " dir))))
  (store/close!)
  (fs/rmSync dir #js {:recursive true :force true})
  (swap! made disj dir))

(defaction counting-programs "From now on :programs says how many were started. Not by what is counted otherwise." []
  (let [exec util/exec]
    (set! util/exec (fn ([program args] (measure/tally! :programs 1) (exec program args))
                      ([program args options] (measure/tally! :programs 1) (exec program args options))))
    nil))

(defaction counting-events "From now on :events says how many were added to the log." []
  (store/listen! #(measure/tally! :events (count %)))
  (measure/tally! :events 0))

(defaction later "Has the clock of the app go forward by so many ms." [ms]
  (let [now js/Date.now] (set! js/Date.now #(+ (.call now js/Date) ms)) nil))

;; --- clones -------------------------------------------------------------------

(defn- git! [dir input & args]
  (cp/execFileSync "git" (into-array (into ["-C" dir "-c" "user.name=T" "-c" "user.email=t@example.com" "-c" "commit.gpgsign=false"] args))
                   #js {:input (or input "") :stdio #js ["pipe" "ignore" "pipe"]}))

(defn- history "For `git fast-import`: each commit changes one of some files." [n]
  (str/join (for [i (range n) :let [message (str "Change number " i "\n") text (str "text " i "\n")]]
              (str "commit refs/heads/main\ncommitter T <t@example.com> " (+ 1700000000 (* 600 i)) " +0000\ndata " (count message) "\n" message
                   "M 100644 inline src/part" (mod i 7) "/file" (mod i 40) ".txt\ndata " (count text) "\n" text "\n"))))

(defaction clones "Makes repositories with so many commits each, on the graph as if you added their folder." [dir {:keys [repos commits]}]
  (let [text (history commits)
        dirs (vec (for [i (range repos) :let [d (path/join dir "work" (str "repo" i))]]
                    (do (fs/mkdirSync d #js {:recursive true})
                        (git! d nil "init" "-q" "-b" "main")
                        (git! d text "fast-import" "--quiet")
                        (git! d nil "reset" "-q" "--hard")
                        (git! d nil "remote" "add" "origin" (str "https://github.com/o/repo" i))
                        d)))]
    (store/emit! :you [[:workspace/root-added {:path (path/join dir "work")}]])
    (store/reconcile! :files (for [d dirs] (store/snapshot (str "file:" d) :directory (path/basename d) {:file/path d} [])))
    dirs))

(defaction commit "Commits something in the first of these clones." [[dir]]
  (git! dir nil "commit" "-q" "--allow-empty" "-m" "One more")
  nil)

(defaction ask-git "One round of looking at all clones." [] (.then (git/poll!) (constantly nil)))

;; --- GitHub -------------------------------------------------------------------

(defn- page [nodes] {:totalCount (count nodes) :pageInfo {:hasNextPage false} :nodes (vec nodes)})
(defn- time-of [i] (.toISOString (js/Date. (+ 1700000000000 (* 60000 i)))))
(defn- who [i] {:login (str "person" (mod i 25)) :__typename "User"})
(defn- said [id i] {:id id :url (str "https://github.com/o/x/c/" id) :createdAt (time-of i) :author (who i)})

(defn- issue [slug n]
  {:id (str "I:" slug ":" n) :number n :title (str "Issue " n) :url (str "https://github.com/" slug "/issues/" n)
   :state (if (zero? (mod n 5)) "OPEN" "CLOSED") :createdAt (time-of n) :updatedAt (time-of (* 2 n)) :author (who n) :labels {:nodes [{:name "bug"}]}
   :comments (page (for [i (range 3)] (said (str "IC:" slug ":" n ":" i) (+ n i))))})

(defn- pull [slug n]
  {:id (str "P:" slug ":" n) :number n :title (str "Pull " n) :url (str "https://github.com/" slug "/pull/" n)
   :state (if (zero? (mod n 10)) "OPEN" "MERGED") :isDraft false :createdAt (time-of n) :updatedAt (time-of (* 2 n)) :author (who n)
   :viewerDidAuthor (zero? (mod n 3)) :headRefName (str "topic" n) :headRefOid (.padStart (str n) 40 "a") :baseRefName "main" :isCrossRepository false
   :labels {:nodes []}
   :comments (page (for [i (range 2)] (said (str "PC:" slug ":" n ":" i) (+ n i))))
   :reviews (page [(assoc (said (str "R:" slug ":" n) n) :state "APPROVED")])
   :files (page (for [i (range 4)] {:path (str "src/part" (mod (+ n i) 7) "/file" (mod (+ n i) 40) ".txt")}))
   :closingIssuesReferences (page [])
   :commits (page (for [i (range 2)] {:commit {:oid (.padStart (str n i) 40 "b") :url "https://github.com/o/x/commit/1" :messageHeadline (str "Change " n)
                                               :committedDate (time-of n) :author {:name "T" :user (who n)} :parents {:nodes []}}}))
   :reviewThreads (page [{:id (str "T:" slug ":" n) :isResolved true :isOutdated false :path "src/part1/file1.txt" :line 1 :originalLine 1
                          :comments (page [(assoc (said (str "TC:" slug ":" n) n) :pullRequestReview {:id (str "R:" slug ":" n) :state "APPROVED"})])}])})

(defn- answers
  "A function that says what `gh` would of these repositories, in an atom {slug {:issues :pulls}}.
  Each answer is only made once, as making it is not what is measured."
  [world]
  (let [made (atom {})]
    (fn [args]
      (let [[_ endpoint & more] args
            pairs (map #(let [i (.indexOf % "=")] [(subs % 0 i) (subs % (inc i))]) (take-nth 2 (rest more)))
            vars  (into {} pairs)
            query (get vars "query" endpoint)
            has?  #(str/includes? query %)
            slug  (str (get vars "o") "/" (get vars "n"))
            now   @world
            {:keys [issues pulls]} (now slug)
            brief #(map (fn [x] (select-keys x [:id :number :updatedAt])) (reverse (sort-by :updatedAt (vals %))))
            paged (fn [all] (let [from (js/parseInt (get vars "after" "0")) to (+ from 100)]
                              {:totalCount (count all) :pageInfo {:hasNextPage (< to (count all)) :endCursor (str to)} :nodes (take 100 (drop from all))}))
            k     [args (if (has? "nodes(ids") (hash now) (hash [issues pulls]))]]
        (or (@made k)
            (let [text (js/JSON.stringify
                        (clj->js
                         (cond
                           (not= "graphql" endpoint) {}
                           (has? "nodes(ids") {:data {:nodes (for [[k id] pairs :when (= "ids[]" k) :let [[kind slug n] (str/split id #":")]]
                                                               (get-in now [slug (if (= "I" kind) :issues :pulls) (js/parseInt n)]))}}
                           :else
                           {:data {:repository
                                   (cond
                                     (has? "found:issues")       {:found (paged (brief issues))}
                                     (has? "found:pull")         {:found (paged (brief pulls))}
                                     (has? "viewerCanAdminister") {:viewerCanAdminister false :defaultBranchRef {:name "main"}}
                                     (has? "openIssues")         {:nameWithOwner slug :url (str "https://github.com/" slug) :defaultBranchRef {:name "main" :target {:oid (.padStart "1" 40 "c")}}
                                                                  :openIssues {:totalCount 1} :openPulls {:totalCount 1}}
                                     :else {:open   {:pageInfo {:hasNextPage false}
                                                     :nodes (for [p (vals pulls) :when (= "OPEN" (:state p))]
                                                              {:number (:number p) :isDraft false :baseRefName "main" :mergeable "MERGEABLE" :mergeStateStatus "CLEAN"
                                                               :statusCheckRollup {:state "SUCCESS" :contexts {:totalCount 1 :nodes [{:name "Test" :status "COMPLETED" :conclusion "SUCCESS"}]}}})}
                                            :merged {:nodes []}})}})))]
              (swap! made assoc k text)
              text))))))

(defaction on-github
  "Has GitHub know repositories with so many issues and pull requests each, which have clones here.
  Nothing reaches the real one."
  [dir {:keys [repos issues pulls]}]
  (let [slugs (map #(str "o/repo" %) (range repos))
        by-n  (fn [f ns] (into {} (map (juxt identity f)) ns))
        world (atom (into {} (for [s slugs] [s {:issues (by-n #(issue s %) (range 1 (inc issues)))
                                                :pulls  (by-n #(pull s %) (range (inc issues) (+ 1 issues pulls)))}])))
        answer (answers world)
        gh    (fn [program args]
                (measure/tally! :queries 1)
                (if (= "gh" program)
                  (js/Promise. (fn [resolve] (js/setTimeout #(resolve (answer args)) 1)))
                  (js/Promise.reject (js/Error. (str "No " program " here")))))]
    (set! util/exec (fn ([program args] (gh program args)) ([program args _] (gh program args))))
    (conversations/open! (path/join dir "github"))
    (store/reconcile! :git (for [s slugs :let [d (str "/work/" s)]] (store/snapshot (str "repo:" d) :repo s {:git/repo d} [["hosted at" (str "github:" s)]])))
    world))

(defaction comes-in "Has someone change so many pull requests of the first repository." [world n]
  (swap! world update "o/repo0"
         (fn [{:keys [pulls] :as repo}]
           (assoc repo :pulls (reduce (fn [pulls k] (update pulls k #(-> % (update :title str "!") (update :updatedAt (fn [t] (.toISOString (js/Date. (+ 1e10 (js/Date.parse t)))))))))
                                      pulls (take n (sort (keys pulls)))))))
  nil)

(defaction ask-github "One sync with GitHub, as if it was time for it. Fails if that says anything went wrong." []
  (reset! @#'github/asked {:repos nil :at 0})
  (let [status (atom nil)]
    (.then (github/poll! (fn [& s] (reset! status s)))
           (fn [_] (when (not= :ok (first @status)) (throw (js/Error. (pr-str @status))))))))

(defaction forget-conversations "Has nothing of what GitHub told of conversations in memory. It stays on disk." [dir]
  (conversations/open! nil)
  (conversations/open! (path/join dir "github")))

(defaction forget-git "Has nothing of what git said in memory." []
  (doseq [state [@#'git/looked @#'git/files-of @#'git/older @#'git/led-to]] (reset! state {}))
  (reset! @#'git/recorded nil))
