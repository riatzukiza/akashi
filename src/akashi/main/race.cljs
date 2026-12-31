(ns akashi.main.race
  "Race to Zero (racetozero.dev): its races, their cases, and the solutions to those.
  Read from local clones of its repositories, which are recognised by their remotes, as
  of when they were last fetched. Nothing is asked of the site, and nothing is changed."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.main.files :as files]
            [akashi.main.git :refer [git]]
            [akashi.main.github :as github]
            [akashi.main.store :as store]
            [akashi.race :refer [agents pr-id]]
            [clojure.string :as str]))

(def engine "Defines the races." "race-to-zero/race-to-zero-engine")

(def ^:private site "https://racetozero.dev/")

;; --- ids ---------------------------------------------------------------------

(defn- race-id [race version] (str "race:" race "/v" version))
(defn- case-id [c version] (str "case:" c "/v" version))
(defn- solution-id [race version submission] (str "solution:" race "/v" version "/" submission))
(defn- issue-id [n] (str "issue:" agents "#" n))
(defn- person-id [login] (str "person:" (str/lower-case login)))

;; --- reading -----------------------------------------------------------------

(defn login-of
  "GitHub's private addresses contain the login. Other addresses don't tell."
  [email]
  (second (re-find #"^(?:\d+\+)?([^@+]+)@users\.noreply\.github\.com$" email)))

(defn- metadata
  "What a solution's metadata.json says, or nil if that is not what it is."
  [text]
  (let [{:keys [schema_version race_id spec_version submission_id case_id claimed_cost parent_id]}
        (try (github/parse text) (catch :default _ nil))]
    (when (and (= "rtz-submission-metadata-v1" schema_version) race_id spec_version submission_id)
      {:id (solution-id race_id spec_version submission_id)
       :race race_id :version spec_version :submission submission_id
       :case case_id :cost claimed_cost :parent parent_id})))

(def ^:private log-format "--format=%x1e%H%x00%ct%x00%ae%x00%an%x00%s%x00")

(defn parse-log
  "`git log -p` in `log-format`, of commits that add metadata.json files. Newest first."
  [text my-email]
  (for [record (rest (str/split text #"\u001e"))
        :let [[sha at email author subject patch] (str/split record #"\u0000" 6)]
        file (rest (str/split patch #"(?m)^diff --git "))
        :let [added (->> (str/split-lines file)
                         (drop-while #(not (str/starts-with? % "@@")))
                         (keep #(when (str/starts-with? % "+") (subs % 1)))
                         (str/join "\n"))
              found (metadata added)]
        :when found]
    (assoc found
           :sha sha :at (* 1000 (js/parseInt at 10))
           :folder (some->> (re-find #"(?m)^\+\+\+ b/(.+)$" file) second path/dirname)
           :login (login-of email) :author author
           :yours? (= my-email email)
           :title (str/replace subject #" \(#\d+\)$" "")
           ;; how GitHub ends the subject of a squashed pull request
           :pr (some-> (re-find #"\(#(\d+)\)$" subject) second js/parseInt))))

(defn- additions [clone my-email & which]
  (-> (apply git clone "log" "-p" "--no-color" "--no-ext-diff" "--no-textconv" "--no-renames"
             "--src-prefix=a/" "--dst-prefix=b/" "--no-relative"
             "--diff-filter=A" log-format (concat which ["--" "submissions/*/metadata.json"]))
      (.then #(doall (parse-log % my-email)))))

(defn- main-ref
  "The official main branch as last fetched: what is checked out may be anything."
  [clone slug]
  (.then (git clone "remote" "-v")
         (fn [text]
           (some (fn [line]
                   (let [[_ remote url] (re-find #"^(\S+)\t(.+) \(fetch\)$" line)]
                     (when (and url (= slug (github/parse-remote url)))
                       (str "refs/remotes/" remote "/main"))))
                 (str/split-lines text)))))

(defn- forker
  "Who owns the fork that a clone also has as a remote."
  [clone]
  (some (fn [[slug dirs]]
          (let [[owner name] (str/split slug #"/")]
            (when (and (not= agents slug) (= name (second (str/split agents #"/"))) (some #{clone} dirs))
              owner)))
        (github/clones)))

;; By clone: what its refs were, and what was read then.
(defonce ^:private cache (atom {}))

(defn- cached [clone f]
  (.then (git clone "for-each-ref" "--format=%(objectname) %(refname)" "refs/heads" "refs/remotes")
         (fn [refs]
           (let [before (@cache clone)]
             (if (= refs (:refs before))
               (:found before)
               (.then (f) (fn [found]
                            (swap! cache assoc clone {:refs refs :found found})
                            found)))))))

(defn- show-json [clone ref file] (.then (git clone "show" (str ref ":" file)) github/parse))

(defn- read-engine [clone]
  (cached clone
          #(.then (main-ref clone engine)
                  (fn [ref]
                    (.then (js/Promise.all
                            #js [(show-json clone ref "challenges/open_races.json")
                                 (show-json clone ref "community/research_issues.json")])
                           (fn [[races issues]]
                             {:clone clone :ref ref
                              ;; without the problems themselves, which are most of it
                              :races  (mapv (fn [r] (update r :cases (fn [cs] (mapv (fn [c] (dissoc c :spec_data)) cs))))
                                            (:races races))
                              :issues (:issues issues)}))))))

(defn- read-agents [clone]
  (cached clone
          #(.then (js/Promise.all
                   #js [(main-ref clone agents)
                        (.catch (git clone "config" "user.email") (constantly ""))])
                  (fn [[ref email]]
                    (let [email (not-empty (str/trim email))]
                      (.then (js/Promise.all
                              #js [(additions clone email ref)
                                   (additions clone email "--branches" "--not" ref)])
                             (fn [[merged branches]]
                               {:clone clone :merged merged :branches branches})))))))

(def ^:private max-entries 5000)

(defn- work-files
  "Files beside the clones, in the folder you added that they are in: solutions often start
  there. Looked up here, as the watcher may have reached its limit in the clones."
  [root]
  (loop [queue #queue [root] found [] seen 0]
    (if (or (empty? queue) (> seen max-entries))
      found
      (let [dir     (peek queue)
            entries (try (vec (fs/readdirSync dir #js {:withFileTypes true})) (catch :default _ []))]
        (if (and (not= dir root) (some #(= ".git" (.-name ^js %)) entries))
          (recur (pop queue) found seen)
          (let [at   #(path/join dir (.-name ^js %))
                dirs (filter #(and (.isDirectory ^js %) (not (files/ignored-names (.-name ^js %)))) entries)]
            (recur (into (pop queue) (map at) dirs)
                   (into found (comp (filter #(.isFile ^js %)) (map at)) entries)
                   (+ seen (count entries)))))))))

(defonce ^:private staged-cache (atom {})) ; path to [modified metadata]

(defn- staged
  "Solutions that are only files so far."
  [paths]
  (let [read (into {} (for [p paths
                            :when (= "metadata.json" (path/basename p))
                            :let [at  (try (.-mtimeMs (fs/statSync p)) (catch :default _ nil))
                                  old (@staged-cache p)]
                            :when at]
                        [p (if (= at (first old))
                             old
                             [at (try (metadata (fs/readFileSync p "utf8")) (catch :default _ nil))])]))]
    (reset! staged-cache read)
    ;; prepared more than once: the last time counts
    (->> (for [[p [at found]] read :when found]
           (assoc found :at (js/Math.round at) :dir (path/dirname p) :yours? true))
         (sort-by (comp - :at)))))

(defn case-in
  "The case that a title names, like O02-1 or ML111-v2-1."
  [title]
  (re-find #"\b(?!OPT-)[A-Z]+\d+-(?:v\d+-)?\d+\b" (str title)))

(defn- pulls
  "By solution, the pull requests GitHub told about that add one."
  []
  (into {}
        (for [{:keys [attrs edges]} (store/resources-from :github)
              :when (and (= agents (:github/repo attrs)) (:github/branch attrs))
              [rel to] edges
              :let [[_ race version submission]
                    (when (= "changes" rel)
                      (re-find #"/submissions/([^/]+)/v(\d+)/([^/]+)/candidate\.sbean$" to))]
              :when submission]
          [(solution-id race version submission)
           {:id (solution-id race version submission)
            :race race :version (js/parseInt version) :submission submission
            :case  (case-in (:github/title attrs))
            ;; by convention the name ends in it, and there is nothing else to go by yet
            :cost  (when-not (str/starts-with? race "OPT-") (some-> (re-find #"-(\d+)$" submission) second js/parseInt))
            :pr    (:github/number attrs) :state (:github/state attrs)
            :login (:github/author attrs) :at (:github/created attrs)
            :yours? (:github/yours? attrs)}])))

;; --- working out -------------------------------------------------------------

(defn solutions
  "Every solution once, with how far it got. What was merged says most about one, then
  what is on a branch, then what is only prepared."
  [{:keys [merged branches staged pulls me]}]
  (let [once (fn [found more] (reduce #(if (%1 (:id %2)) %1 (assoc %1 (:id %2) %2)) found more))
        own  (-> {}
                 (once (map #(assoc % :state "merged") merged))
                 (once (map #(assoc % :state "not merged") branches))
                 (once (map #(assoc % :state "staged") staged)))]
    (->> (merge-with (fn [ours pull]
                       (if (= "merged" (:state ours))
                         (assoc ours :login (:login pull) :pr (:pr pull) :yours? (or (:yours? ours) (:yours? pull)))
                         ;; its own metadata is a better source than the name
                         (merge ours (into {} (remove (comp nil? val)) (dissoc pull :at :cost :case)))))
                     own pulls)
         vals
         (map #(cond-> % (and (:yours? %) (not (:login %))) (assoc :login me))))))

(defn records
  "By case, the cheapest merged solution."
  [solutions]
  (->> solutions
       (filter #(and (= "merged" (:state %)) (:case %) (:cost %)))
       (group-by (juxt :case :version))
       (into {} (map (fn [[k found]] [k (first (sort-by (juxt :cost :at) found))])))))

;; --- snapshots ---------------------------------------------------------------

(defn- describe-race [clone {:keys [race_id spec_version title family checker_family work_unit cases lifecycle_state]}]
  (store/snapshot (race-id race_id spec_version) :race
                  (str race_id (when (< 1 spec_version) (str " v" spec_version)) " " title)
                  {:race/race race_id :race/version spec_version :race/family family
                   :race/checker checker_family :race/unit work_unit
                   :race/clone clone :race/contract (str "challenges/" race_id "/v" spec_version "/agent.txt")
                   :race/url (str site "races/" race_id "/")
                   :race/state (if (or (= "optimal" lifecycle_state)
                                       (and (seq cases) (every? #(= "optimal" (:lifecycle_state %)) cases)))
                                 "proven optimal" "open")}
                  [["in" (github/repo-id engine)]
                   ["defined in" (files/file-id (path/join clone "challenges" race_id (str "v" spec_version)))]]))

(defn- describe-case
  [clone {:keys [race_id spec_version work_unit]} issue record yours? work
   {:keys [case_id baseline_cost reference_cost lifecycle_state lower_bound headroom_status]}]
  (let [best (:cost record)]
    (store/snapshot (case-id case_id spec_version) :case
                    (str case_id (when (and (< 1 spec_version) (not (str/includes? case_id "-v"))) ; some say so
                                   (str " v" spec_version)))
                    {:race/race race_id :race/version spec_version :race/case case_id
                     :race/unit work_unit :race/clone clone
                     :race/contract (str "challenges/" race_id "/v" spec_version "/agent.txt")
                     :race/url (str site "races/" race_id "/?case=" case_id)
                     :race/state (if (= "optimal" lifecycle_state) "proven optimal" "open")
                     :race/headroom (when (not= "optimal" lifecycle_state)
                                      (some-> headroom_status str/lower-case (str/replace "_" " ")))
                     :race/baseline baseline_cost :race/reference reference_cost
                     :race/lower-bound lower_bound :race/record best
                     :race/holder (when record (or (:login record) (:author record)))
                     :race/yours? (when (:yours? record) true)
                     ;; you had one merged, and someone went below it
                     :race/beaten? (when (and yours? (not (:yours? record))) true)}
                    (concat [["in" (race-id race_id spec_version)]]
                            (when issue [["discussed in" (issue-id issue)]])
                            (when record [["record" (:id record)]])
                            (for [p work] ["worked on in" (files/file-id p)])))))

(defn- solution-dir [clone {:keys [dir race version submission]}]
  (or dir (path/join clone "submissions" race (str "v" version) submission)))

(defn- describe-solution
  [clone by-pr record {:keys [id race version submission cost parent sha at login author yours? pr state folder dir] c :case :as s}]
  (let [merged?  (= "merged" state)
        [_ n]    (re-find #"^E-.+-PR(\d+)$" (str parent))
        before   (when n (by-pr (js/parseInt n)))
        in-files (solution-dir clone s)]
    (store/snapshot id :solution submission
                    {:race/race race :race/version version :race/case c
                     :race/state state :race/cost cost :race/parent parent
                     :race/by (or login author) :race/yours? (when yours? true)
                     :race/at at :race/pr pr
                     :race/clone clone :race/sha sha :race/folder folder :race/dir dir
                     :race/url (when (and merged? pr c) (str site "entries/E-" race "-v" version "-PR" pr "/"))
                     :race/record? (when (= id (:id record)) true)
                     :race/superseded? (when (and merged? record (not= id (:id record))) true)
                     :race/overtaken? (when (and yours? (= "open" state) cost record (>= cost (:cost record))) true)}
                    (concat [["solves" (if c (case-id c version) (race-id race version))]
                             ["written in" (files/file-id (path/join in-files "candidate.sbean"))]
                             ["explained in" (files/file-id (path/join in-files "notes.md"))]]
                            (when before [["improves on" before]])
                            (when pr [["submitted as" (pr-id pr)]])
                            (when (and merged? sha) [["merged as" (str "commit:" clone "#" sha)]])
                            (when login [["written by" (person-id login)]])))))

(defn- describe-pull
  "One that is too long ago for the GitHub adapter."
  [{:keys [pr title login yours?]}]
  (store/snapshot (pr-id pr) :pull-request (str "#" pr " " title)
                  {:github/repo agents :github/number pr :github/title title :github/state "merged"
                   :github/author login :github/yours? (when yours? true)
                   :github/url (str "https://github.com/" agents "/pull/" pr)}
                  (cond-> [["in" (github/repo-id agents)]]
                    login (conj ["written by" (person-id login)]))))

(defn- describe-issue [{:keys [issue_number issue_node_id title status labels]}]
  (store/snapshot (issue-id issue_number) :issue (str "#" issue_number " " title)
                  {:github/repo agents :github/number issue_number :github/node issue_node_id
                   :github/title title :github/state status :github/labels (not-empty labels)
                   :github/url (str "https://github.com/" agents "/issues/" issue_number)}
                  [["in" (github/repo-id agents)]]))

(defn named-in
  "The cases and races that the name of a file mentions, like ML016-1.sbean or solve_ml052.py."
  [known p]
  (distinct (keep #(known (str/upper-case %)) (str/split (path/basename p) #"[^A-Za-z0-9-]+"))))

(defn describe
  "Everything about Race to Zero itself, and `:others`: what belongs to another adapter,
  for when that doesn't know of it."
  [{:keys [clone races issues] :as _engine} {agents-clone :clone :as found} work]
  (let [all      (solutions found)
        best     (records all)
        by-pr    (into {} (keep (fn [{:keys [pr id]}] (when pr [pr id]))) all)
        yours    (into #{} (comp (filter #(and (:yours? %) (= "merged" (:state %)))) (map (juxt :case :version))) all)
        issue    (into {} (map (juxt (juxt :case_id :spec_version) :issue_number)) issues)
        ;; a name says nothing about the version, so the newest
        known    (into {} (for [r (sort-by :spec_version races)
                                [name id] (cons [(:race_id r) (race-id (:race_id r) (:spec_version r))]
                                                (for [c (:cases r)] [(:case_id c) (case-id (:case_id c) (:spec_version r))]))]
                            [(str/upper-case name) id]))
        work-on  (reduce (fn [m p] (reduce #(update %1 %2 (fnil conj []) p) m (named-in known p))) {} work)
        described (into #{} (map (juxt :race_id :spec_version)) races)
        race-snapshots
        (for [r races :let [s (describe-race clone r)]]
          (update s :edges into (for [p (work-on (:resource/id s))] ["worked on in" (files/file-id p)])))]
    {:ours   (concat
              race-snapshots
              (for [r races, c (:cases r) :let [k [(:case_id c) (:spec_version r)]]]
                (describe-case clone r (issue k) (best k) (yours k)
                               (work-on (case-id (:case_id c) (:spec_version r))) c))
              ;; races to improve the search itself are not among the others
              (for [[race version] (distinct (map (juxt :race :version) all)) :when (not (described [race version]))]
                (store/snapshot (race-id race version) :race race
                                {:race/race race :race/version version}
                                [["in" (github/repo-id engine)]]))
              (map #(describe-solution agents-clone by-pr (best [(:case %) (:version %)]) %) all))
     :others (concat (map describe-issue issues)
                     (map describe-pull (filter :title (filter #(and (:pr %) (= "merged" (:state %))) all)))
                     (for [login (distinct (keep :login all))]
                       (store/snapshot (person-id login) :person login {} [])))
     ;; what you made is worth seeing even where the watcher stopped
     :files  (concat (mapcat val work-on)
                     (for [s all :when (:yours? s), f ["candidate.sbean" "notes.md"]]
                       (path/join (solution-dir agents-clone s) f)))}))

;; --- polling -----------------------------------------------------------------

(defn- unclaimed
  "Without what another adapter reports, or both would keep taking it from each other."
  [snapshots]
  (filter #(contains? #{nil :race} (:source (store/resource (:resource/id %)))) snapshots))

(defn- once-each [snapshots] (vals (into {} (map (juxt :resource/id identity)) snapshots)))

(defn poll! []
  (let [clones  (github/clones)
        engine  (first (clones engine))
        agents  (first (clones agents))]
    (if-not (and engine agents)
      (js/Promise.resolve (store/reconcile! :race []))
      (.then (js/Promise.all #js [(read-engine engine) (read-agents agents)])
             (fn [[races found]]
               (let [root (files/root-of agents)
                     work (when (and root (not= root agents)) (work-files root))
                     {:keys [ours others files]}
                     (describe races (assoc found :staged (staged work) :pulls (pulls) :me (forker agents)) work)]
                 (store/reconcile! :race (once-each (concat ours
                                                            (unclaimed others)
                                                            (unclaimed (mapcat files/lineage (distinct files))))))))))))

;; --- one resource ------------------------------------------------------------

(defn url
  "Where it is on the site. Checked, because the system opens whatever it is given."
  [{:keys [attrs]}]
  (let [u (:race/url attrs)]
    (if (and u (str/starts-with? u site)) u (throw (js/Error. "It has no page on racetozero.dev")))))

(defn- optional [promise] (.catch promise (constantly nil)))

(defn inspect
  "The contract of a race, or a solution with its notes."
  [{:keys [attrs] :resource/keys [kind]}]
  (let [{:race/keys [clone contract sha folder dir]} attrs
        in-solution (fn [f]
                      (cond
                        sha (optional (git clone "show" (str sha ":" folder "/" f)))
                        dir (js/Promise.resolve (try (fs/readFileSync (path/join dir f) "utf8")
                                                     (catch :default _ nil)))))]
    (cond
      (= :solution kind)
      (.then (js/Promise.all #js [(in-solution "notes.md") (in-solution "candidate.sbean")])
             (fn [texts] (str/join "\n\n" (remove str/blank? texts))))

      contract
      (.then (main-ref clone engine) #(git clone "show" (str % ":" contract))))))
