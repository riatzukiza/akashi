(ns akashi.main.commands
  "Turns validated commands into effects. `ui` supplies what needs Electron:
  :confirm, :choose-directory, :open-path, :open-url, :reveal, :trash."
  (:require ["crypto" :as crypto]
            ["fs" :as fs]
            ["path" :as path]
            [akashi.command :as command]
            [akashi.main.activity :as activity]
            [akashi.main.docker :as docker]
            [akashi.main.emacs :as emacs]
            [akashi.main.files :as files]
            [akashi.main.git :as git]
            [akashi.main.github :as github]
            [akashi.main.race :as race]
            [akashi.main.i3 :as i3]
            [akashi.main.processes :as processes]
            [akashi.main.review :as review]
            [akashi.main.store :as store]
            [clojure.string :as str]))

(def ^:private expected-kinds
  {:file/open #{:file :directory}
   :file/reveal #{:file :directory}
   :file/trash #{:file :directory}
   :file/rename #{:file :directory}
   :file/write #{:file}
   :file/edit #{:file}
   :process/signal #{:process}
   :git/stage-all #{:repo}
   :git/commit #{:repo}
   :git/fetch #{:repo}
   :git/switch #{:branch}
   :github/open #{:file :commit :github-repo :issue :pull-request :comment :review :thread :workflow :run :alert}
   :github/open-link #{:file :page :site :github-repo :issue :pull-request :comment :review :thread :run :alert}
   :race/open #{:race :case :solution}
   :docker/start #{:container}
   :docker/stop #{:container}
   :docker/restart #{:container}
   :docker/remove #{:container}
   :knowledge/remove-note #{:note}})

(defn- target
  "What a command is about, looked up once: what you were asked about is what it is done to."
  [{:command/keys [type] :resource/keys [id]}]
  (case type
    (:buffer/save :buffer/close) (emacs/buffer id)
    :workspace/add-folder-of     {:dir (emacs/folder-of id)}
    (when-let [kinds (expected-kinds type)]
      (let [r (store/resource id)]
        (when-not (contains? kinds (:resource/kind r))
          (throw (js/Error. "That resource no longer exists")))
        r))))

(defn- question
  "Asked by the main process, so no renderer code can skip it."
  [{:command/keys [type] :keys [signal url] :resource/keys [id]} {:resource/keys [label] :keys [attrs dir name runs?]}]
  (case type
    :file/trash     (str "Move “" (:file/path attrs) "” to the trash?")
    ;; to git, staging a conflicted file means its conflict is resolved
    :git/stage-all  (when-let [files (seq (:git/conflicts attrs))]
                      (str "Mark conflicts as resolved in " (str/join ", " (take 5 files))
                           (when (> (count files) 5) (str " and " (- (count files) 5) " more"))
                           "? Conflict markers still in the files will be staged too."))
    ;; whoever wrote the comment chose where this goes
    :github/open-link (when-not (= "github.com" (.-hostname (js/URL. url)))
                        (str "Open " url " in your browser?"))
    :docker/stop    (str "Stop container “" label "”?")
    :docker/restart (str "Restart container “" label "”?")
    :docker/remove  (str "Remove container “" label "”? Its writable layer is deleted.")
    :window/close   (str "Close the window “" (i3/title id) "”?")
    :workspace/add-folder-of (str "Add the folder “" dir "” to the graph? All files in it will be on it, and in the log.")
    :activity/forget-keys "Delete every key press that was recorded? What you used in i3 and Emacs stays."
    :buffer/close   (str "Close “" name "” in Emacs?" (when runs? " What runs in it ends too."))
    :process/signal (when-not (= "SIGCONT" signal)
                      (str "Send " signal " to “" label "” (pid " (:process/pid attrs) ")?"))
    nil))

(defn- git-in [resource & args]
  (apply git/git (get-in resource [:attrs :git/repo]) args))

(defn- pick [m & ks] (select-keys m ks))

(defn- run!*
  "Performs the effect. Resolves to nil, or to [event-type data] to record."
  [ui {:command/keys [type] :keys [name message signal text about version url] :as cmd} r]
  (case type
    :workspace/add-root
    (.then ((:choose-directory ui))
           (fn [dir]
             (if-not dir
               ::cancelled
               (let [dir (fs/realpathSync dir)]
                 (when-not ((store/roots) dir)
                   [:workspace/root-added {:path dir}])))))

    :workspace/add-folder-of (when-not ((store/roots) (:dir r))
                               [:workspace/root-added {:path (:dir r)}])

    :workspace/remove-root (when ((store/roots) (:path cmd))
                             [:workspace/root-removed (pick cmd :path)])

    :file/open   ((:open-path ui) (files/safe-path r))
    :file/reveal (do ((:reveal ui) (files/safe-path r)) nil)
    :file/trash  ((:trash ui) (files/safe-path r))
    :file/rename (let [from (files/safe-path r)
                       to   (path/join (path/dirname from) name)]
                   (when ((store/roots) from)
                     (throw (js/Error. "A workspace root cannot be renamed here")))
                   (when (fs/existsSync to)
                     (throw (js/Error. (str "“" name "” already exists"))))
                   (fs/renameSync from to))

    :file/write  (do (files/write! r version text) nil)

    :file/edit    (.then (emacs/open! (files/safe-path r)) (constantly nil))

    :process/signal (.then (processes/signal! r signal) (constantly nil))

    ;; by what is open now: it may be too new to be on the graph
    :window/close (i3/close! (:resource/id cmd))
    :activity/forget-keys (do (activity/forget-keys!) nil)
    :buffer/save  (.then (emacs/act! "save" (:name r)) (constantly nil))
    :buffer/close (.then (emacs/act! "close" (:name r)) (constantly nil))

    :git/stage-all (git-in r "add" "--all")
    :git/commit    (git-in r "commit" "-m" message)
    :git/fetch     (git-in r "fetch" "--prune")
    :git/switch    (git-in r "switch" (get-in r [:attrs :git/branch]))

    :github/open ((:open-url ui) (github/url r))
    :github/open-link ((:open-url ui) url)

    :race/open ((:open-url ui) (race/url r))

    :docker/start   (docker/act! r "start")
    :docker/stop    (docker/act! r "stop")
    :docker/restart (docker/act! r "restart")
    :docker/remove  (docker/act! r "rm")

    :knowledge/add-note    [:knowledge/note-added
                            (cond-> {:resource/id (str "note:" (crypto/randomUUID)) :text text}
                              about (assoc :about about))]
    :knowledge/remove-note [:knowledge/note-removed (pick cmd :resource/id)]
    :knowledge/tag         [:knowledge/tagged (pick cmd :resource/id :tag)]
    :knowledge/untag       [:knowledge/untagged (pick cmd :resource/id :tag)]
    :knowledge/relate      [:knowledge/related (pick cmd :from :rel :to)]
    :knowledge/unrelate    [:knowledge/unrelated (pick cmd :from :rel :to)]))

(defn- record-success! [cmd result]
  ;; workspace and knowledge commands are fully described by their own event
  (cond
    (vector? result) (store/emit! :user [result])
    (not (#{"workspace" "knowledge"} (namespace (:command/type cmd))))
    (store/emit! :user [[:command/succeeded {:command (command/for-log cmd)}]])))

(defn execute!
  "Always resolves, to {:ok true}, {:cancelled true} or {:error message}."
  [ui cmd]
  (if-let [problems (command/problems cmd)]
    (js/Promise.resolve {:error (str "Invalid command: " problems)})
    (-> (js/Promise.resolve)
        (.then (fn []
                 (let [r (target cmd)
                       q (question cmd r)]
                   (.then (js/Promise.resolve (if q ((:confirm ui) q) true))
                          (fn [yes?] (if yes? (run!* ui cmd r) ::cancelled))))))
        (.then (fn [result]
                 (if (= ::cancelled result)
                   {:cancelled true}
                   (do (record-success! cmd result) {:ok true}))))
        (.catch (fn [e]
                  (let [message (or (ex-message e) (str e))]
                    (store/emit! :user [[:command/failed {:command (command/for-log cmd) :error message}]])
                    {:error message}))))))

(defn inspect
  "Live detail for the inspector, never logged: {:text}, with :version if it can be
  edited, or {:look} for what is on GitHub."
  [id]
  (-> (js/Promise.resolve)
      (.then (fn []
               (let [{:resource/keys [kind] :as r} (store/resource id)]
                 (case kind
                   :file                   (files/preview r)
                   :process                (processes/inspect r)
                   :window                 (i3/inspect r)
                   (:repo :branch)         (git/inspect r)
                   :commit                 (if (get-in r [:attrs :git/repo]) (git/inspect r) (review/inspect r))
                   :container              (docker/logs r)
                   (:github-repo :issue :pull-request :comment :review :thread :workflow :run :alert) (review/inspect r)
                   (:race :case :solution) (race/inspect r)
                   nil))))
      (.then (fn [found] (if (map? found) found {:text found})))
      (.catch (fn [e] {:error (ex-message e)}))))
