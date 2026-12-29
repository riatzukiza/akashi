(ns akashi.main.log
  "Append-only event log: one EDN map per line."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.event :as event]
            [cljs.reader :as reader]
            [clojure.string :as str]))

(defn- parse-lines [file lines]
  (into []
        (map-indexed
         (fn [i line]
           (try
             (reader/read-string line)
             (catch :default e
               (throw (js/Error. (str "Corrupt event log " file ", line " (inc i)
                                      ": " (ex-message e))))))))
        lines))

(defn open!
  "Reads the log at `file`, creating it if needed. A final line without a newline
  is a write cut short by a crash: it was never acknowledged, so it is dropped.
  Damage anywhere else throws instead of silently losing history."
  [file]
  (fs/mkdirSync (path/dirname file) #js {:recursive true})
  (when-not (fs/existsSync file)
    (fs/writeFileSync file "" #js {:mode 0600}))
  (let [text     (fs/readFileSync file "utf8")
        complete (subs text 0 (inc (.lastIndexOf text "\n")))]
    (when (not= text complete)
      (fs/truncateSync file (js/Buffer.byteLength complete "utf8")))
    (parse-lines file (remove str/blank? (.split complete "\n")))))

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
