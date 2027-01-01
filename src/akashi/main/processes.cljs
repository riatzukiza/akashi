(ns akashi.main.processes
  "The current user's processes. Command lines and environments often carry
  secrets, so they are never written to the log, only fetched on inspection."
  (:require ["fs" :as fs]
            ["process" :as process]
            [akashi.main.files :as files]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(def ^:private linux? (= "linux" process/platform))

(defn- attempt [f] (try (f) (catch :default _ nil)))
(defn- slurp [p] (attempt #(fs/readFileSync p "utf8")))
(defn- readlink [p] (attempt #(fs/readlinkSync p)))

(defn parse-stat
  "/proc/<pid>/stat. The name is in parentheses and may itself contain spaces
  and parentheses, so split at the last one."
  [text]
  (let [open  (.indexOf text "(")
        close (.lastIndexOf text ")")
        rest* (str/split (str/trim (subs text (inc close))) #"\s+")]
    {:pid   (js/parseInt text 10)
     :name  (subs text (inc open) close)
     :state (nth rest* 0)
     :ppid  (js/parseInt (nth rest* 1) 10)
     :start (nth rest* 19)}))

(def ^:private boot-id
  (delay (subs (or (slurp "/proc/sys/kernel/random/boot_id") "--------") 0 8)))

(defn- uptime [] (js/parseFloat (or (slurp "/proc/uptime") "0")))

(defn- read-linux [pid]
  (when-let [stat (slurp (str "/proc/" pid "/stat"))]
    (let [{:keys [start] :as p} (parse-stat stat)]
      (assoc p
             :start (str @boot-id "-" start)
             ;; in clock ticks since boot; Linux reports 100 a second to programs
             :age   (- (uptime) (/ (js/parseInt start 10) 100))))))

(defn- list-linux []
  (let [uid (process/getuid)]
    (for [entry (fs/readdirSync "/proc")
          :when (re-matches #"\d+" entry)
          :when (= uid (attempt #(.-uid (fs/statSync (str "/proc/" entry)))))
          :let  [p (read-linux entry)]
          ;; 2 is kthreadd: its children are kernel threads
          :when (and p (not= 2 (:ppid p)) (not= 2 (:pid p)))]
      (assoc p
             :exe (readlink (str "/proc/" entry "/exe"))
             :cwd (readlink (str "/proc/" entry "/cwd"))))))

(defn parse-ps [text]
  (for [line (str/split-lines text)
        :let [[_ pid ppid state start comm]
              (re-matches #"\s*(\d+)\s+(\d+)\s+(\S+)\s+(\S+\s+\S+\s+\S+\s+\S+\s+\S+)\s+(.+)" line)]
        :when pid]
    {:pid   (js/parseInt pid 10)
     :ppid  (js/parseInt ppid 10)
     :state (subs state 0 1)
     :start (str/replace start #"\s+" "-")
     :age   (/ (- (js/Date.now) (js/Date.parse start)) 1000)
     :name  (last (str/split (str/trim comm) #"/"))
     :exe   (str/trim comm)}))

(def ^:private ps-format ["-o" "pid=,ppid=,stat=,lstart=,comm="])

(defn list-all []
  (if linux?
    (js/Promise.resolve (doall (list-linux)))
    (.then (util/exec "ps" (into ["-U" (str (process/getuid))] ps-format)) parse-ps)))

(defn- read-one [pid]
  (if linux?
    (js/Promise.resolve (read-linux pid))
    (-> (util/exec "ps" (into ["-p" (str pid)] ps-format))
        (.then (comp first parse-ps))
        (.catch (constantly nil)))))

(defn- process-id
  "Pids are reused; pid plus start time is not."
  [{:keys [pid start]}]
  (str "process:" pid "@" start))

(defn running?
  "Whether the process that began with `start`, in clock ticks since boot, still has this pid."
  [pid start]
  (boolean (when (and linux? (int? pid))
             (when-let [stat (slurp (str "/proc/" pid "/stat"))] (= (str start) (:start (parse-stat stat)))))))

(defn id-of "The id of what has this pid now, or nil." [pid]
  (when linux? (some-> (read-linux pid) process-id)))

(def ^:private min-age-s 30)

(defn settled
  "Leaves out processes younger than 30 seconds, unless already recorded. Most
  processes are shell commands that end sooner; each would be two events."
  [known? processes]
  (filter #(or (>= (:age %) min-age-s) (known? (process-id %))) processes))

(defonce ^:private zombies (atom #{}))

(defn- lasting-zombies!
  "Ids of processes that had exited by the previous poll too and were still not
  collected. Every process is a zombie for an instant when it ends."
  [processes]
  (let [now  (into #{} (comp (filter #(= "Z" (:state %))) (map process-id)) processes)
        both (into #{} (filter @zombies) now)]
    (reset! zombies now)
    both))

(defn- describe [by-pid zombie? {:keys [pid ppid name exe cwd] :as p}]
  (store/snapshot (process-id p) :process name
                  {:process/pid pid :process/name name :process/exe exe
                   :process/zombie? (when (zombie? (process-id p)) true)}
                  (cond-> []
                    (by-pid ppid) (conj ["child of" (process-id (by-pid ppid))])
                    (and cwd (files/root-of cwd)) (conj ["working in" (files/file-id cwd)]))))

(defn poll! []
  (.then (list-all)
         (fn [all]
           (let [stable (settled store/resource all)
                 by-pid (into {} (map (juxt :pid identity)) stable)
                 zombie? (lasting-zombies! stable)]
             (store/reconcile! :processes (map #(describe by-pid zombie? %) stable))))))

(defn- live-pid
  "The pid, if it still belongs to the process that was observed."
  [{:keys [attrs] :resource/keys [id]}]
  (let [pid (:process/pid attrs)]
    (.then (read-one pid)
           (fn [p]
             (if (and p (= id (process-id p)))
               pid
               (throw (js/Error. "That process has already exited")))))))

(defn signal! [resource signal]
  (.then (live-pid resource) #(process/kill % signal)))

(defn command-line
  "Live, and never logged: it may hold a password."
  [resource]
  (.then (live-pid resource)
         (fn [pid]
           (if linux?
             (str/trim (str/replace (or (slurp (str "/proc/" pid "/cmdline")) "") "\u0000" " "))
             (.then (util/exec "ps" ["-p" (str pid) "-o" "command="]) str/trim)))))

(defn inspect [resource]
  (.then (live-pid resource)
         (fn [pid]
           (if linux?
             (let [status (or (slurp (str "/proc/" pid "/status")) "")
                   field  #(second (re-find (re-pattern (str "(?m)^" % ":\\s*(.+)$")) status))]
               (str/join "\n"
                         ["$ " (str/trim (str/replace (or (slurp (str "/proc/" pid "/cmdline")) "")
                                                      "\u0000" " "))
                          ""
                          (str "state    " (field "State"))
                          (str "memory   " (or (field "VmRSS") "-"))
                          (str "threads  " (field "Threads"))
                          (str "cwd      " (or (readlink (str "/proc/" pid "/cwd")) "-"))]))
             (util/exec "ps" ["-p" (str pid) "-o" "state,rss,etime,command"])))))
