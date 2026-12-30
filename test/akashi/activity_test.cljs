(ns akashi.activity-test
  "What you do and what that led to, first made up and then with a real Emacs."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["net" :as net]
            ["os" :as os]
            ["path" :as path]
            ["process" :as process]
            [akashi.activity :as activity]
            [akashi.event :as event]
            [akashi.main.activity :as recorder]
            [akashi.main.emacs :as emacs]
            [akashi.main.session :as session]
            [akashi.main.store :as store]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]
            [re-frame.core :as rf]
            [re-frame.db :as db]
            [shadow.resource :as rc]))

(def ^:private names
  (activity/keymap "keycode  38 = a A a A\nkeycode  39 = s S\nkeycode  61 = slash question\nkeycode  65 = space NoSymbol\nkeycode 37 = Control_L\nkeycode 50 = Shift_L\nkeycode 133 = Super_L\nkeycode 71 = F5 F5\nkeycode 99 =\n"))

(defn- press
  "The keys told by presses (+) and releases (-) of codes."
  [& codes]
  (->> codes
       (mapcat (fn [c] [(if (pos? c) "EVENT type 13 (RawKeyPress)" "EVENT type 14 (RawKeyRelease)")
                        "    device: 3 (5)" (str "    detail: " (abs c)) "    valuators:"]))
       (reduce (fn [[state found] line]
                 (let [[state key] (activity/read-keys state names line)]
                   [state (cond-> found key (conj key))]))
               [{} []])
       second))

(deftest keys-are-read
  (is (= ["a" "?" "Ctrl+S" "Super+F5" "Space" "a"]
         (map activity/chord (press 38 -38 50 61 -61 -50 37 39 -39 -37 133 71 -71 -133 65 -65 38))))
  (is (= 1 (count (press 38 38 38 38))) "held down is one press")
  (is (= [{:key "a" :mods ["Super" "Ctrl"] :sign "a"}] (press 37 133 38)) "which types nothing")
  (is (= ["key 200"] (map :key (press 200)))))

(deftest i3-is-read
  (let [id #(str "window:" %)]
    (is (= {:what "shortcut" :key "2" :mods ["Super" "Shift"] :command "workspace 2"}
           (activity/of-i3 {:change "run" :binding {:symbol "2" :event_state_mask ["shift" "Mod4"] :command "workspace 2"}} id)))
    (is (= {:what "focus" :window "window:7" :class "Emacs"}
           (activity/of-i3 {:change "focus" :container {:window 7 :name "secret" :window_properties {:class "Emacs" :title "secret"}}} id))
        "without its title")
    (is (nil? (activity/of-i3 {:change "title" :container {:window 7}} id)))
    (is (= {:what "workspace" :desktop "2"} (activity/of-i3 {:change "focus" :current {:name "2"} :old {}} id)))))

(defn- numbered [& entries] (map-indexed (fn [n e] (assoc e :n n)) entries))
(defn- key-at [at key & mods]
  {:source :keys :what "key" :at at :key key :mods (vec mods) :sign (when (= 1 (count key)) key) :window "w1"})
(defn- command [at name keys & {:as more}]
  (merge {:source :emacs :what "command" :at at :command name :keys keys :window "w1"} more))

(defn- told [entries]
  (for [{:keys [steps]} (activity/chains entries (activity/causes entries))]
    (mapv (partial mapv #(or (:command %) (:desktop %) (:id %) (when (= :i3 (:source %)) (:what %)) (activity/chord %))) steps)))

(deftest one-thing-leads-to-another
  (testing "from a key all the way to a file, in different programs"
    (is (= [[["Ctrl+X" "Ctrl+S"] ["save-buffer"] ["file:/a"]]]
           (told (numbered (key-at 1000 "x" "Ctrl") (key-at 1200 "s" "Ctrl")
                           (command 1201 "save-buffer" "C-x C-s" :saves "file:/a")
                           {:source :graph :what "changed" :at 2500 :id "file:/a" :kind :file}
                           {:source :graph :what "changed" :at 2500 :id "file:/b" :kind :file})))))
  (testing "in whatever order they are told"
    (is (= [[["Super+2"] ["workspace 2"] ["2"]]]
           (told (numbered {:source :i3 :what "workspace" :at 995 :desktop "2"}
                           {:source :i3 :what "shortcut" :at 1000 :key "2" :mods ["Super"] :command "workspace 2"}
                           (key-at 1003 "2" "Super"))))))
  (testing "a program that opens after a while is a guess"
    (let [entries (numbered {:source :i3 :what "shortcut" :at 1000 :key "Return" :mods ["Super"] :command "exec term"}
                            {:source :i3 :what "new" :at 3000 :window "w9"})]
      (is (= [false] (map :sure? (get (activity/causes entries) 1))))))
  (testing "but not what only happens to be near"
    (is (empty? (told (numbered (key-at 1000 "x" "Ctrl") (key-at 1100 "c")
                                (command 1200 "save-buffer" "C-x C-s"))))
        "other keys")
    (is (empty? (told (numbered (key-at 1000 "x" "Ctrl") (command 1001 "foo" "C-x" :window "w2")))) "another window")
    (is (empty? (told (numbered {:source :i3 :what "shortcut" :at 1000 :key "f" :mods ["Super"] :command "fullscreen"}
                                {:source :i3 :what "workspace" :at 1100 :desktop "2"}))) "i3 wasn't told to")
    (is (empty? (told (numbered (command 1000 "save-buffer" nil :saves "file:/a")
                                {:source :graph :what "changed" :at 9000 :id "file:/a" :kind :file}))) "too late"))
  (is (= ["SPC g s"]
         (keep :keys (filter #(seq (get (activity/causes (numbered (key-at 1 "space") (key-at 2 "g") (key-at 3 "s") (command 4 "magit-status" "SPC g s"))) (:n %)))
                             (numbered (key-at 1 "space") (key-at 2 "g") (key-at 3 "s") (command 4 "magit-status" "SPC g s")))))
      "a leader key"))

(defn- causes-in [& entries] (update-vals (activity/causes (apply numbered entries)) (partial mapv :from)))

(deftest quick-hands-are-followed
  (let [shortcut (fn [at] {:source :i3 :what "shortcut" :at at :key "j" :mods ["Super"] :command "focus down"})]
    (is (= {1 [0] 3 [2]} (causes-in (key-at 1000 "j" "Super") (shortcut 1002) (key-at 1200 "j" "Super") (shortcut 1202)))
        "each to its own key")
    (is (= {0 [1] 2 [3]} (causes-in (shortcut 1000) (key-at 1003 "j" "Super") (shortcut 1200) (key-at 1203 "j" "Super")))
        "also when the key is told last"))
  (is (= {1 [0]} (causes-in (key-at 1000 "Return") (command 1001 "newline" "RET") (key-at 1045 "a"))) "typing on right away")
  (is (= {1 [0] 3 [2]} (causes-in (key-at 1000 "n" "Ctrl") (command 1001 "next-line" "C-n")
                                  (key-at 1050 "n" "Ctrl") (command 1051 "next-line" "C-n"))))
  (is (= {2 [0 1]} (causes-in (key-at 1000 "x" "Ctrl") (key-at 1103 "s" "Ctrl") (command 1100 "save-buffer" "C-x C-s"))))
  (is (= {1 [0]} (causes-in (assoc (key-at 1000 "s" "Ctrl" "Shift") :sign "S") (command 1001 "x" "C-S-s")))))

(defn- numbered-all [total]
  (apply numbered (mapcat (fn [i] (let [at (* i 400)]
                                    [(key-at at "x" "Ctrl") (key-at (+ at 100) "s" "Ctrl") (command (+ at 101) "save-buffer" "C-x C-s")
                                     (key-at (+ at 200) "a")]))
                          (range (/ total 4)))))

(deftest typing-fast-stays-cheap
  (let [entries (numbered-all 1500)
        start   (js/performance.now)
        causes  (activity/causes entries)
        _       (count (activity/chains entries causes))
        took    (- (js/performance.now) start)]
    (is (= 375 (count (filter seq (vals causes)))))
    (is (< took 400) "or the windows would lag behind")
    (println "Causes of 1500 entries took" (js/Math.round took) "ms")))

(def ^:private setup
  {:layers   [{:name "git" :dir "/e/layers/+source-control/git/" :asked true}
              {:name "idle" :dir "/e/layers/+tools/idle/" :asked true}
              {:name "checks" :dir "/e/layers/+tools/checks/"}
              {:name "mine" :dir "/home/me/layers/mine/" :own true}]
   :packages {"magit" {:layers ["git"] :loaded true} "sleepy" {:layers ["idle"] :loaded false}
              "flycheck" {:layers ["checks"] :loaded true}}})

(def ^:private used
  (reduce activity/count-in activity/no-use
          (concat (repeat 3 (command 5 "magit-status" "SPC g s"))
                  [(command 6 "my-thing" nil) {:source :emacs :what "command" :command "self-insert-command" :typed 40 :at 7}
                   {:source :emacs :what "origin" :command "magit-status" :file "/e/elpa/31.1/develop/magit-20260907.1411/magit-status.elc" :at 8}
                   {:source :emacs :what "origin" :command "my-thing" :file "/home/me/layers/mine/funcs.el" :at 8}]
                  (mapcat (fn [t] [{:source :i3 :what "workspace" :desktop "2" :at t}
                                   {:source :i3 :what "shortcut" :key "2" :mods ["Super"] :command "workspace 2" :at (+ t 3)}])
                          [1000 2000 3000]))))

(deftest where-a-command-comes-from
  (is (= {:layer "git" :package "magit"} (activity/origin setup "/e/elpa/31.1/develop/magit-20260907.1411/magit-status.elc")))
  (is (= {:layer "mine"} (activity/origin setup "/home/me/layers/mine/funcs.el")))
  (is (= {:package "other"} (activity/origin setup "/e/elpa/31.1/develop/other-1.2/x.el")))
  (is (= {} (activity/origin setup "/usr/share/emacs/lisp/files.elc")))
  (is (nil? (activity/origin setup nil))))

(deftest what-is-used
  (let [{:keys [total layers]} (activity/report used setup)]
    (is (= 4 total) "typing isn't using")
    (is (= {"git" "used" "idle" "asleep" "checks" "loaded" "mine" "used"} (into {} (map (juxt :name :state)) layers)))
    (is (= [{:name "magit-status" :n 3 :keys ["SPC g s"] :package "magit"}] (:commands (first layers)))))
  (let [found (map #(apply store/snapshot %) (activity/resources used setup))
        by    (into {} (map (juxt :resource/id identity)) found)]
    (doseq [r found]
      (is (event/check {:event/seq 1 :event/at 1 :event/source :activity :event/type :resource/observed :event/data r})))
    (is (= #{["runs" "command:magit-status"]} (:edges (by "shortcut:emacs:magit-status:SPC g s"))))
    (is (= #{["comes from" "elisp:magit"]} (:edges (by "command:magit-status"))))
    (is (= #{["part of" "layer:git"]} (:edges (by "elisp:magit"))))
    (is (= #{["goes to" "desktop:2"]} (:edges (by "shortcut:i3:Super+2"))))
    (is (nil? (by "command:my-thing")) "once says little")))

(deftest recording-is-up-to-you
  (rf/reg-fx :activity/record (fn [_]))
  (reset! db/app-db session/initial-db)
  (is (not (get-in @db/app-db [:recording :on?])) "off until you ask for it")
  (rf/dispatch-sync [:activity/record "yes"])
  (is (not (get-in @db/app-db [:recording :on?])))
  (rf/dispatch-sync [:activity/record true])
  (is (get-in @db/app-db [:recording :on?]))
  (rf/dispatch-sync [:activity/seen [(assoc (key-at 1 "a") :n 1) (assoc (command 400000 "x" nil) :n 2) (assoc (key-at 400001 "b") :n 3)] {:emacs? true}])
  (is (= [2 3] (keys (:activity @db/app-db))) "only the last minutes")
  (rf/dispatch-sync [:activity/forgotten])
  (is (= [2] (keys (:activity @db/app-db))))
  (is (not (session/from-windows :activity/seen))))

;; --- a real Emacs ------------------------------------------------------------

(defn- later [ms f] (js/setTimeout f ms))

(deftest nothing-is-heard-after-the-end
  (async done
    (let [heard (atom [])
          end!  (@#'recorder/child! "sh" ["-c" "trap 'echo late; exit' TERM; echo first; while :; do sleep .05; done"]
                                    #(swap! heard conj %))]
      (later 300 end!)
      (later 700 #(do (is (= ["first"] @heard)) (done))))))

(deftest recordings-do-not-outstay-their-time
  (async done
    (let [dir   (fs/mkdtempSync (path/join (os/tmpdir) "akashi-activity-"))
          state @#'recorder/state before @state
          today (@#'recorder/day (js/Date.now))
          line  (str (js/JSON.stringify #js {:source "emacs" :what "command" :command "a" :at 1 :n 1}) "\n")
          used  #(get-in @state [:use :commands "a" :n])]
      (doseq [n ["keys-2020-01-01" "actions-2020-01-01" (str "keys-" today) (str "actions-" today)]]
        (fs/writeFileSync (path/join dir (str n ".jsonl")) line))
      (let [opened (recorder/open! dir (fn [_]))]
        (is (= #{(str "keys-" today ".jsonl") (str "actions-" today ".jsonl")} (set (fs/readdirSync dir)))
            "also while recording is off")
        ;; what happens while that is read counts, once
        (@#'recorder/take-in! :emacs {:what "command" :command "a"})
        (@#'recorder/flush!)
        (-> opened
            (.then (fn []
                     (is (= 2 (used)))
                     (is (= [] (:stops @state)))
                     (testing "one source that fails stops the others"
                       (let [env (.. process -env -XDG_RUNTIME_DIR)]
                         (set! (.. process -env -XDG_RUNTIME_DIR) (path/join dir "nowhere" "at" "all"))
                         (is (thrown? js/Error (recorder/start! nil)))
                         (is (= [] (:stops @state)))
                         (if env (set! (.. process -env -XDG_RUNTIME_DIR) env) (js-delete (.-env process) "XDG_RUNTIME_DIR"))))))
            (.catch #(is (nil? %)))
            (.then (fn []
                     (js/clearInterval (:cleaner @state))
                     (reset! state before)
                     (fs/rmSync dir #js {:recursive true :force true})
                     (done))))))))

(def ^:private installed? (zero? (.-status (cp/spawnSync "sh" #js ["-c" "command -v emacs && command -v emacsclient"]))))

(deftest the-hook-comes-and-goes
  (async done
    (if-not installed?
      (do (println "Skipped: Emacs is not installed") (done))
      (let [dir    (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-hook-")))
            name   (str "akashi-hook-" (.-pid process))
            before (.. process -env -EMACS_SOCKET_NAME)
            run    (fn [form] (str/trim (str (.-stdout (cp/spawnSync "emacsclient" #js ["--eval" form] #js {:timeout 5000})))))
            hooks  #(run "(list (memq 'akashi--before pre-command-hook) (memq 'akashi--after post-command-hook) (fboundp 'akashi--stop))")
            heard  (atom "")
            peer   (atom nil)
            server (net/createServer (fn [^js c] (reset! peer c) (.on c "error" (fn [_])) (.on c "data" #(swap! heard str %))))
            wait   (fn [ms] (js/Promise. (fn [resolve] (js/setTimeout resolve ms))))]
        (set! (.. process -env -EMACS_SOCKET_NAME) name)
        (cp/spawnSync "emacs" #js ["-Q" (str "--daemon=" name)] #js {:timeout 20000})
        (.listen server (path/join dir "s"))
        (-> (emacs/load! (rc/inline "akashi/main/emacs-watch.el") (path/join dir "s"))
            (.then (fn []
                     (is (str/includes? (hooks) "akashi--before"))
                     (run (str "(with-current-buffer (get-buffer-create \"näme \\x3fffc1\")"
                               " (dolist (c '(self-insert-command self-insert-command forward-char))"
                               " (let ((this-command c)) (akashi--before) (akashi--after))))"))
                     (wait 300)))
            (.then (fn []
                     (let [[typed moved] (map #(js->clj (js/JSON.parse %) :keywordize-keys true) (str/split-lines @heard))]
                       (is (= ["self-insert-command" 2] ((juxt :command :typed) typed)))
                       (is (= #{:what :command :typed :at} (set (keys typed))) "never what was typed")
                       (is (= ["forward-char" "näme "] ((juxt :command :buffer) moved))))
                     (is (= "nil" (run (rc/inline "akashi/main/emacs-setup.el"))) "this isn't Spacemacs")
                     (is (= "fine" (run (str "(let ((timer (seq-find (lambda (x) (equal 2 (decoded-time-second (decode-time (timer--time x) t))))"
                                             " timer-idle-list)) (hook (get-process \"akashi\")))"
                                             " (if (not timer) 'no-timer (set-process-sentinel hook #'ignore) (delete-process hook)"
                                             " (funcall (timer--function timer)) (akashi--stop) 'fine))")))
                         "its timer bears that the other side is gone")
                     (.destroy ^js @peer)
                     (wait 300)))
            (.then (fn [] (is (= "(nil nil nil)" (hooks)) "nothing stays behind")))
            (.catch (fn [e] (is (nil? e))))
            (.then (fn []
                     (run "(let (kill-emacs-hook) (kill-emacs))")
                     (if before
                       (set! (.. process -env -EMACS_SOCKET_NAME) before)
                       (js-delete (.-env process) "EMACS_SOCKET_NAME"))
                     (.close server)
                     (fs/rmSync dir #js {:recursive true :force true})
                     (done))))))))
