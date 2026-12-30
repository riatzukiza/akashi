(ns akashi.desktop-test
  "Workspaces, first on their own and then with a real i3 on a display nobody sees."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.desktop :as desktop]
            [akashi.event :as event]
            [akashi.main.i3 :as i3]
            [akashi.main.util :as util]
            [clojure.string :as str]
            [cljs.test :refer [async deftest is testing]]))

(defn- win [xid class & {:as more}]
  (merge {:id xid :window xid :type "con" :name (str "title " xid) :nodes [] :floating_nodes []
          :window_properties {:class class :instance class}} more))

(defn- con [layout percent & nodes]
  {:id 0 :type "con" :layout layout :percent percent :nodes nodes :floating_nodes []})

(defn- tree [& workspaces]
  {:nodes [{:name "__i3" :nodes [{:type "con" :nodes [{:type "workspace" :name "__i3_scratch" :nodes [(win 99 "hidden")]}]}]}
           {:name "eDP-1"
            :nodes [{:type "dockarea" :nodes [(win 98 "bar")]}
                    {:type "con" :focus [1] :nodes workspaces}]}]})

(defn- workspace [id name floating & nodes]
  {:id id :type "workspace" :name name :layout "splith" :nodes nodes
   :floating_nodes (map #(hash-map :type "floating_con" :nodes [%]) floating)})

(def ^:private live
  (-> (tree (workspace 1 "work" [(win 14 "calc")]
                       (win 11 "term" :percent 0.25)
                       (con "tabbed" 0.75 (win 12 "Akashi" :percent 0.5 :focused true)
                            (con "splitv" 0.5 (win 13 "web" :percent 1))))
            (workspace 2 "chat" [] (win 21 "term") ))
      (desktop/workspaces #(str "window:" %))
      (desktop/change-windows #(cond-> % (= 12 (:xid %)) (assoc :panel :reader)))))

(deftest the-tree-without-what-says-nothing
  (is (= ["work" "chat"] (map :name live)) "no scratchpad")
  (is (= [[true true] [false false]] (map (juxt :visible? :focused?) live)))
  (is (= [11 12 13 14] (map :xid (desktop/windows (first live)))) "no bars")
  (is (= "splith" (get-in live [0 :tiled :layout])))
  (is (= [25 75] (map :share (get-in live [0 :tiled :parts]))))
  (is (= [50 50] (map :share (get-in live [0 :tiled :parts 1 :parts]))) "not that of the container left out"))

(deftest what-is-remembered
  (let [saved (desktop/remember (first live))]
    (is (desktop/valid? [saved]))
    (is (desktop/valid? []))
    (is (not (desktop/valid? [saved saved])))
    (is (not (str/includes? (pr-str saved) "title")))
    (is (= #{:reader} (desktop/panels saved)))
    (is (desktop/same? (first live) saved))
    (is (not (desktop/same? (assoc (second live) :name "work") saved)))
    (is (desktop/valid? [(desktop/of-panels "a" #{}) (desktop/of-panels "b" #{:reader})
                         (desktop/of-panels "c" #{:reader :main})]))))

(deftest sizes-are-compared-on-their-own
  (let [saved   (desktop/remember (first live))
        resized #(assoc-in (first live) (into [:tiled :parts] %1) %2)]
    (is (not (desktop/resized? (first live) saved)))
    (is (not (desktop/resized? (resized [0 :share] 26) saved)) "i3 rounds")
    (is (desktop/resized? (resized [0 :share] 40) saved))
    (is (desktop/same? (resized [0 :share] 40) saved))
    (is (not (desktop/resized? (resized [1 :parts 0 :share] 90) saved)) "tabs")))

(deftest a-closed-graph-is-forgotten
  (let [saved {:name "a" :floating [{:panel :graph-2} {:panel :main}]
               :tiled {:layout "splith" :shares [20 20 60]
                       :parts [{:panel :graph-2} {:panel :reader}
                               {:layout "tabbed" :shares [50 50] :parts [{:panel :graph-2} {:class "x"}]}]}}
        left  (desktop/without-panel saved :graph-2)]
    (is (= {:name "a" :floating [{:panel :main}]
            :tiled {:layout "splith" :shares [25 75] :parts [{:panel :reader} {:class "x"}]}}
           left))
    (is (desktop/valid? [left]))
    (is (= left (desktop/without-panel left :graph-2)))
    (is (= {:name "b" :tiled nil :floating []}
           (desktop/without-panel (desktop/of-panels "b" #{:graph-2}) :graph-2)))))

(deftest a-pid-that-could-not-be-asked-for-is-asked-again
  (async done
    (let [windows [{:id "a" :xid 1} {:id "b" :xid 2} {:id "c" :xid 3} {:id "d" :xid 4}]
          asked   (atom [])
          ask     (fn [xid]
                    (swap! asked conj xid)
                    (case xid
                      1 (js/Promise.resolve "_NET_WM_PID(CARDINAL) = 42")
                      2 (js/Promise.resolve "_NET_WM_PID:  not found.")
                      (js/Promise.reject (js/Error. "timed out"))))]
      (-> (i3/learn-pids {"d" 7} windows ask)
          (.then (fn [pids]
                   (is (= {"a" 42 "b" nil "d" 7} pids))
                   (reset! asked [])
                   (i3/learn-pids pids windows ask)))
          (.then (fn [_] (is (= [3] @asked)) (done)))))))

(deftest the-workspace-asked-for-last-wins
  (async done
    (let [exec  util/exec
          sent  (atom [])
          shown (atom (tree (workspace 1 "work" [] (win 11 "term"))))
          stub  (fn [args]
                  (js/Promise.resolve
                   (cond (= ["-t" "get_tree"] args) (js/JSON.stringify (clj->js @shown))
                         (= ["--get-socketpath"] args) "ipc.1"
                         :else (do (swap! sent into args) "[]"))))
          open! (fn [name panels]
                  (i3/gather! {12 :reader} {:workspace (desktop/of-panels name panels)
                                            :others [] :panels panels}))]
      (set! util/exec (fn ([_ args] (stub args)) ([_ args _] (stub args))))
      (let [slow (open! "slow" #{:reader})
            fast (open! "fast" #{})]
        (-> fast
            (.then (fn []
                     (is (some #(str/includes? % "\"fast\"") @sent))
                     (reset! shown (tree (workspace 1 "work" [] (win 11 "term") (win 12 "Akashi"))))
                     slow))
            (.then (fn [] (is (not-any? #(str/includes? % "\"slow\"") @sent))))
            (.catch #(is (nil? %)))
            (.then (fn [] (set! util/exec exec) (done))))))))

(deftest which-window-is-meant
  (let [saved  (desktop/remember (first live))
        reborn (desktop/change-windows live #(update % :id str "-new"))
        xids   #(update-vals (desktop/claim %1 saved %2) :xid)]
    (is (= {0 11 1 12 2 13 3 14} (xids live [])))
    (is (= {0 11 1 12 2 13 3 14} (xids reborn [])) "by program, the one already there first")
    (is (= {0 21} (xids (subvec reborn 1) [])) "or from elsewhere")
    (is (= {} (xids (subvec live 1) [(desktop/remember (second live))])) "but not another workspace's")))

(deftest names-cannot-smuggle-in-commands
  (is (= "workspace --no-auto-back-and-forth \"a\\\"; exec \\\\x\"" (desktop/show "a\"; exec \\x")))
  (is (desktop/problem "__i3_scratch"))
  (is (desktop/problem " "))
  (is (desktop/problem "a\nb"))
  (is (nil? (desktop/problem "3: Review"))))

;; --- a real i3 ---------------------------------------------------------------

(defn- installed? [program]
  (zero? (.-status (cp/spawnSync "sh" #js ["-c" (str "command -v " program)]))))

(defn- until [f]
  (loop [n 0]
    (or (f) (when (< n 100) (cp/spawnSync "sleep" #js ["0.05"]) (recur (inc n))))))

(defn- with-i3
  "Calls `f` with a function that runs i3-msg on an i3 of its own."
  [f]
  (let [dir    (fs/mkdtempSync (path/join (os/tmpdir) "akashi-i3-"))
        socket (path/join dir "ipc")
        config (path/join dir "config")
        number (path/join dir "display")
        _      (fs/writeFileSync config (str "# i3 config file (v4)\nfont pango:monospace 8\n"
                                              "workspace_auto_back_and_forth yes\nipc-socket " socket "\n"))
        fd     (fs/openSync number "w")
        xvfb   (cp/spawn "Xvfb" #js ["-displayfd" "3" "-screen" "0" "1600x1000x24" "-nolisten" "tcp"]
                         #js {:stdio #js ["ignore" "ignore" "ignore" fd]})
        screen (until #(let [n (str/trim (fs/readFileSync number "utf8"))] (when (seq n) (str ":" n))))
        i3     (cp/spawn "i3" #js ["-c" config]
                         #js {:stdio "ignore" :env (js/Object.assign #js {} js/process.env
                                                                     #js {:DISPLAY screen :I3SOCK socket})})]
    (try
      (is (until #(fs/existsSync socket)) "i3 started")
      (f (fn [& args]
           (js->clj (js/JSON.parse (cp/execFileSync "i3-msg" (into-array (list* "-s" socket args)) #js {:encoding "utf8"}))
                    :keywordize-keys true)))
      (finally
        (.kill i3) (.kill xvfb) (fs/closeSync fd)
        (fs/rmSync dir #js {:recursive true :force true})))))

(defn- outline
  "Con ids, layouts and rounded shares of a workspace, with empty containers for windows."
  [msg name]
  (letfn [(mark [node] (if (and (empty? (:nodes node)) (= "con" (:type node)))
                         (assoc node :window (:id node))
                         (update node :nodes (partial map mark))))
          (plain [{:keys [parts layout con]}]
            (if parts [layout (mapv (comp js/Math.round :share) parts) (mapv plain parts)] con))]
    (some-> (desktop/by-name (desktop/workspaces (update (msg "-t" "get_tree") :nodes (partial map mark)) str) name)
            :tiled plain)))

(deftest a-real-i3-ends-up-as-asked
  (if-not (every? installed? ["i3" "i3-msg" "Xvfb"])
    (println "Skipped: needs i3 and Xvfb")
    (with-i3
     (fn [msg]
       (let [[a b c d e f] (repeatedly 6 #(:id (first (msg "open"))))
             run  (fn [name tree]
                    (into [] (mapcat #(msg (str/join "; " %))) (remove empty? (desktop/arrange name tree []))))
             deep {:layout "splith" :shares [20 50 30]
                   :parts [{:layout "splitv" :shares [30 70]
                            :parts [{:layout "splith" :shares [60 40] :parts [a b]} c]}
                           {:layout "tabbed" :shares [50 50] :parts [d e]} f]}
             plain ["splith" [20 50 30] [["splitv" [30 70] [["splith" [60 40] [a b]] c]]
                                         ["tabbed" [50 50] [d e]] f]]
             name "3: a \"b\"; \\c"]
         (testing "nested, on a workspace that is not there yet"
           (let [answers (run name deep)]
             (is (every? :success answers) (pr-str (remove :success answers))))
           (is (= plain (outline msg name))))
         (testing "again, where they already are"
           (run name deep)
           (is (= plain (outline msg name))))
         (testing "another way around"
           (run name {:layout "stacked" :shares [50 50] :parts [f {:layout "splitv" :shares [50 50] :parts [c a]}]})
           (is (= ["stacked" [f ["splitv" [c a]]]]
                  (let [[l _ [x [l2 _ y]]] (some #(when (and (vector? %) (= "stacked" (first %))) %)
                                                 (tree-seq vector? last (outline msg name)))]
                    [l [x [l2 y]]]))))
         (testing "one alone, and the workspace is the one shown"
           (run "solo" b)
           (is (= b (outline msg "solo")))
           (is (= ["solo"] (map :name (filter :focused (msg "-t" "get_workspaces")))))
           (is (nil? (outline msg "akashi: arranging")) "nothing is left behind")))))))

;; --- on the graph ------------------------------------------------------------

(deftest windows-are-recorded-once-they-stay
  (let [seen     {"window:11" 0 "window:12" 0 "window:13" 0 "window:14" 9000 "window:21" 9000}
        settled  (i3/settled live #{"window:14"} seen 10000)
        recorded (i3/snapshots settled {"window:11" "process:5@x"})]
    (is (= ["desktop:work" "window:11" "window:12" "window:13" "window:14"] (map :resource/id recorded))
        "not the workspace where everything is new")
    (is (= #{["in" "desktop:work"] ["window of" "process:5@x"]} (:edges (second recorded))))
    (is (= ["work" "term" "title 12" "web" "calc"] (map :resource/label recorded))
        "titles of other programs stay out of the log")
    (doseq [data recorded]
      (event/check {:event/seq 1 :event/at 1 :event/source :i3 :event/type :resource/observed :event/data data}))))

(deftest a-layout-for-the-graph
  (let [win       (fn [id & [share]] (cond-> {:id id :title "secret"} share (assoc :share share)))
        workspace {:name "1" :output "eDP-1" :visible? true :floating [(win "f")]
                   :tiled {:layout "splith"
                           :parts [(win "a" 33) {:layout "tabbed" :share 67 :parts [(win "b" 50) (win "c" 50)]}]}}]
    (is (= {:layout "splith" :shares [35 65] :parts ["a" {:layout "tabbed" :shares [50 50] :parts ["b" "c"]}]}
           (desktop/outline workspace (constantly true))))
    (is (= "a" (desktop/outline workspace #{"a"})) "nothing around a window on its own")
    (is (nil? (desktop/outline workspace #{})))
    (is (nil? (desktop/outline {:tiled nil} (constantly true))))
    (let [[there floating] (i3/snapshots [(assoc workspace :windows [(win "f")])] {})]
      (is (true? (get-in there [:attrs :desktop/visible?])))
      (is (true? (get-in floating [:attrs :window/floating?])))
      (is (not (re-find #"secret" (pr-str [there floating]))) "titles stay out of the log"))))

(deftest a-remembered-workspace-can-be-drawn
  (let [{:keys [tiled floating]}
        (desktop/recalled {:tiled {:layout "splith" :shares [50 50] :parts [{:panel :timeline} {:class "Firefox"}]}
                           :floating [{:class "Mpv"}]})]
    (is (= ["Akashi: Timeline" "Firefox"] (map :title (:parts tiled))))
    (is (= ["Mpv"] (map :title floating)))
    (is (apply distinct? (map :id (concat (:parts tiled) floating))))))

(deftest one-tree-with-everything-in-it
  (let [win (fn [id] {:id id :title id})
        ids (fn [w] (map :id (tree-seq :parts :parts (desktop/tree w))))]
    (is (= ["workspace:1" "a"] (ids {:name "1" :tiled (win "a") :floating []})))
    (is (= ["workspace:1" "a" "con:1/1" "b" "c"]
           (ids {:name "1" :floating [] :tiled {:layout "splith" :parts [(win "a") {:layout "tabbed" :parts [(win "b") (win "c")]}]}})))
    (is (= ["workspace:1" "con:7" "a" "b" "f"]
           (ids {:name "1" :floating [(win "f")] :tiled {:layout "splith" :con 7 :parts [(win "a") (win "b")]}})))
    (is (= ["workspace:1"] (ids {:name "1" :tiled nil :floating []})))
    (is (= ["a" "b"] (desktop/windows-of [{:name "0" :tiled nil :floating []}
                                          {:name "1" :floating [(win "f")] :tiled {:layout "splith" :con 7 :parts [(win "a") (win "b")]}}]
                                         "con:7")))
    (is (nil? (desktop/windows-of [] "con:7")))))
