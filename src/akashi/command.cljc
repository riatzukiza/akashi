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
   :workspace/add-folder-of on-resource ; the file in a buffer of Emacs
   :file/open             on-resource
   :file/reveal           on-resource
   :file/trash            on-resource
   :file/rename           (conj on-resource
                                [:name [:re {:error/message "should be a plain file name"}
                                        #"^(?!\.{1,2}$)[^/\\\x00]{1,255}$"]])
   ;; :version is what the text was based on, so that newer content is never overwritten
   :file/write            (conj on-resource [:version :string] [:text [:string {:max 2000000}]])
   :document/create       on-resource ; a Markdown file that something links to
   :process/signal        (conj on-resource
                                [:signal [:enum "SIGINT" "SIGTERM" "SIGKILL" "SIGSTOP" "SIGCONT"]])
   :window/close          on-resource
   :file/edit             on-resource ; in Emacs
   :buffer/save           on-resource
   :activity/forget-keys  []
   :buffer/close          on-resource
   :git/stage-all         on-resource
   :git/commit            (conj on-resource [:message Text])
   :git/fetch             on-resource
   :git/switch            on-resource
   :github/open           on-resource
   :github/open-link      (conj on-resource [:url [:re {:error/message "should be a web address"}
                                                   #"^https?://[^\s]{1,2000}$"]])
   :race/open             on-resource
   :discord/open          on-resource
   :discord/open-file     on-resource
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

(defn for-log
  "Without the contents of files, what people wrote on GitHub and which pages you read, which
  are never recorded."
  [{:command/keys [type] :resource/keys [id] :as command}]
  (case type
    :file/write       (dissoc command :text)
    :github/open-link (cond-> (dissoc command :url)
                        (str/starts-with? id "web:") (dissoc :resource/id))
    command))

(def ^:private explain-command (m/explainer Command))

(defn problems
  "nil when valid, otherwise a readable string."
  [command]
  (when-let [e (explain-command command)]
    (pr-str (me/humanize e))))
