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
     :ppid  (js/parseInt (nth rest* 1) 10)
     :start (nth rest* 19)}))

(def ^:private boot-id
  (delay (subs (or (slurp "/proc/sys/kernel/random/boot_id") "--------") 0 8)))

(defn- read-linux [pid]
  (when-let [stat (slurp (str "/proc/" pid "/stat"))]
    (update (parse-stat stat) :start #(str @boot-id "-" %))))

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
        :let [[_ pid ppid start comm]
              (re-matches #"\s*(\d+)\s+(\d+)\s+(\S+\s+\S+\s+\S+\s+\S+\s+\S+)\s+(.+)" line)]
        :when pid]
    {:pid   (js/parseInt pid 10)
     :ppid  (js/parseInt ppid 10)
     :start (str/replace start #"\s+" "-")
     :name  (last (str/split (str/trim comm) #"/"))
     :exe   (str/trim comm)}))

(def ^:private ps-format ["-o" "pid=,ppid=,lstart=,comm="])

(defn- list-all []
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

(defonce ^:private previous (atom #{}))

(defn settled
  "Only processes already present in the previous poll, or already recorded.
  Without this every short-lived shell command would be two events forever."
  [previous-ids known? processes]
  (filter #(let [id (process-id %)] (or (previous-ids id) (known? id))) processes))

(defn- describe [by-pid {:keys [pid ppid name exe cwd] :as p}]
  (store/snapshot (process-id p) :process name
                  {:process/pid pid :process/name name :process/exe exe}
                  (cond-> []
                    (by-pid ppid) (conj ["child of" (process-id (by-pid ppid))])
                    (and cwd (files/root-of cwd)) (conj ["working in" (files/file-id cwd)]))))

(defn poll! []
  (.then (list-all)
         (fn [all]
           (let [stable (settled @previous store/resource all)
                 by-pid (into {} (map (juxt :pid identity)) stable)]
             (reset! previous (into #{} (map process-id) all))
             (store/reconcile! :processes (map #(describe by-pid %) stable))))))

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
