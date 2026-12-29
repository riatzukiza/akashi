(ns akashi.command
  "What the renderer may ask the main process to do. Commands name resources by
  id only; main looks the path, pid or container up itself, so the renderer
  cannot act on anything that has not been observed."
  (:require [akashi.event :as event]
            [clojure.string :as str]
            [malli.core :as m]
            [malli.error :as me]))

(def ^:private on-resource [[:resource/id event/ResourceId]])

(def ^:private Text
  [:and [:string {:min 1 :max 20000}]
   [:fn {:error/message "should not be blank"} (complement str/blank?)]])

(def ^:private fields
  {:workspace/add-root    []
   :workspace/remove-root [[:path :string]]
   :file/open             on-resource
   :file/reveal           on-resource
   :file/trash            on-resource
   :file/rename           (conj on-resource
                                [:name [:re {:error/message "should be a plain file name"}
                                        #"^(?!\.{1,2}$)[^/\\\x00]{1,255}$"]])
   :process/signal        (conj on-resource
                                [:signal [:enum "SIGINT" "SIGTERM" "SIGKILL" "SIGSTOP" "SIGCONT"]])
   :git/stage-all         on-resource
   :git/commit            (conj on-resource [:message Text])
   :git/fetch             on-resource
   :git/switch            on-resource
   :github/open           on-resource
   :docker/start          on-resource
   :docker/stop           on-resource
   :docker/restart        on-resource
   :docker/remove         on-resource
   :knowledge/add-note    [[:text Text] [:about {:optional true} event/ResourceId]]
   :knowledge/remove-note on-resource
   :knowledge/tag         (rest event/Tagging)
   :knowledge/untag       (rest event/Tagging)
   :knowledge/relate      (rest event/Relation)
   :knowledge/unrelate    (rest event/Relation)})

(def Command
  (into [:multi {:dispatch :command/type}]
        (for [[type entries] fields]
          [type (into [:map {:closed true} [:command/type [:= type]]]
                      (remove #(= {:closed true} %) entries))])))

(def ^:private explain-command (m/explainer Command))

(defn problems
  "nil when valid, otherwise a readable string."
  [command]
  (when-let [e (explain-command command)]
    (pr-str (me/humanize e))))
