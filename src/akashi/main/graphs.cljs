(ns akashi.main.graphs
  "Keeps the graph views, and the workspaces, each in a small file beside the log."
  (:require ["fs" :as fs]
            [cljs.reader :as reader]))

(defn load!
  "What was saved, or nil. A file that makes no sense is set aside, not overwritten.
  Throws when there is one that can't be opened, which says nothing about what is in it."
  [file valid?]
  (when (fs/existsSync file)
    (let [text  (fs/readFileSync file "utf8")
          saved (try (reader/read-string text) (catch :default _ nil))]
      (if (valid? saved)
        saved
        (do (fs/renameSync file (str file ".damaged")) nil)))))

(defn save!
  "In one step: a crash leaves either the old file or the new one."
  [file value]
  (let [tmp (str file ".tmp")]
    (fs/writeFileSync tmp (pr-str value) #js {:mode 0600})
    (fs/renameSync tmp file)))
