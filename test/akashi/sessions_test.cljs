(ns akashi.sessions-test
  "What agents leave behind, made up here in the formats that they write."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["node:sqlite" :refer [DatabaseSync]]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.sessions :as main]
            [akashi.main.store :as store]
            [akashi.sessions :as sessions]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(deftest paths-in-a-command
  (is (= [["/w" "src/a.clj"] ["/w" "b.md"]] (sessions/paths-in "sed -n 1,9p src/a.clj | grep x b.md" "/w")))
  (is (= [["/r" "a.clj"] ["/r/sub" "b.clj"]] (sessions/paths-in "cd /r && cat a.clj; cd sub; cat b.clj" "/w")) "follows cd")
  (is (= [[nil "a.clj"]] (sessions/paths-in "cd $X && cat a.clj" "/w")) "no guess where that is")
  (is (= [["/w" "/r/a.clj"]] (sessions/paths-in "cat '/r/a.clj'." "/w"))))

(deftest commits-in-a-command
  (is (= ["/w"] (sessions/commits-in "git add . && git commit -qm 'x y' && git commit --amend" "/w")))
  (is (= ["/r/sub" "/o"] (sessions/commits-in "cd /r/sub; git -c user.name='A B' commit -m x; git -C /o commit" "/w")))
  (is (= [] (sessions/commits-in "git log; git cat-file commit HEAD; git commit-tree x; cd $X && git commit" "/w"))))

(deftest what-a-command-did-shows-once-it-ended
  (let [disk {:resolve-path (fn [_ p] p) :found (fn [all] (map second all)) :changed? (fn [p from to] (and (= "/b.clj" p) (<= from 15 to)))}
        add  (fn [s fact] (sessions/add s fact disk))
        ran  (add {} {:at 10 :cwd "/w" :commands [{:text "cat /a.clj; fix /b.clj; git commit SECRET" :id "t1"}]})
        does #(update-vals (:files %) first)]
    (is (= {"/a.clj" "ran a command on" "/b.clj" "ran a command on"} (does ran)))
    (is (not (str/includes? (pr-str ran) "SECRET")) "nor is the command kept")
    (is (= ran (add ran {:ended [["other" 20]]})))
    (let [over (add ran {:ended [["t1" 20]]})]
      (is (= {"/a.clj" "ran a command on" "/b.clj" "edited"} (does over)))
      (is (= [["/w" 10 20]] (:made over)))
      (is (= [] (:open over)))
      (is (= over (add over {:ended [["t1" 30]]})) "once"))
    (is (= "ran a command on" (get (does (add ran {:ended [["t1" 12]]})) "/b.clj")) "changed later, by something else")
    (is (= "edited" (get (does (add ran {:at 20 :ended [[:all 20]]})) "/b.clj")))
    (is (= "edited" (get (does (add {} {:at 10 :commands [{:text "x /b.clj" :ended 20}]})) "/b.clj")))))

(deftest when-a-tool-ended
  (is (= [["toolu_1" "2027-01-01T10:00:00.000Z"]]
         (sessions/claude-ended "{\"type\":\"user\",\"message\":{\"content\":[{\"tool_use_id\":\"toolu_1\",\"type\":\"tool_result\",\"content\":\"x\"}]},\"timestamp\":\"2027-01-01T10:00:00.000Z\"}")))
  (is (nil? (sessions/claude-ended "{\"type\":\"user\"}"))))

(deftest what-a-tool-did
  (is (= {:touched [["read" "/a"]]} (sessions/did "Read" {:file_path "/a"}) (sessions/did "read" {:path "/a"}) (sessions/did "read_file" {:Path "/a"})))
  (is (= {:touched [["edited" "a.clj"] ["edited" "b c.clj"]]}
         (sessions/did "patch" {:patchText "*** Begin Patch\n*** Update File: a.clj\n@@\n-x\n+*** y\n*** Add File: b c.clj\n+z\n*** End Patch"})))
  (is (= {:commands [{:text "ls" :folder "/w"}]} (sessions/did "shell" {:command "ls" :workdir "/w"})))
  (is (nil? (sessions/did "WebSearch" {:query "x"})))
  (is (nil? (sessions/did "Read" {:file_path 1})) "whatever a model makes up"))

(deftest what-says-more-wins-and-there-is-an-end
  (let [add  (fn [s touched] (sessions/add s {:touched touched} {:resolve-path (fn [_ p] p) :found (constantly []) :changed? (constantly false)}))
        s    (-> {} (add [["edited" "/a"]]) (add [["read" "/a"] ["read" "/b"]]))
        many (reduce #(add %1 [["read" (str "/f" %2)]]) s (range 1000))]
    (is (= {"/a" "edited" "/b" "read"} (update-vals (:files s) first)))
    (is (= ["read" "/b"] (:now s)))
    (is (<= sessions/most (count (:files many)) (+ 100 sessions/most)))
    (is (= "edited" (first (get-in many [:files "/a"]))) "edits are kept")))

(defn- write! [& parts] (let [file (apply path/join (butlast parts))] (fs/mkdirSync (path/dirname file) #js {:recursive true}) (fs/writeFileSync file (last parts)) file))
(defn- line [m] (str (js/JSON.stringify (clj->js m)) "\n"))
(defn- call [cwd tool input]
  (line {:type "assistant" :cwd cwd :gitBranch "topic" :timestamp "2027-01-01T10:00:00.000Z"
         :message {:model "some-model" :content [{:type "text" :text "SECRET"} {:type "tool_use" :name tool :input input}]}}))
(defn- git! [dir & args] (cp/execFileSync "git" (clj->js (into ["-C" dir "-c" "user.name=T" "-c" "user.email=t@example.com"] args)) #js {:stdio "ignore"}))
(defn- links [id rel] (set (keep (fn [[r to]] (when (= r rel) to)) (:edges (store/resource id)))))
(defn- attr [id k] (get-in (store/resource id) [:attrs k]))

(deftest sessions-on-the-graph
  (async done
    (let [root   (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-")))
          p      (fn [& more] (apply path/join root more))
          file   (fn [& more] (str "file:" (apply p more)))
          log    (p "log")
          repo   (p "code" "app")
          where  {:claude (p "claude") :opencode (p "opencode.db") :antigravity [(p "anti")]}
          a      "session:claude:a", helper "session:claude:a/agent-1", o "session:opencode:o", g "session:antigravity:g"
          hands  (atom []) poll!  #(main/poll! (fn [x] (swap! hands into x)) where)
          record (write! root "claude/projects/x/a.jsonl"
                         (str (call repo "Read" {:file_path (p "code/app/a.clj")})
                              (line {:type "ai-title" :aiTitle "Fix it"})
                              (line {:type "pr-link" :prRepository "Some/One" :prNumber 7})
                              "not json\n"))]
      (fs/mkdirSync log)
      (write! root "code/app/a.clj" "a") (write! root "code/app/b.clj" "b") (write! root "elsewhere/c.clj" "c")
      (git! repo "init" "-q" "-b" "main") (git! repo "add" ".") (git! repo "commit" "-q" "-m" "One")
      (git! repo "worktree" "add" "-q" (p "trees/topic") "-b" "topic")
      (write! root "claude/projects/x/a/subagents/agent-1.meta.json" (line {:description "Look around"}))
      (write! root "claude/projects/x/a/subagents/agent-1.jsonl"
              (str (call (p "trees/topic") "Bash" {:command "cat b.clj gone.clj && cat ../../elsewhere/c.clj"})
                   (call (p "trees/topic") "Edit" {:file_path (p "trees/topic/a.clj") :old_string "SECRET" :new_string "SECRET"})))
      (write! root "anti/brain/g/.system_generated/logs/transcript.jsonl"
              (line {:created_at "2027-01-01T10:00:00Z" :type "PLANNER_RESPONSE" :content "SECRET"
                     :tool_calls [{:name "write_file" :args {:Path (js/JSON.stringify (p "code/app/b.clj")) :Content "\"SECRET\""}}]}))
      (let [db (DatabaseSync. (p "anti/conversation_summaries.db"))]
        (.exec db "create table conversation_summaries (conversation_id text, title text, workspace_uris text, last_modified_time text, status text, has_waiting_steps integer, parent_conversation_id text)")
        (.run (.prepare db "insert into conversation_summaries values ('g', 'Third', ?, '2027-01-01 10:00:00+00:00', 'CASCADE_RUN_STATUS_IDLE', 1, '')") (str "[\"file://" repo "\"]"))
        (.close db))
      (let [db (DatabaseSync. (p "opencode.db")) now (js/Date.now)]
        (.exec db "create table session_v2 (id text, project_id text, parent_id text, directory text, title text, model text, time_created integer, time_updated integer, time_busy integer, time_idle integer);
                   create table session_message (session_id text, type text, seq integer, time_created integer, time_updated integer, data text)")
        (.run (.prepare db "insert into session_v2 values ('o', 'global', null, ?, 'Second', '{\"id\":\"m\"}', ?, ?, ?, null)") repo now now now)
        (.run (.prepare db "insert into session_message values ('o', 'assistant', 1, ?, ?, ?)") now now
              (js/JSON.stringify (clj->js {:content [{:type "text" :text "SECRET"}
                                                     {:type "tool" :name "patch" :state {:input {:patchText "*** Update File: a.clj\n+SECRET"}}}]})))
        (.close db))
      (store/open! (p "journal"))
      (store/emit! :user [[:workspace/root-added {:path (p "code")}]])
      (main/open! log)
      (-> (poll!)
          (.then (fn []
                   (is (= "Fix it" (:resource/label (store/resource a))))
                   (is (= ["topic" "some-model" nil] (map #(attr a %) [:session/branch :session/model :session/state])))
                   (is (= #{(file "code/app/a.clj")} (links a "read")))
                   (is (= #{(file "code/app")} (links a "works in")))
                   (is (= #{"pr:some/one#7"} (links a "works on")))
                   (testing "a helper in a worktree that isn't in a folder you added"
                     (is (= "Look around" (:resource/label (store/resource helper))))
                     (is (= #{a} (links helper "started by")))
                     (is (= #{(file "code/app")} (links helper "works in")))
                     (is (= #{(file "code/app/a.clj")} (links helper "edited a copy of")))
                     (is (= #{(file "code/app/b.clj")} (links helper "ran a command on")) "only what is there, in such a folder"))
                   (is (= ["Second" "working" "m"] [(:resource/label (store/resource o)) (attr o :session/state) (attr o :session/model)]))
                   (is (= #{(file "code/app/a.clj")} (links o "edited")))
                   (main/hooked! "opencode" "o" "permission.asked")
                   (main/hooked! "opencode" "o" "session.tool.success")
                   (poll!)))
          (.then (fn []
                   (is (= "waiting" (attr o :session/state)) "also while another tool of it goes on")
                   (main/hooked! "opencode" "o" "permission.replied")
                   (poll!)))
          (.then (fn []
                   (is (= "working" (attr o :session/state)))
                   (is (= [] @hands) "what is past isn't in hand")
                   (is (str/includes? (main/inspect (store/resource a)) "SECRET") "the inspector may show it")
                   (is (= {:text "a" :read-only "a copy in a worktree" :copy (p "trees/topic/a.clj")} (main/look-at (p "trees/topic/a.clj"))))
                   (is (thrown? js/Error (main/look-at (p "elsewhere/c.clj"))))
                   (is (= "waiting" (attr g :session/state)))
                   (is (= #{(file "code/app/b.clj")} (links g "edited")))
                   (fs/appendFileSync record (str (call repo "Edit" {:file_path (p "code/app/b.clj")}) "{\"type\":\"assist"))
                   (poll!)))
          (.then (fn []
                   (is (= #{(file "code/app/b.clj")} (links a "edited")) "only what was added is read")
                   (is (= [[a [[(file "code/app/b.clj") nil]]]] @hands))
                   (main/save!) (main/open! log)
                   (let [before (count (store/log))]
                     (.then (poll!) #(is (= before (count (store/log))) "nothing new after a restart")))))
          (.then (fn []
                   (is (not (str/includes? (pr-str (store/log)) "SECRET")) "what was said isn't in the log")
                   (is (not (str/includes? (str (fs/readFileSync (path/join log "sessions.json"))) "SECRET")))
                   (is (not (str/includes? (pr-str (store/log)) "elsewhere")) "nor what is in no folder of yours")))
          (.catch #(is (nil? %)))
          (.finally (fn [] (store/close!) (main/open! log) (fs/rmSync root #js {:recursive true :force true}) (done)))))))
