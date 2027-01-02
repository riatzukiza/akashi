(ns akashi.main.race
  "Race to Zero (racetozero.dev): its races, their cases, and the solutions to those.
  Read from local clones of its repositories, which are recognised by their remotes, as
  of when they were last fetched. Nothing is asked of the site, and nothing is changed."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.classes :as classes]
            [akashi.main.attempts :as attempts]
            [akashi.main.files :as files]
            [akashi.main.git :refer [git]]
            [akashi.main.github :as github]
            [akashi.main.plans :as plans]
            [akashi.main.shapes :as shapes]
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
(defn- commit-id [clone sha] (str "commit:" clone "#" sha))
(defn- branch-id [clone branch] (str "branch:" clone "#" branch))

;; --- reading -----------------------------------------------------------------

(defn login-of
  "GitHub's private addresses contain the login. Other addresses don't tell."
  [email]
  (second (re-find #"^(?:\d+\+)?([^@+]+)@users\.noreply\.github\.com$" email)))

(defn- metadata
  "What a solution's metadata.json says, or nil if that is not what it is."
  [text]
  (let [{:keys [schema_version race_id spec_version submission_id case_id claimed_cost parent_id authorship_mode]}
        (try (github/parse text) (catch :default _ nil))]
    (when (and (= "rtz-submission-metadata-v1" schema_version) race_id spec_version submission_id)
      {:id (solution-id race_id spec_version submission_id)
       :race race_id :version spec_version :submission submission_id
       :case case_id :cost claimed_cost :parent parent_id :authorship authorship_mode})))

(def ^:private log-format "--format=%x1e%H%x00%ct%x00%ae%x00%an%x00%s%x00%S%x00")

(def ^:private parts "Of a solution, in its folder." ["metadata.json" "candidate.sbean" "notes.md"])

(defn- written
  "What is told of a solution by the texts of its plan and notes."
  [submission title {bean "candidate.sbean" notes "notes.md"}]
  {:plan        (plans/plan bean)
   :fingerprint (plans/fingerprint bean)
   :methods     (classes/methods-in submission notes)
   :agent       (classes/agent-in title notes)})

(defn- files-in
  "{path {:text :new?}} of a patch that shows all of each file."
  [patch]
  (into {} (for [file (rest (str/split patch #"(?m)^diff --git "))
                 :let [[about text] (split-with #(not (str/starts-with? % "@@")) (str/split-lines file))
                       p (some #(second (re-find #"^\+\+\+ b/(.+)$" %)) about)]
                 :when p]
             [p {:new? (boolean (some #(str/starts-with? % "new file mode") about))
                 :text (str/join "\n" (keep #(when (re-find #"^[+ ]" %) (subs % 1)) text))}])))

(defn parse-log
  "`git log -p` in `log-format`, of commits that add or change solutions. Newest first. One
  solution for each commit that added it, with its files as they were changed last."
  [text my-email]
  (let [commits (vec (for [record (rest (str/split text #"\u001e"))]
                       (update (str/split record #"\u0000" 7) 6 files-in)))
        newest  (reduce (fn [m [p {:keys [text]}]] (if (contains? m p) m (assoc m p text)))
                        {} (mapcat peek commits))]
    (for [[sha at email author subject source files] commits
          [p {:keys [new? text]}] files
          :when (and new? (= "metadata.json" (path/basename p)))
          :let [found (or (metadata (newest p)) (metadata text)) folder (path/dirname p)
                texts (into {} (for [part parts :let [text (newest (str folder "/" part))] :when text] [part text]))
                title (str/replace subject #" \(#\d+\)$" "")]
          :when found]
      (assoc (merge found (written (:submission found) title texts))
             :sha sha :at (* 1000 (js/parseInt at 10))
             :folder folder :parts (vec (keys texts))
             ;; the first that leads there, if several do. The main one was asked for by its full name
             :branch (when-not (str/starts-with? source "refs/") source)
             :login (login-of email) :author author
             :yours? (= my-email email)
             :title title
             ;; how GitHub ends the subject of a squashed pull request
             :pr (some-> (re-find #"\(#(\d+)\)$" subject) second js/parseInt)))))

(defn- additions [clone my-email & which]
  (-> (apply git clone "log" "-p" "--no-color" "--no-ext-diff" "--no-textconv" "--no-renames"
             "--src-prefix=a/" "--dst-prefix=b/" "--no-relative"
             ;; all of a file that was changed, not only the lines that were
             "--diff-filter=AM" "--unified=1000000" log-format (concat which ["--"] (map #(str "submissions/*/" %) parts)))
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

(defn- with-shapes
  "The shapes of the problems instead of the problems themselves, which are most of it. What
  the file calls a shape is only some of the sizes."
  [classify race]
  (update race :cases (fn [cases]
                        (mapv #(merge (dissoc % :spec_data :shape)
                                      {:size (count (js/JSON.stringify (clj->js (:spec_data %))))}
                                      (shapes/shape classify (:spec_data %)))
                              cases))))

(defn- all-with-shapes
  "One race at a time, because all windows wait while this works."
  [races]
  (let [classify (shapes/classifier)]
    (reduce (fn [done race]
              (.then done (fn [found]
                            (js/Promise. (fn [resolve reject]
                                           (js/setImmediate #(try (resolve (conj found (with-shapes classify race)))
                                                                  (catch :default e (reject e)))))))))
            (js/Promise.resolve [])
            races)))

(defn- read-engine [clone]
  (cached clone
          #(.then (main-ref clone engine)
                  (fn [ref]
                    (.then (js/Promise.all
                            #js [(show-json clone ref "challenges/open_races.json")
                                 (show-json clone ref "community/research_issues.json")
                                 ;; came later than the races
                                 (.catch (show-json clone ref "challenges/equivalence_registry.json") (constantly nil))])
                           (fn [[races issues alike]]
                             (.then (all-with-shapes (:races races))
                                    (fn [races]
                                      {:clone clone :ref ref :races races
                                       :issues (:issues issues)
                                       :alike  (:equivalence_groups alike)}))))))))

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

(defonce ^:private staged-cache (atom {})) ; path to [when each part was modified, metadata and plan]

(defn- modified [p] (try (.-mtimeMs (fs/statSync p)) (catch :default _ nil)))
(defn- text-in [p] (try (fs/readFileSync p "utf8") (catch :default _ nil)))

(defn- staged
  "Solutions that are only files so far."
  [paths]
  (let [read (into {} (for [p paths
                            :when (= "metadata.json" (path/basename p))
                            :let [at   (mapv #(modified (path/join (path/dirname p) %)) parts) ; the metadata first
                                  old  (@staged-cache p)]
                            :when (first at)]
                        [p (if (= at (first old))
                             old
                             [at (when-let [{:keys [submission] :as found} (metadata (text-in p))]
                                   (let [texts (into {} (for [part parts :let [text (text-in (path/join (path/dirname p) part))] :when text] [part text]))]
                                     (assoc (merge found (written submission nil texts)) :parts (vec (keys texts)))))])]))]
    (reset! staged-cache read)
    ;; prepared more than once: the last time counts
    (->> (for [[p [[at] found]] read :when found]
           (assoc found :at (js/Math.round at) :dir (path/dirname p) :yours? true))
         (sort-by (comp - :at)))))

(defonce ^:private drafts-cache (atom {})) ; path to [when modified, fingerprint and case]

(defn- drafts
  "The plans among `paths`: what they are the text of, and which case they say it is for."
  [paths]
  (let [read (into {} (for [p paths :when (str/ends-with? p ".sbean")
                            :let [at (modified p) old (@drafts-cache p)] :when at]
                        [p (if (= at (first old))
                             old
                             [at (let [text (text-in p)]
                                   {:path p :fingerprint (plans/fingerprint text)
                                    :case (second (re-find #"(?m)^#@case (\S+)" (str text)))})])]))]
    (reset! drafts-cache read)
    (filter :fingerprint (map second (vals read)))))

(defn drafted
  "By solution, the files that its plan was in before. The same plan may be sent in for several
  cases; then a draft belongs to the one that it says it is for, or else to the first."
  [solutions drafts]
  (let [by-plan (group-by :fingerprint (sort-by (juxt :at :id) (filter :fingerprint solutions)))]
    (reduce (fn [m {:keys [path fingerprint] c :case}]
              (let [all (by-plan fingerprint)]
                (if-let [s (or (first (filter #(= c (:case %)) all)) (first all))]
                  (update m (:id s) (fnil conj []) path)
                  m)))
            {} drafts)))

(defonce ^:private attempts-cache (atom {})) ; path to [when modified, runs]

(defn- attempted
  "By [case version], every run of a search that somebody kept a note of."
  [paths]
  (let [read (into {} (for [p paths :when (attempts/file? p)
                            :let [at (modified p) old (@attempts-cache p)] :when at]
                        [p (if (= at (first old)) old [at (vec (attempts/runs (text-in p)))])]))]
    (reset! attempts-cache read)
    (group-by (juxt :case :version) (mapcat (comp second val) read))))

(defn case-in
  "The case that a title names, like O02-1 or ML111-v2-1."
  [title]
  (re-find #"\b(?!OPT-)[A-Z]+\d+-(?:v\d+-)?\d+\b" (str title)))

(defn- read-pulls
  "By solution, the pull requests GitHub told about that add one. Not those that were turned
  down or taken back: they claim nothing any more."
  []
  (into {}
        (for [{:keys [attrs edges]} (store/resources-from :github [:pull-request])
              :when (and (= agents (:github/repo attrs)) (:github/branch attrs) (not= "closed" (:github/state attrs)))
              [rel to] edges
              :let [[_ race version submission]
                    (when (= "changes" rel)
                      (re-find #"/submissions/([^/]+)/v(\d+)/([^/]+)/candidate\.sbean$" to))]
              :when submission]
          [(solution-id race version submission)
           {:id (solution-id race version submission)
            :race race :version (js/parseInt version) :submission submission
            :case  (case-in (:github/title attrs))
            ;; by convention the name ends in it, and there is nothing else to go by yet. That will do
            ;; for a claim, but not for a record: the cost of what was merged is known once it is fetched
            :cost  (when-not (or (= "merged" (:github/state attrs)) (str/starts-with? race "OPT-")) (some-> (re-find #"-(\d+)$" submission) second js/parseInt))
            :pr    (:github/number attrs) :state (:github/state attrs)
            :login (:github/author attrs) :at (:github/created attrs)
            :yours? (:github/yours? attrs)}])))

(defonce ^:private pulls-seen (atom nil)) ; [version pulls]

(defn- pulls
  "Reading thousands of them takes half a second, so only when GitHub told something new."
  []
  (let [version (store/version :github)]
    (second (swap! pulls-seen #(if (= version (first %)) % [version (read-pulls)])))))

;; --- working out -------------------------------------------------------------

(defn solutions
  "Every solution once, with how far it got. What was merged says most about one, then
  what is on a branch, then what is only prepared."
  [{:keys [merged branches staged pulls me]}]
  (let [;; it stays there when it was merged as another commit
        branch (into {} (for [{:keys [id branch]} (reverse branches) :when branch] [id branch]))
        once (fn [found more] (reduce #(if (%1 (:id %2)) %1 (assoc %1 (:id %2) %2)) found more))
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
         (map #(cond-> (assoc % :branch (branch (:id %))) (and (:yours? %) (not (:login %))) (assoc :login me))))))

(defn records
  "By case, the cheapest merged solution."
  [solutions]
  (->> solutions
       (filter #(and (= "merged" (:state %)) (:case %) (:cost %)))
       (group-by (juxt :case :version))
       (into {} (map (fn [[k found]] [k (first (sort-by (juxt :cost :at :id) found))])))))

(defn took
  "By id of each solution that was merged, the one that it took the record from, or :first."
  [solutions]
  (first (reduce (fn [[found best] {:keys [id cost version] c :case :as s}]
                   (let [k [c version] before (best k)]
                     (if (and before (<= (:cost before) cost))
                       [found best]
                       [(assoc found id (or before :first)) (assoc best k s)])))
                 [{} {}]
                 (->> solutions
                      (filter #(and (= "merged" (:state %)) (:case %) (:cost %)))
                      (sort-by (juxt :at :id))))))

(defn alike-cases
  "By [case version], links to the first case that is the same problem, or the same but for
  its limits or prices, as the engine's own audit found. To one each, not all to all."
  [groups]
  (reduce (fn [m [from link]] (update m from (fnil conj []) link))
          {}
          (for [{:keys [members identical_constraint_subgroups]} groups
                :let [version (into {} (map (juxt :case_id :spec_version)) members)
                      id      #(case-id % (version %))
                      ids     (map :case_id members)
                      firsts  (into {} (for [same identical_constraint_subgroups, c same] [c (first same)]))]
                c     ids
                :let [same (firsts c c) top (firsts (first ids) (first ids))
                      link (cond (not= c same) ["same problem as" (id same)]
                                 (not= c top)  ["variant of" (id top)])]
                :when link]
            [[c (version c)] link])))

(defn same-shapes
  "What alike-cases gives, and a link from each other case to the first that is the same but for
  which side is the output, or that has its shape. One that is linked to it already, also by way
  of others, isn't linked again."
  [races alike]
  (let [linked? (fn [m a b]
                  (let [next (reduce (fn [n [a b]] (-> n (update a (fnil conj #{}) b) (update b (fnil conj #{}) a))) {}
                                     (for [[from links] m, [_ to] links] [(apply case-id from) to]))]
                    (loop [seen #{a} todo [a]]
                      (cond (seen b) true
                            (empty? todo) false
                            :else (let [more (remove seen (next (peek todo)))] (recur (into seen more) (into (pop todo) more)))))))
        cases   (sort-by (juxt :case_id :version) (for [r races, c (:cases r)] (assoc c :version (:spec_version r))))]
    (reduce (fn [m [rel k]]
              (reduce (fn [m [top & others]]
                        (let [top (case-id (:case_id top) (:version top))]
                          (reduce (fn [m {:keys [case_id version]}]
                                    (if (linked? m (case-id case_id version) top)
                                      m
                                      (update m [case_id version] (fnil conj []) [rel top])))
                                  m others)))
                      m
                      (vals (group-by k (filter k cases)))))
            alike
            [["same tensor as" :turned] ["same shape as" :shape]])))

(defn chances
  "By [case version], how likely a record is to fall soon. \"good\" if nobody beat the reference yet,
  though most cases of its checker were beaten; \"fair\" if nobody did in one where that is rare,
  or if it is large for its checker; \"slight\" for the rest, and \"hardly\"
  if its record is one of those that hold, by `settled?`. Of all that the history of the races
  was asked, only these said what would fall next. How busy a case was, and whether one like it
  had just improved, did not. What is known of a problem outside of the races says more than any of that."
  [races records settled?]
  (let [cases   (for [r races, c (:cases r) :when (and (:size c) (not= "optimal" (:lifecycle_state c)))]
                  (let [k [(:case_id c) (:spec_version r)]]
                    (assoc c :k k :checker (:checker_family r) :record (records k))))
        kinds   (update-vals (group-by :checker cases)
                             (fn [found] {:middle (nth (sort (map :size found)) (quot (count found) 2))
                                          :beaten (/ (count (filter :record found)) (count found))}))]
    (into {} (for [{:keys [k checker record size known reference_cost]} cases
                   :let [{:keys [middle beaten]} (kinds checker)]]
               [k (cond known                (if (< known (or (:cost record) reference_cost)) "good" "slight")
                        (and (not record) (<= 0.5 beaten)) "good"
                        (and record (settled? record))     "hardly"
                        (or (not record) (> size middle))  "fair"
                        :else                "slight")]))))

(defn- before-id
  "The solution that one says it improves on, if it is known."
  [by-pr {:keys [parent]}]
  (when-let [[_ n] (re-find #"^E-.+-PR(\d+)$" (str parent))] (by-pr (js/parseInt n))))

(defn- percent [share] (js/Math.floor (* 100 share)))

;; --- who is at it --------------------------------------------------------------

(def ^:private ten-minutes 600000)

(defn worked
  "When a case was last worked on and where, by the files that are named after it, each with when
  it was modified, and by when a search of it was noted last. To the ten minutes, as a search
  writes all the time. It is busy if that was in the last half hour: several agents may be at
  work, and none can see what the others do."
  [now files tried-at]
  (let [[file at] (when (seq files) (apply max-key second files))
        last-at   (max (or at 0) (or tried-at 0))]
    (cond-> {}
      at (assoc :race/worked-at (* ten-minutes (js/Math.floor (/ at ten-minutes)))
                :race/worked-in (str/join "/" (take-last 2 (str/split (path/dirname file) #"/"))))
      (< (- now last-at) (* 3 ten-minutes)) (assoc :race/busy? true))))

;; --- snapshots ---------------------------------------------------------------

(defn- category [sort class & [whole]]
  (store/snapshot (classes/id sort class) :category class
                  {:category/sort ({:kind "kind of problem" :topic "what problems are about" :method "how solutions were found"} sort)}
                  (when whole [["one of" whole]])))

(defn- categories
  "Every class that something here is of."
  [races solutions]
  (let [kinds  (distinct (keep (comp classes/kind :checker_family) races))]
    (concat (for [group (distinct (keep classes/groups kinds))] (category :kind group))
            (for [kind kinds] (category :kind kind (some->> (classes/groups kind) (classes/id :kind))))
            (for [topic (distinct (keep (comp classes/topic :family) races))] (category :topic topic))
            (for [method (distinct (mapcat :methods solutions))] (category :method method)))))

(defn- describe-race
  [clone {:keys [race_id spec_version title family checker_family work_unit cases lifecycle_state contract_classification source]}]
  (store/snapshot (race-id race_id spec_version) :race
                  (str race_id (when (< 1 spec_version) (str " v" spec_version)) " " title)
                  {:race/race race_id :race/version spec_version :race/family family
                   :race/kind (classes/kind checker_family) :race/topic (classes/topic family)
                   :race/scope (classes/scope contract_classification) :race/origin (classes/origin source)
                   :race/checker checker_family :race/unit work_unit
                   :race/clone clone :race/contract (str "challenges/" race_id "/v" spec_version "/agent.txt")
                   :race/url (str site "races/" race_id "/")
                   :race/state (if (or (= "optimal" lifecycle_state)
                                       (and (seq cases) (every? #(= "optimal" (:lifecycle_state %)) cases)))
                                 "proven optimal" "open")}
                  (cond-> [["in" (github/repo-id engine)]
                           ["defined in" (files/file-id (path/join clone "challenges" race_id (str "v" spec_version)))]]
                    checker_family (conj ["is a" (classes/id :kind (classes/kind checker_family))])
                    family         (conj ["is about" (classes/id :topic (classes/topic family))]))))

(defn- describe-case
  [clone {:keys [race_id spec_version work_unit checker_family family]} issue record yours? work alike chance runs
   {:keys [structure terms known case_id baseline_cost reference_cost lifecycle_state lower_bound headroom_status]}]
  (let [best (:cost record)
        tried (attempts/summary (or best reference_cost baseline_cost) runs)]
    (store/snapshot (case-id case_id spec_version) :case
                    (str case_id (when (and (< 1 spec_version) (not (str/includes? case_id "-v"))) ; some say so
                                   (str " v" spec_version)))
                    (merge
                     {:race/race race_id :race/version spec_version :race/case case_id
                     :race/unit work_unit :race/clone clone :race/checker checker_family
                     :race/kind (classes/kind checker_family) :race/topic (classes/topic family) :race/structure structure :race/terms terms :race/known known
                     :race/contract (str "challenges/" race_id "/v" spec_version "/agent.txt")
                     :race/url (str site "races/" race_id "/?case=" case_id)
                     :race/state (if (= "optimal" lifecycle_state) "proven optimal" "open")
                     :race/headroom (when (not= "optimal" lifecycle_state)
                                      (some-> headroom_status str/lower-case (str/replace "_" " ")))
                     :race/baseline baseline_cost :race/reference reference_cost
                     :race/lower-bound lower_bound :race/record best
                     :race/holder (when record (or (:login record) (:author record)))
                     :race/yours? (when (:yours? record) true)
                     :race/chance chance
                     ;; you had one merged, and someone went below it
                     :race/beaten? (when (and yours? (not (:yours? record))) true)}
                     tried
                     (worked (js/Date.now) (for [p work :let [at (modified p)] :when at] [p at]) (:race/tried-at tried)))
                    (concat [["in" (race-id race_id spec_version)]]
                            (when issue [["discussed in" (issue-id issue)]])
                            (when record [["record" (:id record)]])
                            alike
                            (for [p work] ["worked on in" (files/file-id p)])))))

(defn- solution-dir [clone {:keys [dir race version submission]}]
  (or dir (path/join clone "submissions" race (str "v" version) submission)))

(defn- file-ids
  "Of its parts, where they are now. All have a plan, though GitHub doesn't tell of the other parts."
  [clone {:keys [parts] :as s}]
  (into {} (for [part (conj (set parts) "candidate.sbean")]
             [part (files/file-id (path/join (solution-dir clone s) part))])))

(defn- describe-solution
  "`before` is the solution that it took the record from, or would, and `from` the cost of that,
  or of the reference if it is the first."
  [clone {:keys [previous before from drafts kind] {:keys [same resembles kept]} :related} name-of record
   {:keys [id race version submission cost parent sha at login author yours? pr state folder dir branch methods agent authorship] c :case :as s}]
  (let [merged? (= "merged" state)
        parts   (file-ids clone s)
        less    (when (and cost from (< cost from)) (/ (- from cost) from))]
    (store/snapshot id :solution submission
                    {:race/race race :race/version version :race/case c
                     :race/state state :race/cost cost :race/parent parent
                     :race/by (or login author) :race/yours? (when yours? true)
                     :race/at at :race/pr pr
                     :race/kind kind :race/methods methods :race/agent agent :race/authorship (classes/authorship authorship)
                     :race/step (when less (classes/step {:before? before :kept (plans/kept (:plan s) (:plan before)) :same? same}))
                     :race/lowered (when less (/ (js/Math.round (* 1000 less)) 10))
                     :race/clone clone :race/sha sha :race/folder folder :race/dir dir
                     :race/url (when (and merged? pr c) (str site "entries/E-" race "-v" version "-PR" pr "/"))
                     :race/record? (when (= id (:id record)) true)
                     :race/superseded? (when (and merged? record (not= id (:id record))) true)
                     :race/kept (when kept (percent kept))
                     :race/resembles (not-empty (mapv (fn [[id share]] (str (percent share) "% like " (name-of id))) resembles))
                     :race/overtaken? (when (and yours? (= "open" state) cost record (>= cost (:cost record))) true)}
                    (concat [["solves" (if c (case-id c version) (race-id race version))]
                             ["written in" (parts "candidate.sbean")]]
                            (when-let [f (parts "notes.md")] [["explained in" f]])
                            (when-let [f (parts "metadata.json")] [["described by" f]])
                            (for [p drafts] ["drafted in" (files/file-id p)])
                            (for [m methods] ["found by" (classes/id :method m)])
                            (when branch [["on branch" (branch-id clone branch)]])
                            (when previous [["improves on" previous]])
                            (when (and merged? before (not= previous (:id before))) [["took the record from" (:id before)]])
                            (when same [["same plan as" same]])
                            (for [[id] resembles] ["resembles" id])
                            (when pr [["submitted as" (pr-id pr)]])
                            (when sha [[(if merged? "merged as" "committed as") (commit-id clone sha)]])
                            (when login [["written by" (person-id login)]])))))

(defn- describe-pull
  "One that is too long ago for the GitHub adapter."
  [clone {:keys [pr title login yours? sha branch] :as s}]
  (store/snapshot (pr-id pr) :pull-request (str "#" pr " " title)
                  {:github/repo agents :github/number pr :github/title title :github/state "merged"
                   :github/author login :github/yours? (when yours? true)
                   :github/url (str "https://github.com/" agents "/pull/" pr)}
                  (cond-> (into [["in" (github/repo-id agents)]] (map #(vector "changes" %)) (vals (file-ids clone s)))
                    sha    (conj ["merged as" (commit-id clone sha)])
                    branch (conj ["comes from" (branch-id clone branch)])
                    login  (conj ["written by" (person-id login)]))))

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

(defonce ^:private related (atom nil)) ; what was compared last, and what came of it

(defn- relate
  "Comparing all plans takes longest, and most of the time there is no new one."
  [solutions]
  (let [compared (mapv (juxt :id :at :case :version :before :plan) solutions)]
    (when (not= compared (first @related)) (reset! related [compared (plans/relate solutions)]))
    (second @related)))

(defn describe
  "Everything about Race to Zero itself, and `:others`: what belongs to another adapter,
  for when that doesn't know of it."
  [{:keys [clone races issues alike] :as _engine} {agents-clone :clone tried :tried drafts :drafts :as found} work]
  (let [all      (solutions found)
        best     (records all)
        by-pr    (into {} (keep (fn [{:keys [pr id]}] (when pr [pr id]))) all)
        related  (relate (map #(assoc % :before (before-id by-pr %)) all))
        name-of  (into {} (map (juxt :id :submission)) all)
        links    (same-shapes races (alike-cases alike))
        chance   (chances races best #(classes/settled? (assoc % :same? (:same (related (:id %))))))
        yours    (into #{} (comp (filter #(and (:yours? %) (= "merged" (:state %)))) (map (juxt :case :version))) all)
        issue    (into {} (map (juxt (juxt :case_id :spec_version) :issue_number)) issues)
        ;; a name says nothing about the version, so the newest
        known    (into {} (for [r (sort-by :spec_version races)
                                [name id] (cons [(:race_id r) (race-id (:race_id r) (:spec_version r))]
                                                (for [c (:cases r)] [(:case_id c) (case-id (:case_id c) (:spec_version r))]))]
                            [(str/upper-case name) id]))
        race-of  (into {} (map (juxt (juxt :race_id :spec_version) identity)) races)
        first-at (into {} (for [r races, c (:cases r)] [[(:case_id c) (:spec_version r)] (or (:reference_cost c) (:baseline_cost c))]))
        rival    (took all)
        drafts   (drafted all drafts)
        more     (fn [{:keys [id state race version] c :case :as s}]
                   (let [k      [c version]
                         before (if (= "merged" state) (rival id) (or (best k) :first))]
                     {:previous (before-id by-pr s) :related (related id) :drafts (drafts id)
                      :kind   (classes/kind (:checker_family (race-of [race version])))
                      :before (when (map? before) before)
                      :from   (when before (:cost before (first-at k)))}))
        work-on  (reduce (fn [m p] (reduce #(update %1 %2 (fnil conj []) p) m (named-in known p))) {} work)
        described (into #{} (map (juxt :race_id :spec_version)) races)
        race-snapshots
        (for [r races :let [s (describe-race clone r)]]
          (update s :edges into (for [p (work-on (:resource/id s))] ["worked on in" (files/file-id p)])))]
    {:ours   (concat
              race-snapshots
              (for [r races, c (:cases r) :let [k [(:case_id c) (:spec_version r)]]]
                (describe-case clone r (issue k) (best k) (yours k)
                               (work-on (case-id (:case_id c) (:spec_version r))) (links k) (chance k) (get tried k) c))
              ;; races to improve the search itself are not among the others
              (for [[race version] (distinct (map (juxt :race :version) all)) :when (not (described [race version]))]
                (store/snapshot (race-id race version) :race race
                                {:race/race race :race/version version}
                                [["in" (github/repo-id engine)]]))
              (map #(describe-solution agents-clone (more %) name-of (best [(:case %) (:version %)]) %) all)
              (categories races all))
     :others (concat (map describe-issue issues)
                     (map #(describe-pull agents-clone %) (filter :title (filter #(and (:pr %) (= "merged" (:state %))) all)))
                     (for [login (distinct (keep :login all))]
                       (store/snapshot (person-id login) :person login {} [])))
     ;; worth seeing even where the watcher stopped
     :files  (concat (mapcat val work-on)
                     (mapcat val drafts)
                     (for [s all, part (or (:parts s) ["candidate.sbean"])]
                       (path/join (solution-dir agents-clone s) part)))}))

;; --- polling -----------------------------------------------------------------

(defn- breathe "All windows wait while this works." [x]
  (js/Promise. (fn [resolve] (js/setImmediate #(resolve x)))))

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
                     (describe races (assoc found :staged (staged work) :tried (attempted work) :drafts (drafts work) :pulls (pulls) :me (forker agents)) work)]
                 (-> (breathe (vec ours))
                     (.then (fn [ours] (breathe (into ours (store/unclaimed :race others)))))
                     (.then (fn [known] (breathe (into known (store/unclaimed :race (mapcat files/lineage (distinct files)))))))
                     (.then (fn [all] (store/reconcile! :race (once-each all)))))))))))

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
