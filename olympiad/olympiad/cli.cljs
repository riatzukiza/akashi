(ns olympiad.cli
  "The command line, much like that of a test runner."
  (:require ["node:fs" :as fs]
            ["node:path" :as path]
            [cljs.reader :as reader]
            [clojure.string :as str]
            [olympiad.coverage :as coverage]
            [olympiad.interpret :as interpret]
            [olympiad.judge]
            [olympiad.plan :as plan]
            [olympiad.registry :as registry]
            [olympiad.report :as report]
            [olympiad.runner :as runner]
            [olympiad.source :as source]
            [olympiad.worker :as worker]))

(defn- bad [& why] (throw (ex-info (str/join why) {:usage? true})))
(defn- positive [s] (let [n (js/Number s)] (if (and (seq s) (js/isFinite n) (pos? n)) n (bad s " is not a number above zero"))))
(defn- whole [s] (let [n (positive s)] (if (js/Number.isInteger n) n (bad s " is not a whole number"))))
(defn- keywords [s] (map #(keyword (str/replace % #"^:" "")) (str/split s #",")))
(defn- level [s] (let [ks (keywords s)] (doseq [k ks] (when-not (some #{k} plan/levels) (bad "There is no level " (name k) ", only " (str/join ", " (map name plan/levels))))) ks))

(def ^:private flags
  "{name [key kind what-it-is-called help]}: of :many each adds to those before, :one takes a value,
  :maybe one after = if any, and :on none. In the order of the help."
  (array-map
   "level"        [:levels :many level "LEVEL" "unit, integration or e2e; several with commas"]
   "suite"        [:suites :many #(str/split % #",") "NAME" "trials of namespaces with this in their name; * stands for anything"]
   "tag"          [:tags :many keywords "TAG" "trials with one of these tags"]
   "not-tag"      [:not-tags :many keywords "TAG" "none with any of these"]
   "not"          [:not-like :many vector "NAME" "none with a name like this"]
   "last-failed"  [:last-failed :on nil nil "those that were outside their bounds the last time"]
   "plan"         [:plan :one identity "FILE" "the trials in this EDN file instead of those in the code"]
   "export"       [:export :one identity "FILE" "write the chosen trials and options as a plan, and run nothing; - to show it"]
   "list"         [:list :on nil nil "only say which trials those are"]
   "explain"      [:explain :on nil nil "say what they would do, without doing it"]
   "actions"      [:actions :on nil nil "say what actions a plan can name"]
   "fail-fast"    [:fail-fast :on nil nil "stop at the first that is outside its bounds"]
   "retry"        [:retry :one whole "N" "try one that is outside up to N times more"]
   "shuffle"      [:shuffle :maybe whole "SEED" "in another order, the same one for the same seed"]
   "timeout"      [:timeout :one whole "MS" "for each trial, instead of its own"]
   "passes"       [:passes :one whole "N" "measure N times what is measured more than once"]
   "jobs"         [:jobs :one whole "N" "do N at a time; they get in each other's way, so not for times"]
   "slack"        [:slack :one positive "X" "let times be X times over their limits, where others use the computer"]
   "speed"        [:speed :one positive "X" "how many times as fast as the reference this computer is, instead of finding out"]
   "compare"      [:compare :maybe identity "FILE" "fail what takes longer than in the baseline"]
   "save-baseline" [:save-baseline :maybe identity "FILE" "keep what was measured to compare with"]
   "tolerance"    [:tolerance :one positive "X" "how much longer is too long for --compare; 0.25, a quarter, if not given"]
   "profile"      [:profile :maybe identity "DIR" "show where the time goes, and write files that a browser can open; judges nothing"]
   "coverage"     [:coverage :on nil nil "show which functions are measured at all; judges nothing else"]
   "min-coverage" [:min-coverage :one positive "N" "with --coverage, fail if fewer than N % of them are"]
   "edn"          [:edn :one identity "FILE" "write the results as EDN"]
   "json"         [:json :one identity "FILE" "write them as JSON"]
   "junit"        [:junit :one identity "FILE" "write them as XML for continuous integration"]
   "verbose"      [:verbose :on nil nil "say all that was measured"]
   "help"         [:help :on nil nil "say this"]))

(def ^:private kept "The options that a plan can have." #{:retry :passes :slack :tolerance :timeout :fail-fast :jobs})

(defn parse
  "{option value} of arguments, with :like for those that are no option."
  [args]
  (loop [[arg & more] args options {}]
    (cond
      (nil? arg) options
      (not (str/starts-with? arg "-")) (recur more (update options :like (fnil conj []) arg))
      :else
      (let [[_ flag value] (re-matches #"--?([^=]+)(?:=([\s\S]*))?" arg)
            flag (get {"h" "help" "v" "verbose" "l" "list"} flag flag)
            [k kind read] (get flags flag)]
        (case kind
          nil    (bad "There is no option " arg)
          :on    (if value (bad "--" flag " takes no value") (recur more (assoc options k true)))
          :maybe (recur more (assoc options k (if value (read value) true)))
          (let [[value more] (if value [value more] [(first more) (rest more)])]
            (when (or (nil? value) (and (str/starts-with? value "--") (not= "-" value))) (bad "--" flag " needs a value"))
            (recur more (if (= :many kind) (update options k (fnil into []) (read value)) (assoc options k (read value))))))))))

(defn help []
  (str "Measures the app, and fails if it isn't within its bounds.\n\n  npm run olympiad -- [NAME ...] [options]\n\n"
       "NAME is any part of the name of a trial, like git or github-trial/nothing-new.\n\n"
       (str/join "\n" (for [[flag [_ kind _ value text]] flags]
                        (str "  " (.padEnd (str "--" flag (case kind :maybe (str "[=" value "]") :on "" (str " " value))) 24) " " text)))))

(defn shuffled
  "In an order that depends on nothing but the seed."
  [seed xs]
  (let [xs (to-array xs) state (atom (bit-or seed 0))
        random (fn [n] (swap! state #(bit-or (+ (js/Math.imul % 1664525) 1013904223) 0)) (mod (unsigned-bit-shift-right @state 8) n))]
    (doseq [i (range (dec (alength xs)) 0 -1)]
      (let [j (random (inc i)) x (aget xs i)] (aset xs i (aget xs j)) (aset xs j x)))
    (vec xs)))

(defn- write! [file text]
  (fs/mkdirSync (path/dirname (path/resolve file)) #js {:recursive true})
  (fs/writeFileSync file text))

(defn- say [& lines] (.write (.-stdout js/process) (str (str/join "\n" lines) "\n")))

(defn- read-file [file what]
  (let [text (try (fs/readFileSync file "utf8") (catch :default _ (bad "There is no " what " in " file)))]
    (try (reader/read-string text) (catch :default e (bad "The " what " in " file " can't be read: " (ex-message e))))))

(defn- plan-of [{:keys [plan]}]
  (if-not plan
    (plan/plan (vals @registry/trials))
    (let [text  (try (fs/readFileSync plan "utf8") (catch :default _ (bad "There is no plan in " plan)))
          found (try (plan/read-text text) (catch :default e (bad (ex-message e))))
          odd   (remove kept (keys (:plan/options found)))]
      (when (seq odd) (bad "A plan can't have the options " (str/join ", " odd)))
      (doseq [[k v] (:plan/options found)]
        (when-not (if (= :fail-fast k) (boolean? v) (and (number? v) (pos? v) (or (#{:slack :tolerance} k) (int? v)))) (bad "The option " k " of the plan can't be " (pr-str v))))
      found)))

(defn- sources [dir]
  (into #{} (map #(str/replace % "\\" "/")) (filter #(re-find #"\.clj[cs]$" %) (fs/readdirSync dir #js {:recursive true}))))

(defn- run [trials left-out {:keys [profile coverage min-coverage edn json junit verbose compare save-baseline jobs tolerance] :as options} {:keys [source home]}]
  (let [mode     (cond coverage :coverage profile :profile :else :measure)
        file     #(path/join home %)
        named    (fn [x] (if (string? x) x (file "baseline.edn")))
        baseline (when compare (read-file (named compare) "baseline"))
        start    (js/performance.now)
        options  (assoc options :mode mode :baseline baseline :tolerance (or tolerance 0.25)
                        :script (second (.-argv js/process))
                        :dir (if (string? profile) profile (file "profiles"))
                        :ours (when coverage (sources source))
                        ;; one pass says what is reached, and nothing there depends on how long it takes
                        :passes (if coverage 1 (:passes options))
                        :jobs (or jobs (if coverage 4 1)))]
    (when (and (= :measure mode) (< 1 (:jobs options))) (say "More than one trial at a time makes times longer."))
    (.then
     (runner/run! trials options #(apply say (report/trial % options)))
     (fn [results]
       (let [about   {:mode mode :at (.toISOString (js/Date.))}
             data    (report/data results about)
             rows    (when coverage (coverage/report source (apply coverage/merged {} (keep :coverage results))))
             reached (when coverage (report/covered-percent rows))
             data    (cond-> data coverage (assoc :coverage rows))
             few?    (and min-coverage reached (< reached min-coverage))
             failed? (some runner/bad? results)]
         (when coverage (apply say (report/coverage rows verbose)))
         (say (report/totals results (+ left-out (- (count trials) (count results))) (- (js/performance.now) start)))
         (when few? (say (str "That is less than the " min-coverage " % it has to be.")))
         ;; what wasn't run now is still known to have failed
         (when (= :measure mode)
           (let [f (file "failed.edn") before (if (fs/existsSync f) (read-file f "list") #{})]
             (write! f (pr-str (into (reduce disj before (map :id results)) (map :id) (filter runner/bad? results))))))
         (when save-baseline
           (if (= :measure mode)
             (let [f (named save-baseline)]
               (write! f (str (pr-str (report/baseline (when (fs/existsSync f) (read-file f "baseline")) results)) "\n"))
               (say (str "Kept in " f ".")))
             (say "No baseline was kept: that is only for what is measured without --profile and --coverage.")))
         (when edn (write! edn (str (pr-str data) "\n")))
         (when json (write! json (js/JSON.stringify (clj->js data :keyword-fn #(subs (str %) 1)) nil 2)))
         (when junit (write! junit (report/junit results)))
         (if (or failed? few?) 1 0))))))

(defn- go
  "Gives the exit code, or a promise of it: 0 if all is well, 1 if not, 2 for a mistake here."
  [args {:keys [home] :as project}]
  (let [options (parse args)]
    (cond
      (:help options) (do (say (help)) 0)
      (:actions options) (do (apply say (for [[id {:keys [doc args]}] (sort-by key @registry/actions)] (str (subs (str id) 1) " " (pr-str args) "\n    " (str/replace doc #"\s+" " ")))) 0)
      :else
      (let [{:plan/keys [trials] :as plan} (plan-of options)
            options  (merge (:plan/options plan) options)
            failed   (when (:last-failed options)
                       (let [f (path/join home "failed.edn")] (if (fs/existsSync f) (read-file f "list") #{})))
            chosen   (cond->> (plan/choose trials (assoc options :ids failed))
                       ;; the quick ones first, as their failing often explains the others
                       true               (sort-by (juxt #(.indexOf plan/levels (:trial/level %)) :trial/id))
                       (:shuffle options) (shuffled (if (number? (:shuffle options)) (:shuffle options) (let [seed (rand-int 1000000)] (say (str "Shuffled with --shuffle=" seed)) seed))))
            unknown  (for [t chosen, what (interpret/unknown t)] (str "  " (subs (str (:trial/id t)) 1) ": " what))
            left-out (- (count trials) (count chosen))]
        (cond
          (seq unknown) (bad "These can't be run:\n" (str/join "\n" unknown))
          (and (empty? chosen) (:last-failed options)) (do (say "None was outside its bounds the last time.") 0)
          (empty? chosen) (bad "No trial is like that. --list says which there are.")
          (:list options) (do (apply say (for [{:trial/keys [id level tags doc]} chosen]
                                           (str (.padEnd (name level) 12) (subs (str id) 1) (when (seq tags) (str "  [" (str/join " " (map name (sort tags))) "]")) (when doc (str "\n" (.padEnd "" 12) (str/replace doc #"\s+" " "))))))
                              (say (str "\n" (count chosen) " of " (count trials) " trials.")) 0)
          (:explain options) (do (apply say (mapcat #(concat (interpret/explain %) [""]) chosen)) 0)
          (:export options) (let [text (plan/write (plan/plan chosen (let [o (select-keys options kept)] (when (seq o) {:plan/options o}))))]
                              (if (= "-" (:export options)) (say text) (do (write! (:export options) text) (say (str (count chosen) " trials are in " (:export options) "."))))
                              0)
          :else (run chosen left-out options project))))))

(defn main
  "`project` has the folder of the :source that coverage is about, and :home for what is kept
  between runs."
  [project args]
  (if (= "--worker" (first args))
    (worker/main)
    (do
      ;; what it is said to may have had enough, like `head`
      (.on (.-stdout js/process) "error" (fn [_] (runner/stop!) (.exit js/process 0)))
      (doseq [[signal code] {"SIGINT" 130 "SIGTERM" 143}] (.on js/process signal #(do (runner/stop!) (.exit js/process code))))
      (-> (js/Promise. (fn [resolve] (resolve (go args project))))
          (.catch (fn [e]
                    (js/console.error (if (:usage? (ex-data e)) (ex-message e) (or (.-stack e) e)))
                    2))
          ;; not `exit`, which may leave out the end of what was said
          (.then #(set! (.-exitCode js/process) %))))))
