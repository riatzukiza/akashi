(ns akashi.main.docker
  "Containers and images, through the docker CLI."
  (:require [akashi.main.files :as files]
            [akashi.main.mounts :as mounts]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]))

(defn- docker [& args] (util/exec "docker" args))

(defn- lines [s] (remove str/blank? (str/split-lines s)))

(defn- image-id [id] (str "image:" id))

(def ^:private settle-ms 90000)

(defn- looping?
  "A crash looping container is briefly `running` on every attempt. Until it has
  stayed up for a while it is still looping; otherwise each attempt would be two
  events, and the problem would blink."
  [{:keys [State RestartCount]} now]
  (or (= "restarting" (:Status State))
      (and (= "running" (:Status State))
           (pos? (or RestartCount 0))
           (< (- now (js/Date.parse (:StartedAt State))) settle-ms))))

(defn describe-container
  "Picks named fields. The rest of `inspect` includes the environment, which is
  where secrets live, and must not reach the log."
  [c now lost]
  (let [id     (:Id c)
        name   (str/replace (:Name c) #"^/" "")
        state  (:State c)
        status (if (looping? c now) "restarting" (:Status state))
        up?    (= "running" (:Status state))
        code   (if up?
                 ;; docker reports 0 while it runs; what matters is the last crash
                 (get-in (store/resource (str "container:" id)) [:attrs :docker/exit-code])
                 (:ExitCode state))]
    (store/snapshot (str "container:" id) :container name
                    {:docker/id         id
                     :docker/image      (get-in c [:Config :Image])
                     :docker/project    (get-in c [:Config :Labels :com.docker.compose.project])
                     :docker/status     status
                     :docker/exit-code  (when (#{"restarting" "exited" "dead"} status) code)
                     :docker/oom?       (when (and (not up?) (:OOMKilled state)) true)
                     :docker/lost-mounts  (not-empty (mapv :source lost))
                     :docker/lost-folders (not-empty (vec (distinct (map (comp mounts/label :root)
                                                                         lost))))
                     ;; a stopped container keeps its last health forever: stale
                     :docker/unhealthy? (when (and (= "running" status)
                                                   (= "unhealthy" (get-in state [:Health :Status])))
                                          true)}
                    (concat
                     [["runs image" (image-id (:Image c))]]
                     (for [{:keys [root]} lost] ["needs" (mounts/missing-id root)])
                     (for [m (:Mounts c)
                           :when (and (= "bind" (:Type m)) (files/root-of (:Source m)))]
                       ["mounts" (files/file-id (:Source m))])))))

(defn- describe-image [line]
  (let [{:keys [ID Repository Tag Size]} (js->clj (js/JSON.parse line) :keywordize-keys true)
        named? (not= "<none>" Repository)]
    (store/snapshot (image-id ID) :image
                    (if named? (str Repository ":" Tag) (subs (str/replace ID "sha256:" "") 0 12))
                    {:docker/id ID :docker/size Size}
                    [])))

(defn- describe-missing [root]
  (store/snapshot (mounts/missing-id root) :missing (mounts/label root) {:missing/path root} []))

(defn- describe-all [local? containers]
  (let [found (for [c containers] [c (when local? (vec (mounts/lost c)))])]
    (concat (for [[c lost] found] (describe-container c (js/Date.now) lost))
            (map describe-missing (distinct (mapcat #(map :root (second %)) found))))))

(defn- local?
  "Whether mounts refer to this machine's disk, rather than a remote Docker host's."
  []
  (-> (docker "context" "inspect" "--format" "{{.Endpoints.docker.Host}}")
      (.then #(str/starts-with? (str/trim %) "unix://"))
      (.catch (constantly false))))

(defn- containers []
  (.then (docker "ps" "-aq" "--no-trunc")
         (fn [out]
           (if-let [ids (seq (lines out))]
             (.then (js/Promise.all #js [(local?) (apply docker "container" "inspect" ids)])
                    (fn [[local? json]]
                      (describe-all local? (js->clj (js/JSON.parse json) :keywordize-keys true))))
             []))))

(defn- images []
  (.then (docker "image" "ls" "--no-trunc" "--format" "{{json .}}")
         (fn [out]
           ;; one row per tag: keep the first per image
           (->> (map describe-image (lines out))
                (group-by :resource/id)
                vals
                (map first)))))

(defn poll!
  "When docker cannot be reached nothing is known, so nothing is recorded."
  [on-status]
  (-> (js/Promise.all #js [(containers) (images)])
      (.then (fn [[cs is]]
               (store/reconcile! :docker (concat cs is))
               (on-status :ok nil)))
      (.catch (fn [e] (on-status :unavailable (.-message e))))))

(defn readable-error
  "Docker wraps the cause in layers, `outer: inner: cause`, so the useful part comes
  last. Puts it on the first line, with the full message below it."
  [message]
  (let [full  (->> (str/split-lines message)
                   (remove #(re-find #"^(Error: )?failed to (start|stop|restart|remove) containers" %))
                   (str/join "\n")
                   str/trim)
        full  (str/replace full #"^Error response from daemon: " "")
        parts (str/split (str/replace full #": unknown$" "") #": ")]
    (cond
      (str/blank? full)    message
      (> (count parts) 3) (str (str/join ": " (take-last 2 parts)) "\n\nDocker said: " full)
      :else               full)))

(defn act! [resource & args]
  (-> (util/exec "docker" (concat args [(get-in resource [:attrs :docker/id])]) {:timeout 60000})
      (.catch #(throw (js/Error. (readable-error (.-message %)))))))

(defn logs [resource]
  (util/exec "docker" ["logs" "--tail" "200" (get-in resource [:attrs :docker/id])]
             {:merge-stderr? true}))
