(ns akashi.sessions
  "What the records of Claude Code, OpenCode and Antigravity say an agent did, as facts that are the
  same for all of them: {:at :title :cwd :branch :model :pr :touched [[does path]] :commands [[text folder]]}.
  None of what was said is in them."
  (:refer-clojure :exclude [short])
  (:require [clojure.string :as str]))

(def programs {"claude" "Claude Code" "opencode" "OpenCode" "antigravity" "Antigravity"})

(def ^:private rank "What says more of a file wins." {"ran a command on" 0 "read" 1 "edited" 2})

(def most "Files kept of one session." 300)

;; --- what a tool was asked to do ---------------------------------------------

(def ^:private tools
  "By name, whoever's: [what it does to the file, where its path is]."
  {"Read" ["read" :file_path] "Edit" ["edited" :file_path] "Write" ["edited" :file_path]
   "MultiEdit" ["edited" :file_path] "NotebookEdit" ["edited" :notebook_path]
   "read" ["read" :path] "edit" ["edited" :path] "write" ["edited" :path]
   "read_file" ["read" :Path] "edit_file" ["edited" :Path] "write_file" ["edited" :Path]})

(def ^:private shells
  "[where the command is, where the folder is]"
  {"Bash" [:command] "shell" [:command :workdir] "bash" [:command :workdir] "mcp__opencode__shell" [:command :workdir]
   "run_command" [:CommandLine :Cwd]})

(defn- patched "The files that a patch of OpenCode names." [text]
  (map second (re-seq #"(?m)^\*\*\* (?:Add File|Update File|Move to): (.+?)\s*$" (str text))))

(defn did
  "What calling a tool says, as part of a fact."
  [tool input]
  (let [[does k] (tools tool) [command folder] (shells tool)]
    (cond
      (and k (string? (k input))) {:touched [[does (k input)]]}
      (and command (string? (command input)))
      {:commands [[(command input) (let [at (when folder (folder input))] (when (string? at) at))]]}
      (#{"patch" "apply_patch"} tool) {:touched (mapv #(vector "edited" %) (patched (or (:patchText input) (:patch input))))})))

(defn- all-of [parts] (apply merge-with into parts))

;; --- paths in a command -------------------------------------------------------

(defn paths-in
  "What may be the path of a file in a shell command, as [folder path]: most won't be. `folder` is where
  it runs, and follows each `cd`. nil for the folder if that can't be told."
  [command folder]
  (loop [[[_ to word] & more] (re-seq #"(?:^|[;&|(\n])\s*cd\s+[\"']?([^\s\"';&|)]+)|([\w.~/@+][\w./@%+\-]*)" command)
         folder folder, found []]
    (cond
      (nil? (or to word)) (into [] (comp (distinct) (take 400)) found)
      to (recur more (cond (re-find #"^(-$|.*[$`*])" to) nil
                           (re-find #"^[/~]" to) to
                           folder (str folder "/" to))
                found)
      ;; a word with neither is the name of a program or an argument
      (re-find #"/|\.\w{1,8}$" word) (recur more folder (conj found [folder (str/replace word #"[.,]+$" "")]))
      :else (recur more folder found))))

;; --- their records --------------------------------------------------------------

(defn claude-says?
  "Whether a line of Claude Code may hold something, without taking it apart: most of a long
  session is what tools answered."
  [line]
  (or (str/includes? line "\"type\":\"tool_use\"")
      (boolean (re-find #"^\{\"type\":\"(ai-title|custom-title|pr-link)\"" line))
      (and (< (count line) 20000) (str/includes? line "\"type\":\"user\"") (str/includes? line "\"cwd\""))))

(defn claude
  "A fact from a line of Claude Code, or nil."
  [{:keys [type message cwd gitBranch timestamp aiTitle customTitle prRepository prNumber]}]
  (case type
    "ai-title"     (when aiTitle {:title aiTitle})
    "custom-title" (when customTitle {:title customTitle})
    "pr-link"      (when (and prRepository prNumber) {:pr [prRepository prNumber]})
    ("user" "assistant")
    (let [content (:content message)]
      (merge (when timestamp {:at timestamp})
             (when cwd {:cwd cwd})
             (when (and gitBranch (not= "HEAD" gitBranch)) {:branch gitBranch})
             (when (and (= "assistant" type) (:model message)) {:model (:model message)})
             (when (sequential? content)
               (all-of (for [{:keys [type name input]} content :when (= "tool_use" type)] (did name input))))))
    nil))

(defn antigravity
  "A fact from a line of a transcript of Antigravity, or nil. `plain` reads a value, as they are
  JSON in JSON."
  [{:keys [created_at model tool_calls]} plain]
  (when (or created_at (seq tool_calls))
    (merge (when created_at {:at created_at})
           (when model {:model model})
           (all-of (for [{:keys [name args]} tool_calls] (did name (update-vals args plain)))))))

;; --- to read, and never to log ----------------------------------------------------

(defn- short [text] (let [text (str/trim (str text))] (if (< 1200 (count text)) (str (subs text 0 1200) " …") text)))
(defn- said [who text] (when-not (str/blank? text) (str who ": " (short text))))
(defn- called [tool input] (str "> " tool " " (short (or (some input [:description :file_path :path :Path :toolSummary :command :CommandLine :query :pattern]) ""))))

(defn claude-said [{:keys [type message isMeta]}]
  (let [content (:content message) who ({"user" "You" "assistant" "Claude"} type)]
    (when (and who (not isMeta))
      (if (string? content)
        (some-> (said who content) list)
        (keep (fn [{:keys [type text name input]}] (case type "text" (said who text) "tool_use" (called name input) nil)) content)))))

(defn opencode-said [type {:keys [text content]}]
  (case type
    "user"      (some-> (said "You" text) list)
    "assistant" (keep (fn [{:keys [type text name state]}] (case type "text" (said "OpenCode" text) "tool" (called name (let [i (:input state)] (if (map? i) i {}))) nil)) content)
    nil))

(defn antigravity-said [{:keys [type content tool_calls]} plain]
  (concat (case type "USER_INPUT" (some-> (said "You" content) list) "PLANNER_RESPONSE" (some-> (said "Antigravity" content) list) nil)
          (for [{:keys [name args]} tool_calls] (called name (update-vals args plain)))))

;; --- a session, from many facts --------------------------------------------------

(defn- touch [files [does path] n]
  (let [[before] (get files path)]
    (assoc files path [(if (and before (> (rank before) (rank does))) before does) n])))

(defn- fewer
  "Those edited, and then those of last."
  [files]
  (if (> (count files) (+ most 100))
    (into {} (take most) (sort-by (fn [[_ [does n]]] [(if (= "edited" does) 0 1) (- n)]) files))
    files))

(defn add
  "The session with a fact taken in. `resolve-path` gives the full path for a [folder path] that a tool
  named, and `found` those in a command that are there."
  [{:keys [n] :or {n 0} :as session} {:keys [at title cwd branch model pr touched commands]} resolve-path found]
  (let [cwd   (or cwd (:cwd session))
        new   (concat (for [[does p] touched :let [p (resolve-path cwd p)] :when p] [does p])
                      (for [[text folder] commands, p (found (paths-in text (or folder cwd)))] ["ran a command on" p]))]
    (cond-> (assoc session :n (+ n (count new)))
      title     (assoc :title title)
      cwd       (assoc :cwd cwd)
      branch    (assoc :branch branch)
      model     (assoc :model model)
      at        (-> (update :started #(if % (min % at) at)) (update :active #(max (or % 0) at)))
      pr        (update :prs (fnil conj #{}) pr)
      (seq new) (assoc :files (fewer (reduce (fn [files [i t]] (touch files t (+ n i))) (:files session {}) (map-indexed vector new)))
                       ;; what it has in hand, for following it
                       :now   (peek (vec new))))))
