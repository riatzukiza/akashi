(ns akashi.health
  "Decides what counts as a problem. Derived from what was observed, never stored,
  so better rules also apply to the past.")

(def ^:private exit-meaning
  {126 "command can't be run"
   127 "command not found"
   128 "couldn't be started"})

(defn- because [what code]
  (cond
    (nil? code)         what
    (exit-meaning code) (str what ": " (exit-meaning code) " (exit " code ")")
    :else               (str what " (exit " code ")")))

(def ^:private told-to-stop
  "Interrupted, killed or terminated: how containers normally end when stopped."
  #{0 130 137 143})

(defn problem
  "nil, or {:severity :failing | :stopped, :cause text}. Resources with the same
  problem get the same cause, which is what makes a pattern visible."
  [{:docker/keys  [status exit-code oom? unhealthy? lost-folders]
    :git/keys     [conflicts]
    :process/keys [zombie?]}]
  (cond
    (seq conflicts)
    {:severity :failing :cause "Unresolved merge conflicts"}

    zombie?
    {:severity :stopped :cause "Process ended, but its parent never cleaned it up"}

    (= "restarting" status)
    {:severity :failing :cause (because "Keeps crashing" exit-code)}

    (and (= "running" status) unhealthy?)
    {:severity :failing :cause "Running, but failing its health check"}

    (= "dead" status)
    {:severity :failing :cause "Dead: Docker couldn't remove it"}

    (and (= "exited" status) oom?)
    {:severity :stopped :cause "Ran out of memory"}

    (and (= "exited" status) exit-code (not (told-to-stop exit-code)))
    {:severity :stopped :cause (because "Stopped" exit-code)}

    ;; the least specific: a container that failed says so itself
    (seq lost-folders)
    {:severity :stopped
     :cause    (if (= "running" status)
                 "Running, but a mounted folder is gone"
                 "Stopped, and a mounted folder is gone")}))

(defn- failing-first [groups]
  (sort-by (juxt #(if (pos? (:failing %)) 0 1) (comp - count :ids) :title) groups))

(defn- group [k problems]
  (for [[title ps] (group-by k problems) :when title]
    {:title   title
     :failing (count (filter #(= :failing (:severity %)) ps))
     :ids     (into #{} (map :id) ps)}))

(defn by-cause [problems] (failing-first (group :cause problems)))

(defn by-folder
  "Which vanished folder is behind which containers."
  [problems]
  (failing-first (group :folder (for [p problems, f (:folders p)] (assoc p :folder f)))))

(defn by-project
  "Only projects with several problems: one is not a pattern."
  [problems]
  (failing-first (filter #(< 1 (count (:ids %))) (group :project problems))))
