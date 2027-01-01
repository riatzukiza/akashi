(ns akashi.main.log
  "Append-only event log: one EDN map per line."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.event :as event]
            [akashi.main.lines :as lines]
            [clojure.string :as str]))

(defn- parse-lines
  "Cuts each line out of the bytes, as a part of one long text would keep all of it in memory."
  [file ^js bytes]
  (let [read-line (lines/reader)]
    (loop [start 0 n 1 events (transient [])]
      (let [end (.indexOf bytes 10 start)]
        (if (neg? end)
          (persistent! events)
          (let [line (.toString bytes "utf8" start end)]
            (recur (inc end) (inc n)
                   (if (str/blank? line)
                     events
                     (conj! events
                            (try
                              (read-line line)
                              (catch :default e
                                (throw (js/Error. (str "Corrupt event log " file ", line " n
                                                       ": " (ex-message e)))))))))))))))

(defn open!
  "Reads the log at `file`, creating it if needed. A final line without a newline
  is a write cut short by a crash: it was never acknowledged, so it is dropped.
  Damage anywhere else throws instead of silently losing history."
  [file]
  (fs/mkdirSync (path/dirname file) #js {:recursive true})
  (when-not (fs/existsSync file)
    (fs/writeFileSync file "" #js {:mode 0600}))
  (let [bytes    (fs/readFileSync file)
        complete (inc (.lastIndexOf bytes 10))]
    (when (not= complete (.-length bytes))
      (fs/truncateSync file complete))
    (parse-lines file (.subarray bytes 0 complete))))

(defn- serialize [events]
  (str (str/join "\n" (map (comp pr-str event/check) events)) "\n"))

(defn replace!
  "Swaps in a new log in one step: a crash leaves either the old one or the new one."
  [file events]
  (let [tmp (str file ".tmp")]
    (fs/rmSync tmp #js {:force true})
    (fs/writeFileSync tmp (serialize events) #js {:mode 0600 :flush true})
    (fs/renameSync tmp file)))

(defn append! [file events]
  (when (seq events)
    (fs/appendFileSync file (serialize events))))
