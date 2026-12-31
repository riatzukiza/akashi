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
    :process/keys [zombie?]
    :project/keys [duplicates]
    :race/keys    [overtaken?]
    :github/keys  [alert severity state failing? yours? conflicting? checks decision]}]
  (cond
    (seq conflicts)
    {:severity :failing :cause "Unresolved merge conflicts"}

    (seq duplicates)
    {:severity :stopped :cause "Several versions of the same package" :involves duplicates}

    failing?
    {:severity :failing :cause "Workflow failing on the default branch"}

    (= "secret-scanning" alert)
    {:severity :failing :cause "Leaked secret"}

    (= "advisory" alert) ; published ones are about versions already fixed
    (when (= "triage" state)
      {:severity :stopped :cause "Security report waiting for an answer"})

    alert
    {:severity (if (#{"critical" "high" "error"} severity) :failing :stopped)
     :cause    (str "Security alert" (when severity (str ", " severity)))}

    ;; other people's pull requests are theirs to fix
    (and yours? (= "open" state) conflicting?)
    {:severity :stopped :cause "Your pull request has conflicts"}

    (and yours? (= "open" state) (#{"failure" "error"} checks))
    {:severity :stopped :cause "Your pull request fails its checks"}

    (and yours? (= "open" state) (= "changes requested" decision))
    {:severity :stopped :cause "Changes requested on your pull request"}

    overtaken?
    {:severity :stopped :cause "Your open solution no longer beats the record"}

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

(defn- reachable [next-of from]
  (loop [seen #{} [n & more] (next-of from)]
    (cond (nil? n)  seen
          (seen n)  (recur seen more)
          :else     (recur (conj seen n) (into more (next-of n))))))

(defn circles
  "{id #{ids}}: for each node on a cycle of [from to] `edges`, all that need each
  other, itself included."
  [edges]
  (let [on-both-sides (fn [edges]
                        (let [froms (into #{} (map first) edges)
                              tos   (into #{} (map second) edges)]
                          (filterv (fn [[a b]] (and (tos a) (froms b))) edges)))
        ;; what nothing needs, or needs nothing, is on no cycle: usually everything
        left    (loop [edges (vec edges)]
                  (let [fewer (on-both-sides edges)]
                    (if (= (count fewer) (count edges)) edges (recur fewer))))
        next-of (reduce (fn [m [a b]] (update m a (fnil conj ()) b)) {} left)
        reach   (into {} (map (juxt identity #(reachable next-of %))) (keys next-of))]
    (into {}
          (for [[n found] reach :when (found n)]
            [n (into #{} (filter #(contains? (reach %) n)) found)]))))

(defn circular [ids]
  {:severity :failing :cause "Namespaces that require each other" :circle ids})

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
