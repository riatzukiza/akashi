(ns akashi.event
  "The event vocabulary. The log of these events is the only source of truth;
  everything else (DataScript, the graph, main's `known` map) is a fold over it."
  (:require [clio.law.schema :as schema]
            [malli.core :as m]
            [malli.error :as me]))

(def ResourceId [:string {:min 3}])

(def Kind
  [:enum :file :directory :process :repo :branch :commit :container :image
   :missing ; a folder that containers mount but that is gone
   :project :package :namespace
   :github-repo :issue :pull-request :comment :review
   :thread ; review comments about the same lines
   :person ; who wrote something on GitHub, bots included
   :workflow :run :runner
   :alert ; a security alert or advisory
   :race :case :solution :category ; of Race to Zero
   :window :desktop ; on screen, and the i3 workspace they are on
   :frame :buffer ; of Emacs
   :layer :elisp ; of Spacemacs, and the packages in them
   :command :shortcut ; that you use
   :site :page ; on the web
   :server :channel :message :attachment :member ; of Discord
   :session ; of an agent
   :note])

(def Snapshot
  "Everything an adapter currently knows about one resource. An observation is
  always complete: attrs and edges missing from it are no longer true."
  [:map {:closed true}
   [:resource/id ResourceId]
   [:resource/kind Kind]
   [:resource/label :string]
   [:attrs [:map-of :qualified-keyword [:not :nil]]]
   ;; outgoing edges, as [relation target-id]
   [:edges [:set [:tuple :string ResourceId]]]])

(def Relation
  [:map {:closed true}
   [:from ResourceId]
   [:rel [:string {:min 1 :max 60}]]
   [:to ResourceId]])

(def Tagging
  [:map {:closed true}
   [:resource/id ResourceId]
   [:tag [:string {:min 1 :max 60}]]])

(def data-schemas
  {:workspace/root-added    [:map {:closed true} [:path :string]]
   :workspace/root-removed  [:map {:closed true} [:path :string]]
   :resource/observed       Snapshot
   :resource/removed        [:map {:closed true} [:resource/id ResourceId]]
   :knowledge/note-added    [:map {:closed true}
                             [:resource/id ResourceId]
                             [:text [:string {:min 1}]]
                             [:about {:optional true} ResourceId]]
   :knowledge/note-removed  [:map {:closed true} [:resource/id ResourceId]]
   :knowledge/tagged        Tagging
   :knowledge/untagged      Tagging
   :knowledge/related       Relation
   :knowledge/unrelated     Relation
   ;; only in a log taken over from before it was a journal, as its first event: up to and
   ;; including seq `through`, only what is needed to rebuild the graph is left
   :log/trimmed             [:map {:closed true} [:through [:int {:min 1}]] [:dropped [:int {:min 1}]]]
   ;; the audit trail: what the user asked the system to do, and how it went
   :command/succeeded       [:map {:closed true} [:command :map]]
   :command/failed          [:map {:closed true} [:command :map] [:error :string]]})

(def catalog
  "The same for the journal, which keeps each version of this beside the events made by it. So
  it has to be plain data, without functions."
  (into {} (map (fn [[type data]] [type (schema/event-schema type data)])) data-schemas))

(def Event
  (into [:multi {:dispatch :event/type}]
        (for [[type data] data-schemas]
          [type [:map {:closed true}
                 [:event/seq nat-int?]
                 [:event/at pos-int?]
                 [:event/source [:enum :user :files :processes :git :docker :deps :github :race :i3 :emacs :activity :documents :discord :sessions :log]]
                 [:event/type [:= type]]
                 [:event/data data]]])))

(def ^:private valid-event? (m/validator Event))
(def ^:private explain-event (m/explainer Event))

(defn check
  "Returns the event, or throws. Nothing invalid may reach the log."
  [event]
  (if (valid-event? event)
    event
    (throw (ex-info "Invalid event"
                    {:event event :errors (me/humanize (explain-event event))}))))
