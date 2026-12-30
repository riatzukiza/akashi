(ns akashi.main.emacs
  "What is open in Emacs, by way of `emacsclient`, for which its server has to run. The
  names of buffers often say what you are reading or writing to whom, so like the titles of
  windows they are only kept in memory and never logged."
  (:require ["fs" :as fs]
            ["path" :as path]
            ["process" :as process]
            [akashi.desktop :as desktop]
            [akashi.emacs :as emacs]
            [akashi.main.files :as files]
            [akashi.main.i3 :as i3]
            [akashi.main.store :as store]
            [akashi.main.util :as util]
            [clojure.string :as str]
            [shadow.resource :as rc]))

(defonce ^:private state
  (atom {:live    nil   ; as last seen, nil without Emacs
         :misses  0
         :settled nil   ; what stayed as it is for a while, see emacs/settle
         :names   {}})) ; {name of a buffer number}, for those that aren't on the graph

(defn- env
  "Without what to use when Emacs isn't running: that could start one."
  []
  (doto (js/Object.assign #js {} process/env) (js-delete "ALTERNATE_EDITOR")))

(defn- evaluate [form ms]
  (util/exec "emacsclient" ["--eval" form] {:timeout ms :env (env)}))

;; --- looking -----------------------------------------------------------------

(defn parse [answer]
  (let [[_ text] (or (re-find #"\"([A-Za-z0-9+/=]+)\"" answer)
                     (throw (js/Error. "Emacs gave an answer that makes no sense")))]
    (js->clj (js/JSON.parse (.toString (js/Buffer.from text "base64") "utf8")) :keywordize-keys true)))

(defn- number! [text]
  (or (get-in @state [:names text])
      (let [n (count (:names @state))] (swap! state assoc-in [:names text] n) n)))

(defn- processes []
  (into {} (map (juxt (comp :process/pid :attrs) :resource/id)) (store/resources-from :processes)))

(defn- on-graph [id] (when (store/resource id) id))

(defn- path-id
  "The id of a path that is on the graph, or can be: whatever is open in a folder you added
  belongs there."
  [p]
  (if (= :files (:source (store/resource (files/file-id p))))
    (files/file-id p)
    ;; a link may lead out of the folders you added
    (when-let [real (files/real-path p)]
      (when (files/reachable? real) (files/file-id real)))))

(defn- clients
  "{terminal pid} of the emacsclients in a terminal. Emacs doesn't say which is whose."
  [live]
  (if (some :tty (:all live))
    (.then (util/exec "ps" ["-C" "emacsclient" "-o" "pid=,tty="])
           (fn [text]
             (into {} (keep #(when-let [[_ pid tty] (re-matches #"\s*(\d+)\s+(\S+)\s*" %)]
                               [(str "/dev/" tty) (js/parseInt pid 10)]))
                   (str/split-lines text)))
           (constantly {}))
    (js/Promise.resolve {})))

(defn- record! [live]
  (.then (clients live)
         (fn [client-of]
           (let [by-pid  (processes)
                 before  (or (:settled @state) (emacs/recorded (store/resources-from :emacs)))
                 settled (emacs/settle before live (js/Date.now))]
             (swap! state assoc :settled settled)
             (let [ours   (map #(apply store/snapshot %)
                               (emacs/resources live settled
                                                {:process-id by-pid
                                                 :window-id  #(some-> (i3/find-x %) :id on-graph)
                                                 :client-id  #(some-> (client-of %) by-pid)}))
                   ;; what nobody else reports of the files that are open
                   paths  (for [r ours, [rel id] (:edges r) :when (= "visits" rel)] (subs id (count "file:")))]
               (store/reconcile! :emacs (concat (distinct (mapcat files/lineage paths)) ours)))))))

(def ^:private patience "Restarting Emacs takes a moment." 3)

(defn look!
  "Resolves to what is open."
  []
  (.then (evaluate (rc/inline "akashi/main/emacs.el") 5000)
         (fn [answer]
           (let [live (emacs/state (parse answer) {:path-id    path-id
                                                   :process-id (processes)
                                                   :number     number!
                                                   :added?     (comp some? files/root-of)})]
             (swap! state assoc :live live :misses 0)
             live))))

(defn poll!
  "`on-change` gets what is open, or nil without Emacs."
  [on-change]
  (.then (look!)
         (fn [live] (on-change live) (record! live))
         (fn [e]
           ;; one that is busy is still there
           (when-not (:timed-out? (ex-data e))
             (let [{:keys [live misses]} (swap! state update :misses inc)]
               (when (or (nil? live) (= misses patience))
                 (swap! state assoc :live nil :settled {} :names {})
                 (on-change nil)
                 (store/reconcile! :emacs [])))))))

;; --- doing -------------------------------------------------------------------

(defn- quoted
  "As something for Emacs to read that can't be anything but a text."
  [text]
  (if text
    (str "(decode-coding-string (base64-decode-string \""
         (.toString (js/Buffer.from text "utf8") "base64") "\") 'utf-8)")
    "nil"))

(defn act!
  "Resolves to the X id of the window it was in, if any. `what` is one of those in
  emacs-act.el."
  ([what buffer] (act! what buffer nil nil))
  ([what buffer window] (act! what buffer window nil))
  ([what buffer window path]
   (.then (evaluate (str "(funcall (eval '" (rc/inline "akashi/main/emacs-act.el") " t) '" what " "
                         (quoted buffer) " " (if (int? window) window "nil") " " (quoted path) ")")
                    10000)
          (fn [answer] (some-> (re-find #"^\"(\d+)\"" answer) second (js/parseInt 10)))
          (fn [e]
            (throw (js/Error. (if (:timed-out? (ex-data e))
                                "Emacs is busy. It may still do it"
                                (str/replace (ex-message e) #"^\*ERROR\*: " ""))))))))

(defn open!
  "Shows a file in the frame used last, or in a new one."
  [path]
  (let [new-frame! #(util/exec "emacsclient" ["--no-wait" "--create-frame" "--" path] {:env (env)})]
    (if (seq (:all (:live @state)))
      (.then (act! "open" nil nil path)
             #(when-let [{:keys [con]} (i3/find-x %)]
                (i3/send! [(desktop/on con "focus")]))
             ;; the last one may have been closed since we looked
             #(if (str/includes? (ex-message %) "no frame open") (new-frame!) (throw %)))
      (new-frame!))))

(defn buffer [id]
  (or (emacs/find-buffer (:live @state) id)
      (throw (js/Error. "That is no longer open in Emacs"))))

;; --- for activity.cljs -------------------------------------------------------

(defn running? [] (some? (:live @state)))

(defn id-of
  "The id of the buffer with this name. One that wasn't seen yet gets the number it will have."
  [text]
  (or (some #(when (= text (:name %)) (:id %)) (:buffers (:live @state)))
      (str "buffer:new~" (number! text))))

(defn load!
  "Has Emacs call the function in `form` with a text."
  [form text]
  (evaluate (str "(funcall (eval '" form " t) " (quoted text) ")") 5000))

(defn ask-setup!
  "Resolves to the layers and packages of Spacemacs, {:home :packages-in :layers
  :packages {name {:layers :loaded}}}, or nil if this isn't one."
  []
  (.then (evaluate (rc/inline "akashi/main/emacs-setup.el") 5000)
         (fn [answer]
           (when-not (= "nil" (str/trim answer))
             (let [{:keys [home] :as setup} (parse answer)]
               (-> setup
                   (update :layers (partial mapv #(assoc % :own (not (str/starts-with? (:dir %) home)))))
                   (update :packages (partial into {} (map (juxt :name #(dissoc % :name)))))))))))

(defn folder-of
  "The folder of the file in a buffer, to add to the graph."
  [id]
  (let [{:keys [file remote?]} (buffer id)]
    (when (or remote? (nil? file)) (throw (js/Error. "That has no file on this computer")))
    (fs/realpathSync (path/dirname file))))
