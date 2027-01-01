(ns akashi.main.git
  "Repositories found inside the workspace."
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.files :as files]
            [akashi.main.github :as github]
            [akashi.main.guard :as guard]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(def ^:private max-commits "Of one repository, the newest." 20000)
(def ^:private recent "Commits of which files are shown that the watcher didn't get to." 30)
(def ^:private max-changes "Files linked to one repository or commit." 200)
(def ^:private max-loose "Commits on no branch that only what is checked out leads to." 30)
(def ^:private max-pins "Submodules of one repository." 200)

(defn- run [repo args env]
  (util/exec "git" (-> guard/flags (into ["--no-optional-locks" "-C" repo]) (into args)) {:timeout 60000 :env env}))

(defn git
  "To read, without running anything that the repository names, see guard. Not for what looks into
  files, which is `status`."
  [repo & args]
  (run repo args (guard/env)))

(defn- status [repo & args]
  (.then (guard/looking repo) #(run repo (into ["status" "--ignore-submodules=dirty"] args) %)))

(defn act!
  "For what you told Akashi to do: with the hooks, filters and all else that git would run in a terminal."
  [repo & args]
  (util/exec "git" (into ["-c" "core.fsmonitor=false" "--no-optional-locks" "-C" repo] args) {:timeout 60000}))

(defn- nul-split [s] (str/split s #"\u0000" -1))

(defn- parse-branch
  "What is checked out, from the \"# branch.\" lines of git status: the :sha unless there is no commit
  yet, and how far :ahead and :behind its :upstream it is, unless that is gone."
  [line]
  (let [[k v] (str/split line #" " 2)]
    (case k
      "oid"      (when (not= "(initial)" v) {:sha v})
      "head"     {:head v}
      "upstream" {:upstream v}
      "ab"       (let [[_ ahead behind] (re-find #"\+(\d+) -(\d+)" v)]
                   {:ahead (parse-long ahead) :behind (parse-long behind)})
      nil)))

(defn parse-status
  "git status --porcelain=v2 --branch -z"
  [text]
  (loop [[entry & more] (nul-split text)
         acc {:changes []}]
    (cond
      (nil? entry) acc
      (str/starts-with? entry "# branch.") (recur more (merge acc (parse-branch (subs entry 9))))
      (str/starts-with? entry "1 ")
      (recur more (update acc :changes conj (str/join " " (drop 8 (str/split entry #" " -1)))))
      ;; renames carry the original path as an extra entry
      (str/starts-with? entry "2 ")
      (recur (rest more) (update acc :changes conj (str/join " " (drop 9 (str/split entry #" " -1)))))
      (str/starts-with? entry "u ")
      (recur more (update acc :conflicts (fnil conj [])
                          (str/join " " (drop 10 (str/split entry #" " -1)))))
      (str/starts-with? entry "? ")
      (recur more (update acc :changes conj (str/replace (subs entry 2) #"/$" "")))
      :else (recur more acc))))

(defn- repo-id [repo] (str "repo:" repo))
(defn- commit-id [repo sha] (str "commit:" repo "#" sha))

(defn- git-dirs
  "Where git keeps what is checked out in a repository, and where its settings and history, or nil
  if that can't be told. For a submodule or worktree `.git` is a file that says where, and a
  worktree shares the latter with another."
  [repo]
  (try
    (let [at (path/join repo ".git")]
      (if (.isDirectory (fs/statSync at))
        [at at]
        (let [dir    (path/resolve repo (second (re-find #"^gitdir: (.+)" (fs/readFileSync at "utf8"))))
              shared (path/join dir "commondir")]
          [dir (if (fs/existsSync shared)
                 (path/resolve dir (str/trim (fs/readFileSync shared "utf8")))
                 dir)])))
    (catch :default _ nil)))

(defn- git-dir "Where the settings and history are." [repo] (second (git-dirs repo)))

(defn- modified
  "When a file was last written, or nil if it isn't there or may not be looked at."
  [& parts]
  (try (some-> (fs/statSync (apply path/join parts) #js {:throwIfNoEntry false}) .-mtimeMs) (catch :default _ nil)))

(defn- shallow?
  "Whether it was cloned without all of its history, so that counting commits makes no sense."
  [repo]
  (boolean (some-> (git-dir repo) (path/join "shallow") fs/existsSync)))

(defn- describe-branch [repo [ref sha head]]
  (let [name (subs ref (count "refs/heads/"))]
    (store/snapshot (str "branch:" repo "#" name) :branch name
                    {:git/repo repo :git/branch name :git/current? (= "*" head)}
                    [["branch of" (repo-id repo)]
                     ["points to" (commit-id repo sha)]])))

;; There can be a hundred thousand commits, and as snapshots they take some 2 KB each. All that is
;; asked of most of them is whether they are still what was recorded. So this is what stays in
;; memory: `text` is what git said of it, as far as it matters, and `changes` how many files it
;; changed. `behind` is for one that is pinned, see `told-commits`.
(deftype ^:private Commit [repo text changes behind ^:mutable sum]
  Object
  (sha [_] (subs text 0 (.indexOf text "\u0000")))
  (id [this] (commit-id repo (.sha this))))

(defn- parse-commit [repo record]
  (let [[header names] (str/split record #"\u001f" 2)
        ;; git puts an empty entry and a line break before the first name
        changed (remove str/blank? (nul-split (str/replace names #"^\u0000?\n" "")))
        text    (str header "\u001f" (str/join "\u0000" (take max-changes changed)))]
    ;; a part of a text keeps all of that in memory, and this is from one about hundreds of commits
    (Commit. repo (.toString (js/Buffer.from text "utf8") "utf8") (count changed) nil nil)))

(defn- describe-commit [^Commit commit]
  (let [repo (.-repo commit)
        [header names] (str/split (.-text commit) #"\u001f" 2)
        [sha parents author at subject] (nul-split header)]
    (store/snapshot (commit-id repo sha) :commit (str (subs sha 0 7) " " subject)
                    {:git/repo repo :git/sha sha :git/subject subject :git/author author
                     :git/committed (* 1000 (js/parseInt at 10))
                     :git/files-changed (.-changes commit)
                     :git/behind-default (.-behind commit)}
                    (concat
                     (for [p (str/split parents #" ") :when (seq p)]
                       ["child of" (commit-id repo p)])
                     (for [p (nul-split names) :when (seq p)]
                       ["changed" (files/file-id (path/join repo p))])))))

(defn- news-of
  "The snapshot of a commit, unless `told?` says that is what was recorded."
  [^Commit commit told?]
  (let [known (.-sum commit)]
    (when-not (and known (told? (.id commit) known))
      (let [snapshot (describe-commit commit)]
        (set! (.-sum commit) (store/sum snapshot))
        (when-not (told? (.id commit) (.-sum commit)) snapshot)))))

(def ^:private log-options
  ;; without rename detection both the old and the new name are listed
  ["--name-only" "--no-renames" "--no-relative" "-z" "--format=%x1e%H%x00%P%x00%an%x00%ct%x00%s%x1f"])

(defn- parse-log [repo log]
  (->> (str/split log #"\u001e") (remove str/blank?) (map #(parse-commit repo %))))

(defonce ^:private complaints (atom {})) ; {[repo message] when that last went wrong}

(defn- complain!
  "Says what went wrong, but not again and again while it stays like that."
  [repo e]
  (let [k [repo (.-message e)] now (js/Date.now) before (@complaints k)]
    (swap! complaints assoc k now)
    (when-not (and before (< (- now before) 3600000))
      (js/console.error "git:" repo (.-message e)))))

;; By repository: what its refs were, the :shas of its history then, newest first, and in
;; :found by sha the Commit, or nil if it wasn't here. Also its :refs-now as of :refs-at, what
;; the commit :pins-of has as :pins, in :apart by [from to] how many commits are between those, and
;; the Commits that were :told for what was then :told-for.
(defonce ^:private older (atom {}))

(def ^:private trust-ms "What can change without a trace is asked again now and then." 60000)

(defn- or-unknown
  "For a question that is asked besides the others, whose answers are still good if it fails."
  [promise repo known]
  (.catch promise (fn [e] (complain! repo e) known)))

(defn- shas-in [text] (vec (remove str/blank? (str/split-lines text))))

(defn- loose
  "What is checked out if no branch or tag leads to it, and those before it for which that also goes,
  as after committing without a branch. Where history was cut short that can't be told of those."
  [repo head shas]
  (cond
    (or (nil? head) (some #{head} shas)) (js/Promise.resolve [])
    (shallow? repo)                      (js/Promise.resolve [head])
    :else
    (-> (git repo "rev-list" "-n" (str max-loose) head "--not" "--branches" "--remotes" "--tags")
        (.then #(or (not-empty (shas-in %)) [head]))
        (or-unknown repo [head]))))

(defn- history
  "The shas that `refs`, all its branches and tags, and `head`, what is checked out, lead to.
  Asked again only when those changed."
  [repo refs head]
  (let [before (@older repo)]
    (if (and (:shas before) (= [refs head] (:listed before)))
      (js/Promise.resolve (:shas before))
      (.then
       ;; with no branches yet there is no history to ask for
       (if (str/blank? refs)
         (js/Promise.resolve "")
         (git repo "rev-list" "--branches" "--remotes" "--tags" "--date-order" "-n" (str max-commits)))
       (fn [text]
         (let [shas (shas-in text)]
           (.then (loose repo head shas)
                  (fn [loose]
                    (let [shas (into loose shas)]
                      (swap! older update repo assoc :listed [refs head] :shas shas)
                      shas)))))))))

(defn- by-repo [commit-ids]
  (persistent!
   (reduce (fn [m id]
             (let [at (.lastIndexOf id "#") repo (subs id (count "commit:") at)]
               (assoc! m repo (conj (get m repo #{}) (subs id (inc at))))))
           (transient {})
           commit-ids)))

(defonce ^:private led-to (atom {})) ; {source [version commits-by-repo]}

(defn- once-per-version
  "What `f` makes of all that a source told. Made again once that changed, and the same object if
  it is equal nevertheless."
  [k source f]
  (let [now (store/version source) [before known] (@led-to k)]
    (if (= now before)
      known
      (let [made (f) made (if (= made known) known made)]
        (swap! led-to assoc k [now made])
        made))))

(defn- wanted
  "By repository, the commits that something on the graph leads to, like a pull request."
  []
  (let [each (mapv (fn [source] (once-per-version source source #(by-repo (store/commits-from source))))
                   [:github :race :discord])
        [before known] (@led-to :all)]
    (if (and before (every? true? (map identical? before each)))
      known
      (let [all (apply merge-with into each)]
        (swap! led-to assoc :all [each all])
        all))))

(defn- pinned
  "By submodule, the commits of it that the repositories around it pin."
  []
  (once-per-version :pins :git
                    #(by-repo (for [{:keys [edges]} (store/resources-from :git [:repo]), [rel to] edges :when (= "pins" rel)]
                                to))))

(defn- fetched-at [repo]
  (some-> (git-dir repo) (modified "FETCH_HEAD")))

(defn- commits
  "The Commits with these `shas`, whichever branch they are on. A commit never changes,
  so each is read once. One that isn't here is looked for again when `refs` did change, or
  something was fetched, which needn't change those."
  [repo refs shas]
  (let [refs   [refs (fetched-at repo)]
        before (@older repo)
        known  (cond->> (:found before) (not= refs (:refs before)) (into {} (filter val)))
        unread (remove #(contains? known %) shas)]
    (.then (js/Promise.all
            (into-array (for [some-of (partition-all 500 unread)]
                          (apply git repo "-c" "log.showRoot=true" "log" "--no-walk=unsorted" "--ignore-missing"
                                 (concat log-options some-of)))))
           (fn [logs]
             (let [found (-> (or known {})
                             (into (map #(vector % nil)) unread)
                             (into (comp (mapcat #(parse-log repo %)) (map (fn [^Commit c] [(.sha c) c]))) logs))]
               (swap! older update repo assoc :refs refs :found found)
               (keep found shas))))))

(def ^:private few "Of a commit that changed more files than this, none is shown for that alone." 30)

(defn- changed-files
  "Files and folders that the watcher may not have got to, but that `commits` changed."
  [commits]
  (->> commits
       (filter (fn [^Commit c] (>= few (.-changes c))))
       (mapcat (comp :edges describe-commit))
       (keep (fn [[rel to]] (when (= "changed" rel) (subs to (count (files/file-id ""))))))
       distinct
       (mapcat files/lineage)))

(defn- hosted-at
  "git remote -v: the GitHub repositories among the remotes."
  [text]
  (distinct (keep #(some-> (re-find #"\t(.+) \(fetch\)" %) second github/parse-remote)
                  (str/split-lines text))))

(defn- origin
  "The GitHub repository that `origin`, among the remotes, is, or nil."
  [text]
  (some-> (re-find #"(?m)^origin\t(.+) \(fetch\)" text) second github/parse-remote))

(defn- written
  "When the settings that decide what a repository's remotes are were last written, or nil
  when it isn't known where they are."
  [repo]
  (when-let [dir (git-dir repo)]
    [(modified dir "config") (modified (os/homedir) ".gitconfig") (modified (os/homedir) ".config" "git" "config")]))

(defonce ^:private listed (atom {})) ; {repo {:written :at :text}}

(defn- remotes
  "git remote -v. Starting a program takes a process this large a while, for each repository
  every few seconds, so only when the settings changed. They can include other files."
  [repo]
  (let [now (written repo) {:keys [at text] before :written} (@listed repo)]
    (if (and now (= now before) (< (- (js/Date.now) at) trust-ms))
      (js/Promise.resolve text)
      (.then (git repo "remote" "-v")
             (fn [text]
               (swap! listed assoc repo {:written now :at (js/Date.now) :text text})
               text)))))

;; --- how far behind ----------------------------------------------------------

(defn- all-refs
  "git for-each-ref: every branch and tag, those of its remotes included."
  [repo]
  (.then (git repo "for-each-ref" "--format=%(refname)%00%(objectname)%00%(HEAD)%00%(symref)"
              "refs/heads" "refs/remotes" "refs/tags")
         (fn [refs]
           (swap! older update repo
                  (fn [before]
                    (cond-> (assoc before :refs-now refs :refs-at (js/Date.now))
                      ;; what couldn't be counted before may be here now
                      (not= refs (:refs-now before)) (update :apart #(into {} (filter val) %)))))
           refs)))

(defn- known-refs
  "The same, without asking if that was done just before, as for a repository that is on the graph itself."
  [repo]
  (let [{:keys [refs-now refs-at]} (@older repo)]
    (if (and refs-now (< (- (js/Date.now) refs-at) trust-ms))
      (js/Promise.resolve refs-now)
      (all-refs repo))))

(defn- default-branch
  "[name sha] of the branch of `origin` that everyone starts from, as last fetched, or nil. A clone
  is told which that is, but not if `origin` was added later."
  [refs]
  (let [remote "refs/remotes/"
        found  (into {} (map (fn [line] (let [[ref sha _ to] (nul-split line)] [ref {:sha sha :to to}])))
                     (str/split-lines refs))]
    (some #(when-let [{:keys [sha]} (found %)] [(subs % (count remote)) sha])
          [(:to (found (str remote "origin/HEAD"))) (str remote "origin/main") (str remote "origin/master")])))

(defn- behind
  "How many commits lead to `to` but not to `from`. nil if there is no telling, as when one of them isn't
  here. Commits never change, so it is counted once."
  [repo from to]
  (let [known (get-in @older [repo :apart [from to]] :not-asked)]
    (cond
      (or (nil? from) (nil? to) (shallow? repo)) (js/Promise.resolve nil)
      (= from to)                                (js/Promise.resolve 0)
      (not= :not-asked known)                    (js/Promise.resolve known)
      :else (.then (.then (git repo "rev-list" "--count" (str from ".." to))
                          #(parse-long (str/trim %))
                          (constantly nil))
                   (fn [n] (swap! older assoc-in [repo :apart [from to]] n) n)))))

(defn- pins
  "[sha path] of each submodule in the commit `head`. Only asked for another one: it never changes."
  [repo head]
  (let [{:keys [pins pins-of]} (@older repo)]
    (if (or (nil? head) (= head pins-of))
      (js/Promise.resolve (when head pins))
      (-> (git repo "ls-tree" "-r" "-d" "-z" head) ; -d leaves out files, which are most of it
          (.then (fn [text]
                   (let [found (into [] (comp (keep #(re-find #"^160000 commit (\S+)\t([\s\S]+)$" %)) (map (comp vec rest))
                                              (take max-pins))
                                     (nul-split text))]
                     (swap! older update repo assoc :pins found :pins-of head)
                     found)))
          (or-unknown repo pins)))))

(defn- submodules
  "What the commit `head` pins: the :path and :sha of each, and how far that is :behind the
  default branch of the submodule, if there is any telling."
  [repo head]
  (.then (pins repo head)
         (fn [pins]
           (util/in-turns
            3
            (fn [[sha p]]
              (let [dir (path/join repo p)]
                (-> ;; in the empty folder of one that isn't cloned, git answers for the repository around it
                    (if (fs/existsSync (path/join dir ".git"))
                      (.then (known-refs dir) #(behind dir sha (second (default-branch %))))
                      (js/Promise.resolve nil))
                    (or-unknown dir nil)
                    (.then (fn [n] {:path p :sha sha :behind n})))))
            pins))))

;; --- one repository ----------------------------------------------------------

(defn- describe-repo
  [repo {:keys [head sha upstream ahead behind changes conflicts]}
   {:keys [remotes default behind-default submodules out-of-date?]}]
  (let [detached? (and sha (= "(detached)" head))
        shallow?  (shallow? repo)
        edges     (fn [rel paths]
                    (for [p (take max-changes paths)]
                      [rel (files/file-id (path/join repo p))]))]
    (store/snapshot (repo-id repo) :repo (path/basename repo)
                    {:git/repo repo
                     :git/head (if detached? (subs sha 0 7) head)
                     :git/detached? (when detached? true)
                     :git/changes (+ (count changes) (count conflicts))
                     :git/conflicts (not-empty conflicts)
                     :git/upstream upstream
                     :git/ahead (when-not shallow? ahead)
                     :git/behind (when-not shallow? behind)
                     :git/default-branch (first default)
                     :git/behind-default behind-default
                     :git/shallow? (when shallow? true)
                     :git/out-of-date? out-of-date?
                     :git/pins (not-empty (into {} (map (juxt :path :behind)) submodules))}
                    (concat [["located at" (files/file-id repo)]]
                            (when sha [["has checked out" (commit-id repo sha)]])
                            (for [slug (hosted-at remotes)]
                              ["hosted at" (github/repo-id slug)])
                            (for [{:keys [path sha]} submodules]
                              ["pins" (commit-id (path/join repo path) sha)])
                            (edges "has conflicts in" conflicts)
                            (edges "has changes in" changes)))))

(defn- newest
  "The commit that GitHub said last is the newest. Whether that is here only git can tell, so it is
  said of the clone."
  [remotes]
  (some-> (origin remotes) github/repo-id store/resource (get-in [:attrs :github/head])))

(defn- told-commits
  "The Commits on all branches and tags, and those others. The same vector as before
  if nothing they depend on changed, as there can be tens of thousands."
  [repo refs head others pinned]
  (let [now [refs head others pinned (fetched-at repo)] {:keys [told told-for]} (@older repo)]
    (if (= now told-for)
      (js/Promise.resolve told)
      (-> (history repo refs head)
          (.then (fn [shas] (commits repo refs (distinct (concat shas others (keys pinned))))))
          (.then (fn [found]
                   (let [found (into [] (map (fn [^Commit c]
                                               (if-let [n (some->> (not-empty pinned) (#(get % (.sha c))))]
                                                 (Commit. repo (.-text c) (.-changes c) n nil)
                                                 c)))
                                     found)]
                     (swap! older update repo assoc :told found :told-for now)
                     found)))))))

(defn- look-at
  "What git says of one repository: in :here itself and its branches, in :commits all on those, on
  the branches of its remotes and under its tags, and others that something else leads to: those
  `wanted`, and as a submodule those `pinned`."
  [repo wanted pinned]
  (.then
   (js/Promise.all
    #js [(status repo "--porcelain=v2" "--branch" "-z") (all-refs repo) (remotes repo)])
   (fn [[status refs remotes]]
     (let [{:keys [sha] :as status} (parse-status status)
           branches (filter #(str/starts-with? (first %) "refs/heads/") (map nul-split (str/split-lines refs)))
           [_ tip :as default] (default-branch refs)
           newest   (newest remotes)]
       (-> (js/Promise.all (into-array (for [sha pinned] (.then (behind repo sha tip) #(vector sha %)))))
           (.then (fn [pinned]
                    (js/Promise.all
                     #js [(told-commits repo refs sha
                                        (-> (into #{} (map second) branches) (into wanted) (into (when newest [newest])))
                                        (into {} pinned))
                          (behind repo sha tip)
                          (submodules repo sha)])))
           (.then (fn [[commits behind-default submodules]]
                    {:here    (into [(describe-repo repo status
                                                    {:remotes remotes :default default :behind-default behind-default :submodules submodules
                                                     :out-of-date? (when newest (nil? (get-in @older [repo :found newest])))})]
                                    (map #(describe-branch repo %))
                                    branches)
                     :commits commits})))))))

(defn scan
  "Snapshots for one repository, its branches, its commits and what those changed."
  [repo]
  (.then (look-at repo (get (wanted) repo) (get (pinned) repo))
         (fn [{:keys [here commits]}]
           (concat here (map describe-commit commits) (changed-files (take recent commits))))))

(defn- repos []
  (->> (files/known :directory)
       (filter #(fs/existsSync (path/join % ".git")))))

(defn- last-known [repo]
  (->> (concat (store/of-repo :git repo)
               (->> (store/resources-from :git [:file :directory])
                    (filter #(util/inside? repo (get-in % [:attrs :file/path])))))
       (mapv #(dissoc % :source))))

;; --- which to ask about -------------------------------------------------------

(def ^:private busy-ms "One where something happened is asked about each time for this long." 120000)

(defn- quiet-ms
  "How long to leave one alone where nothing seems to happen: half a minute to a minute, not the
  same for all, so that they don't all have their turn at once."
  [repo]
  (+ 30000 (mod (hash repo) 30000)))

;; {repo {:marks :leads :asked-at :busy-at, and what was found: :here :commits}}
(defonce ^:private looked (atom {}))

(defn- marks
  "When git last wrote what it writes for about everything it does."
  [repo]
  (let [[own shared] (git-dirs repo)]
    (when own
      (into (mapv #(modified own %) ["HEAD" "index" "logs/HEAD"])
            (map #(modified shared %))
            ["FETCH_HEAD" "config" "packed-refs" "shallow" "refs/heads" "refs/tags" "refs/remotes" "refs/remotes/origin"]))))

(defn- around
  "Those of these repositories that any of the paths is in."
  [repos paths]
  (let [repos (set repos)]
    (loop [folders (into #{} (map path/dirname) paths) seen #{}]
      (let [new (into #{} (remove seen) folders)]
        (if (empty? new)
          (into #{} (filter repos) (into seen paths))
          (recur (into #{} (map path/dirname) new) (into seen new)))))))

(defn- look-if-due!
  "Asks git, or not if nothing seems to have happened and it was asked a short while ago. Changes
  that leave no trace, as in a file that isn't watched, are seen the next time."
  [repo touched? leads]
  (let [now    (js/Date.now)
        marks  (marks repo)
        before (@looked repo)
        ;; one that can't be read has no marks
        news?  (or touched? (nil? before) (not= marks (:marks before)) (not= leads (:leads before)))
        busy-at (if news? now (:busy-at before))]
    (if (or news? (< (- now busy-at) busy-ms) (<= (quiet-ms repo) (- now (:asked-at before))))
      (-> (js/Promise.resolve)
          (.then #(apply look-at repo leads))
          ;; one unreadable repo must not look like a deleted one
          (.catch (fn [e]
                    (complain! repo e)
                    (or (not-empty (select-keys before [:here :commits])) {:here (last-known repo) :commits []})))
          (.then (fn [{:keys [here commits]}]
                   (let [same? (= here (:here before))]
                     (swap! looked assoc repo
                            {:marks marks :leads leads :asked-at now
                             :busy-at (if (and same? (identical? commits (:commits before))) busy-at now)
                             :here    (if same? (:here before) here)
                             :commits commits})))))
      (js/Promise.resolve nil))))

;; --- recording ----------------------------------------------------------------

;; What was recorded last, in :parts by [repo what], and the :version of all that git told since then.
(defonce ^:private recorded (atom nil))

(defonce ^:private files-of (atom {})) ; {repo [what they depend on, snapshots]}

(defn- shown-files
  "For the commits of a repository, `changed-files`. Those also depend on what others tell of,
  which is another one if `now` is."
  [repo commits now]
  (let [[before of known] (@files-of repo)]
    (if (and (= now before) (identical? of commits))
      known
      (let [files (vec (changed-files (take recent commits))) files (if (= files known) known files)]
        (swap! files-of assoc repo [now commits files])
        files))))

(defn- id-of [x] (if (instance? Commit x) (.id ^Commit x) (:resource/id x)))
(defn- ids [part] (let [found (js/Set.)] (run! #(.add found (id-of %)) part) found))

(defn- news
  "Snapshots of what is in these parts and isn't recorded like that."
  [parts]
  (let [told? (store/told? :git (transduce (map count) + parts))]
    (->> (into {} (comp cat
                        (keep #(if (instance? Commit %) (news-of % told?) %))
                        (map (juxt :resource/id identity)))
               parts)
         vals
         (store/unclaimed :git))))

(defn- record!
  "Only what is in parts that are not the same vector as the last time, as long as nobody else
  told of anything that was git's."
  [parts]
  (let [{before :parts :keys [version]} @recorded
        changed (into {} (remove (fn [[k part]] (identical? part (get-in before [k :part])))) parts)
        dropped (remove #(contains? parts %) (keys before))
        now     (reduce-kv (fn [m k part] (assoc m k {:part part :ids (ids part)}))
                           (apply dissoc before dropped)
                           changed)]
    (reset! recorded nil) ; if this fails all is compared the next time
    (cond
      (not= version (store/version :git))
      (let [there (js/Set.)]
        (doseq [{:keys [ids]} (vals now)] (.forEach ^js ids #(.add there %)))
        (store/update! :git (news (vals parts)) (store/gone :git there)))

      (or (seq changed) (seq dropped))
      (let [there (map :ids (vals now))
            gone  (into #{}
                        (comp (mapcat #(es6-iterator-seq (.values ^js (get-in before [% :ids]))))
                              (remove (fn [id] (some (fn [^js ids] (.has ids id)) there))))
                        (concat dropped (filter before (keys changed))))]
        (store/update! :git (news (vals changed)) gone)))
    (reset! recorded {:parts now :version (store/version :git)})))

(defonce ^:private by-time (atom {})) ; {repo [commits [[seconds id], the oldest first]]}, for made-between

(defn- timed [repo]
  (let [{:keys [commits]} (@looked repo) [before known] (@by-time repo)]
    (if (identical? commits before)
      known
      (let [known (into [] (comp (filter #(instance? Commit %))
                                 (map (fn [^Commit c] [(js/parseInt (nth (nul-split (.-text c)) 3) 10) (.id c)])))
                        commits)
            known (vec (sort-by first known))]
        (swap! by-time assoc repo [commits known])
        known))))

(defn made-between
  "Ids of the commits of a repository made in these seconds, both included."
  [repo from to]
  (let [all (or (timed repo) []) ; git may not have been asked about it yet
        at  (loop [low 0 high (count all)]
              (if (< low high)
                (let [mid (quot (+ low high) 2)] (if (< (first (nth all mid)) from) (recur (inc mid) high) (recur low mid)))
                low))]
    (into [] (comp (take-while #(<= (first %) to)) (map second)) (subvec all at))))

(defn poll! []
  (let [repos  (vec (repos))
        wanted (wanted) pinned (pinned)
        touched (around repos (files/touched!))]
    (.then (util/in-turns 3 (fn [repo] (look-if-due! repo (contains? touched repo) [(get wanted repo) (get pinned repo)]))
                          repos)
           (fn []
             (doseq [state [looked files-of]] (swap! state select-keys repos))
             (let [now [(mapv store/version [:files :documents :git]) (store/roots)]]
              (record! (into {}
                            (mapcat (fn [repo]
                                      (let [{:keys [here commits]} (@looked repo)]
                                        {[repo :here] here [repo :commits] commits [repo :files] (shown-files repo commits now)})))
                            repos)))))))

(defn inspect [{:keys [attrs] :resource/keys [kind]}]
  (let [{:git/keys [repo sha branch]} attrs]
    (case kind
      :repo   (status repo "--short" "--branch")
      :branch (git repo "log" "-n" "20" "--oneline" "--decorate" (str "refs/heads/" branch))
      :commit (git repo "show" "--stat" "--no-ext-diff" "--no-textconv" "--format=%H%n%an, %ad%n%n%B" sha))))
