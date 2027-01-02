(ns akashi.renderer.kinds
  "How each kind of resource looks, on the graph and in the panels alike.")

(def style
  {:directory {:color "#d9a441" :size 7   :label "Folders"}
   :file      {:color "#8d8468" :size 4   :label "Files"}
   :process   {:color "#e0705a" :size 5   :label "Processes"}
   :repo      {:color "#5fb58c" :size 11  :label "Repositories"}
   :branch    {:color "#8fd0ae" :size 7   :label "Branches"}
   :commit    {:color "#4d7f69" :size 4   :label "Commits"}
   :container {:color "#5aa2e0" :size 9   :label "Containers"}
   :image     {:color "#476f99" :size 6   :label "Images"}
   :missing   {:color "#d46ab8" :size 10  :label "Missing folders"}
   :project   {:color "#a88bea" :size 11  :label "Projects"}
   :package   {:color "#8672b8" :size 5   :label "Packages"}
   :namespace {:color "#58b9b3" :size 6   :label "Namespaces"}
   :github-repo  {:color "#e8e8f0" :size 12 :label "GitHub repositories"}
   :issue        {:color "#74c365" :size 6  :label "Issues"}
   :pull-request {:color "#c77be0" :size 7  :label "Pull requests"}
   :comment      {:color "#7d8796" :size 3  :label "Comments"}
   :review       {:color "#b59a5c" :size 5  :label "Reviews"}
   :thread       {:color "#d08fa8" :size 4  :label "Review threads"}
   :person       {:color "#9fb4ff" :size 8  :label "People"}
   :workflow     {:color "#4f8df0" :size 8  :label "Workflows"}
   :run          {:color "#3f65a6" :size 4  :label "Workflow runs"}
   :runner       {:color "#3cc4e0" :size 8  :label "Runners"}
   :alert        {:color "#ff7a3d" :size 8  :label "Security alerts"}
   :race         {:color "#ff5fa2" :size 11 :label "Races"}
   :case         {:color "#ff9ac4" :size 7  :label "Cases"}
   :solution     {:color "#6fe3c1" :size 5  :label "Solutions"}
   :category     {:color "#ffd9a0" :size 11 :label "Categories"}
   :desktop      {:color "#c9d36a" :size 10 :label "Workspaces"}
   :window       {:color "#9aa653" :size 6  :label "Windows"}
   :frame        {:color "#b58ae8" :size 9  :label "Emacs frames"}
   :buffer       {:color "#8f79c9" :size 5  :label "Emacs buffers"}
   :layer        {:color "#e06c9f" :size 9  :label "Spacemacs layers"}
   :elisp        {:color "#a8557c" :size 4  :label "Emacs packages"}
   :command      {:color "#f0a35e" :size 6  :label "Commands you use"}
   :shortcut     {:color "#f5d76e" :size 5  :label "Shortcuts you use"}
   :site         {:color "#a9d6ff" :size 9  :label "Websites"}
   :page         {:color "#6f9fce" :size 4  :label "Web pages"}
   :server       {:color "#5865f2" :size 12 :label "Discord servers"}
   :channel      {:color "#8b95f7" :size 8  :label "Discord channels"}
   :message      {:color "#a3a9d6" :size 4  :label "Discord messages"}
   :attachment   {:color "#d6a3c9" :size 4  :label "Discord files"}
   :member       {:color "#c4b5fd" :size 7  :label "Discord members"}
   :session      {:color "#ff8f6b" :size 9  :label "Agent sessions"}
   :note      {:color "#f2ede1" :size 8   :label "Notes"}})

(def problem-color {:failing "#ff4b4b" :stopped "#c98a2b"})

(def order
  [:directory :file :process :repo :branch :commit :container :image :missing
   :project :package :namespace
   :github-repo :issue :pull-request :comment :review :thread :person :workflow :run :runner :alert
   :race :case :solution :category :desktop :window :frame :buffer :layer :elisp :command :shortcut :site :page
   :server :channel :message :attachment :member :session :note])

(def presets
  [["Only dependencies" #{:project :package :namespace}]
   ["Only GitHub" #{:repo :github-repo :issue :pull-request :comment :review :thread :person
                    :workflow :run :runner :alert}]
   ["Only Race to Zero" #{:race :case :solution :category :issue :pull-request :person}]
   ["Only documents" #{:directory :file :site :page :github-repo :issue :pull-request}]
   ["Only Discord" #{:server :channel :message :attachment :member :site :page :github-repo :issue :pull-request :commit}]
   ["Only agents" #{:session :directory :file :process :pull-request :repo :branch}]
   ["Only what you use" #{:layer :command :shortcut :desktop}]])
