(ns akashi.emacs-test
  "What is open in Emacs, first made up and then of a real one that nobody sees."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            ["process" :as process]
            [akashi.contents :as contents]
            [akashi.desktop :as desktop]
            [akashi.emacs :as emacs]
            [akashi.event :as event]
            [akashi.main.emacs :as live]
            [akashi.main.session :as session]
            [akashi.main.store :as store]
            [akashi.projection :as projection]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(defn- leaf [n buffer edges & [selected]] {:window n :buffer buffer :edges edges :selected (boolean selected)})

(def ^:private answer
  {:pid 7 :started 100 :version "31.1"
   :frames [{:id 3 :xid nil :tty "/dev/pts/4" :terminal true :visible true :focused false
             :tree (leaf 9 "mail from Kim" [0 0 80 24] true)}
            {:id 2 :xid "42" :tty nil :terminal false :visible true :focused true
             :tree {:below false :edges [0 0 100 40]
                    :parts [(leaf 1 "core.clj" [0 0 75 40] true)
                            {:below true :edges [75 0 100 40]
                             :parts [(leaf 4 "*shell*" [75 0 100 10]) (leaf 5 "core.clj" [75 10 100 40])]}]}}]
   :buffers [{:name "core.clj" :file "/code/core.clj" :folder "/code" :mode "clojure-mode" :modified true :size 10}
             {:name "core.clj<2>" :file "/code/core.clj" :folder "/code" :mode "clojure-mode" :size 10}
             {:name "secret.txt" :file "/private/secret.txt" :folder "/private" :mode "text-mode" :size 3}
             {:name "mail from Kim" :folder "/code" :mode "message-mode" :size 5}
             {:name "code" :folder "/code" :mode "dired-mode" :size 5}
             {:name "*shell*" :folder "/code" :mode "shell-mode" :pid 8 :size 1}]})

(def ^:private known
  {:path-id    {"/code/core.clj" "file:/code/core.clj" "/code" "file:/code"}
   :process-id {7 "process:7" 8 "process:8"}
   :window-id  {42 "window:42"}
   :client-id  {"/dev/pts/4" "process:9"}
   :number     hash
   :added?     #(str/starts-with? % "/code")})

(def ^:private open (emacs/state answer known))

(defn- recorded [live settled] (map #(apply store/snapshot %) (emacs/resources live settled known)))

(deftest frames-are-like-workspaces
  (let [[two three] (:all open)
        [_ _ _ mail] (:buffers open)]
    (is (= ["Frame 2" "Frame 3"] (map :name (:all open))) "in order")
    (is (= [["core.clj" 75] ["splitv" 25]]
           (map (juxt #(or (:title %) (:layout %)) :share) (:parts (:tiled two)))))
    (is (= [1 4 5] (map :window (desktop/windows two))))
    (is (= [true nil nil] (map :focused? (desktop/windows two))))
    (is (:terminal? three))
    (is (= [nil nil true nil nil nil] (map :elsewhere? (:buffers open))) "only what has a file somewhere else")
    (is (apply distinct? (map :id (:buffers open))))
    (is (= [true nil nil true nil true] (map :shown? (:buffers open))))
    (is (= [(:id two) (:id (first (:buffers open))) (:id (last (:buffers open)))]
           (emacs/resources-of open (:id two))) "the frame and each buffer once")
    (is (= [(:id mail)] (emacs/resources-of open (:id mail))))
    (is (nil? (emacs/resources-of open "workspace:1")))))

(deftest only-what-is-about-the-graph-is-recorded
  (let [settled (-> {} (emacs/settle open 0) (emacs/settle open emacs/patience-ms))
        found   (recorded open settled)]
    (doseq [r found]
      (is (event/check {:event/seq 1 :event/at 1 :event/source :emacs :event/type :resource/observed :event/data r})))
    (is (= ["core.clj" "code" "shell" "Frame 2" "Frame 3"] (map :resource/label found)))
    (is (not (re-find #"Kim|secret|private" (pr-str found))) "names are not")
    (is (not (re-find #"Kim|secret" (pr-str (map :id (:buffers open))))) "nor are they in ids, which a command would log")
    (is (= #{["visits" "file:/code/core.clj"] ["open in" "process:7"]} (:edges (first found))))
    (is (= #{["frame of" "process:7"] ["opened by" "process:9"]} (:edges (last found))))
    (is (contains? (:edges (nth found 3)) ["shown in" "window:42"]))
    (is (= 2 (count (filter (comp #{"shows"} first) (:edges (nth found 3))))) "each once")

    (testing "and it can be seen again"
      (let [db (projection/replay projection/empty-db
                                  (map-indexed (fn [n r] {:event/seq n :event/at 1 :event/source :emacs
                                                          :event/type :resource/observed :event/data r})
                                               (cons (store/snapshot "file:/code/core.clj" :file "core.clj" {} []) found)))
            {:keys [all buffers]} (contents/emacs db)]
        (is (= ["Frame 2" "Frame 3"] (map :name all)))
        (is (= ["core.clj" "shell" "core.clj"] (map :title (desktop/windows (first all)))))
        (is (= ["message"] (map :title (desktop/windows (second all)))))
        (is (= (map :id (desktop/windows (first (:all open)))) (map :id (desktop/windows (first all)))))
        (is (= 1 (count (filter :modified? buffers))))
        (is (= ["visits"] (map :rel (:links (contents/of-window db (:id (first (:buffers open)))))))
            "that it is open in Emacs, and where, the map shows")
        (is (nil? (contents/emacs projection/empty-db)))))))

(deftest a-glance-is-not-recorded
  (let [glance  (update-in answer [:frames 0 :tree] assoc :buffer "core.clj")
        glance  (emacs/state glance known)
        before  (-> {} (emacs/settle open 0) (emacs/settle open 10000))
        at      (fn [settled live] (recorded live settled))]
    (is (empty? (at (emacs/settle {} open 0) open)) "not until it has been there a while")
    (let [during (emacs/settle before glance 13000)]
      (is (= (at before open) (at during glance)) "still as it was")
      (is (= (at before open) (at (emacs/settle during open 16000) open)))
      (is (not= (at before open) (at (emacs/settle during glance 23000) glance)) "unless it stays"))
    (testing "after a restart it goes on from what was recorded"
      (let [again (emacs/settle (emacs/recorded (at before open)) open 99999999)]
        (is (= (at before open) (at again open)))))))

(deftest what-a-window-may-ask
  (rf/reg-fx :emacs/act (fn [args] (swap! db/app-db assoc ::asked args)))
  (let [asked  (fn [event]
                 (reset! db/app-db (assoc session/initial-db :emacs open))
                 (rf/dispatch-sync event)
                 (or (::asked @db/app-db) (some? (:toast @db/app-db))))
        [frame] (:all open)
        pane   (:id (second (desktop/windows frame)))
        mail   (:id (nth (:buffers open) 3))]
    (is (= ["go" nil 4] (asked [:emacs/go pane])))
    (is (= ["right" nil 4] (asked [:emacs/split pane :right])))
    (is (false? (asked [:emacs/split pane "(kill-emacs)"])))
    (is (= ["unsplit" nil 4] (asked [:emacs/unsplit pane])))
    (is (= ["show" "mail from Kim" 4] (asked [:emacs/show mail pane])))
    (is (= ["show" "mail from Kim" nil] (asked [:emacs/show mail])))
    (is (true? (asked [:emacs/show mail "gone"])))
    (is (true? (asked [:emacs/show "(kill-emacs)" pane])))
    (is (not (session/from-windows :emacs/seen)))))

;; --- a real one --------------------------------------------------------------

(def ^:private installed? (zero? (.-status (cp/spawnSync "sh" #js ["-c" "command -v emacs && command -v emacsclient"]))))

(deftest with-a-real-emacs
  (async done
    (if-not installed?
      (do (println "Skipped: Emacs is not installed") (done))
      (let [dir    (fs/realpathSync (fs/mkdtempSync (path/join (os/homedir) ".akashi-test-")))
            file   (path/join dir "odd \"näme\" \\ 1.txt")
            before (.. process -env -EMACS_SOCKET_NAME)
            socket (str "akashi-test-" (.-pid process))
            run    (fn [form] (str (.-stdout (cp/spawnSync "emacsclient" #js ["--eval" form] #js {:timeout 5000}))))
            look   #(.then (live/look!) (fn [_] (:live @@#'live/state)))
            by     (fn [live text] (some #(when (= text (:name %)) %) (:buffers live)))
            fails  (fn [promise] (.then promise (constantly nil) ex-message))]
        (fs/writeFileSync file "one\n")
        (set! (.. process -env -EMACS_SOCKET_NAME) socket)
        (cp/spawnSync "emacs" #js ["-Q" (str "--daemon=" socket)] #js {:timeout 20000})
        (run (str "(progn (find-file-noselect " (pr-str file) ") (get-buffer-create \"*a* \\\"b\\\"\") nil)"))
        (-> (look)
            (.then (fn [live]
                     (is (empty? (:all live)) "a daemon's own frame is not one")
                     (is (= file (:file (by live (path/basename file)))))
                     (is (by live "*a* \"b\""))
                     (run (str "(with-current-buffer " (pr-str (path/basename file)) " (insert \"zero \") nil)"))
                     (look)))
            (.then (fn [live]
                     (is (:modified? (by live (path/basename file))))
                     (fails (live/act! "close" (path/basename file)))))
            (.then (fn [said]
                     (is (str/includes? (str said) "unsaved changes"))
                     (live/act! "save" (path/basename file))))
            (.then (fn [_]
                     (is (= "zero one\n" (fs/readFileSync file "utf8")))
                     (run (str "(with-current-buffer " (pr-str (path/basename file)) " (insert \"x\") nil)"))
                     (fs/writeFileSync file "from elsewhere\n")
                     (fails (live/act! "save" (path/basename file)))))
            (.then (fn [said]
                     (is (str/includes? (str said) "Do it there") "it never answers for you")
                     (is (= "from elsewhere\n" (fs/readFileSync file "utf8")))
                     (fails (live/act! "go" nil 12345))))
            (.then (fn [said]
                     (is (str/includes? (str said) "no longer open"))
                     (live/act! "close" "*a* \"b\"")))
            (.then look)
            (.then (fn [live] (is (nil? (by live "*a* \"b\"")))))
            (.catch (fn [e] (is (nil? e))))
            (.then (fn []
                     (run "(let (kill-emacs-hook) (kill-emacs))")
                     (if before
                       (set! (.. process -env -EMACS_SOCKET_NAME) before)
                       (js-delete (.-env process) "EMACS_SOCKET_NAME"))
                     ;; Emacs may save something there until it has ended
                     (fs/rmSync dir #js {:recursive true :force true :maxRetries 10})
                     (done))))))))

(deftest while-emacs-is-in-the-middle-of-something
  (async done
    (if-not (and installed? (zero? (.-status (cp/spawnSync "sh" #js ["-c" "command -v script"]))))
      (do (println "Skipped: Emacs is not installed") (done))
      (let [before (.. process -env -EMACS_SOCKET_NAME)
            socket (str "akashi-busy-" (.-pid process))
            run    (fn [form] (str/trim (str (.-stdout (cp/spawnSync "emacsclient" #js ["--eval" form] #js {:timeout 5000})))))
            wait   (fn [ms] (js/Promise. (fn [resolve] (js/setTimeout resolve ms))))
            frame  "(seq-find (lambda (f) (frame-parameter f 'tty)) (frame-list))"
            look   #(.then (live/look!) (fn [_] (:live @@#'live/state)))]
        (set! (.. process -env -EMACS_SOCKET_NAME) socket)
        (cp/spawnSync "emacs" #js ["-Q" (str "--daemon=" socket)] #js {:timeout 20000})
        (let [terminal (cp/spawn "script" #js ["-qfc" "stty rows 40 cols 120; TERM=xterm emacsclient -t" "/dev/null"]
                                 #js {:stdio #js ["pipe" "ignore" "ignore"]})]
          (-> (wait 1500)
              (.then (fn [] (run "(progn (run-with-timer 0 nil (lambda () (read-from-minibuffer \"x \"))) nil)") (wait 500)))
              (.then (fn []
                       (is (= "t" (run (str "(window-minibuffer-p (frame-selected-window " frame "))"))))
                       (live/act! "open" nil nil "/etc/hosts")))
              (.then (fn []
                       (is (= "((t nil) (nil t))"
                              (run (str "(mapcar (lambda (w) (list (window-minibuffer-p w) (equal \"hosts\" (buffer-name (window-buffer w)))))"
                                        " (sort (window-list " frame " t) (lambda (a _) (window-minibuffer-p a))))")))
                           "a file goes to a window, not to where you are asked something")
                       (run "(let ((b (get-buffer-create \"run\"))) (start-process \"p\" b \"sleep\" \"30\") (with-current-buffer b (add-hook 'kill-buffer-query-functions #'ignore nil t)) nil)")
                       (.then (live/act! "close" "run") (constantly nil) ex-message)))
              (.then (fn [said]
                       (is (str/includes? (str said) "kept it open"))
                       (is (= "t" (run "(process-query-on-exit-flag (get-process \"p\"))")) "and still asks when you quit")
                       ;; as in versions before 31, and with a folder that is far away
                       (run (str "(progn (fmakunbound 'frame-id) (with-current-buffer \"hosts\""
                                 " (setq default-directory \"/ssh:nowhere.invalid:~/\")) nil)"))
                       (look)))
              (.then (fn [{:keys [all buffers]}]
                       (let [hosts (some #(when (= "hosts" (:name %)) %) buffers)]
                         (is (= 1 (count all)))
                         (is (re-matches #"Frame \d+" (:name (first all))))
                         (is (:file hosts))
                         (is (nil? (:folder hosts))))
                       (is (:runs? (some #(when (= "run" (:name %)) %) buffers)))))
              (.catch (fn [e] (is (nil? e))))
              (.then (fn []
                       (run "(let (kill-emacs-hook) (kill-emacs))")
                       (.kill terminal)
                       (if before
                         (set! (.. process -env -EMACS_SOCKET_NAME) before)
                         (js-delete (.-env process) "EMACS_SOCKET_NAME"))
                       (done)))))))))
