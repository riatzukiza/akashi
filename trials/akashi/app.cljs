(ns akashi.app
  "All of the app, as `npm run olympiad:app` builds it, on a screen that nobody sees. It gets a
  home folder that was just made, and of your programs only git: none of your accounts."
  (:require ["node:child_process" :as cp]
            ["node:fs" :as fs]
            ["node:path" :as path]
            [olympiad.dsl :refer [defaction]]
            [olympiad.remote :as remote]))

(def ^:private built (path/resolve "out/app"))

(defn- sleep [ms] (js/Promise. #(js/setTimeout % ms)))

(defn- screen!
  "Resolves to {:process :display}."
  []
  (js/Promise.
   (fn [resolve reject]
     (let [process (.spawn cp "Xvfb" #js ["-displayfd" "1" "-screen" "0" "1600x1000x24" "-nolisten" "tcp"] #js {:stdio #js ["ignore" "pipe" "ignore"]})]
       (.on process "error" #(reject (js/Error. "Needs Xvfb, a screen that nobody sees")))
       (.once (.-stdout process) "data" #(resolve {:process process :display (str ":" (.trim (str %)))}))))))

(defn- launch!
  "Resolves to {:app, its process, and the :addresses of its debuggers}."
  [dir display]
  (let [bin (path/join dir "bin") home (path/join dir "user")]
    (doseq [d [bin home]] (fs/mkdirSync d #js {:recursive true}))
    (when-not (fs/existsSync (path/join bin "git"))
      (fs/symlinkSync (.trim (str (cp/execFileSync "sh" #js ["-c" "command -v git"]))) (path/join bin "git")))
    (js/Promise.
     (fn [resolve reject]
       (let [said (atom "")
             app  (.spawn cp (js/require "electron")
                          #js ["--inspect=0" built "--no-sandbox" "--remote-debugging-port=0" "--use-gl=angle" "--use-angle=swiftshader"
                               "--enable-unsafe-swiftshader" "--ignore-gpu-blocklist"]
                          #js {:stdio #js ["ignore" "pipe" "pipe"] :cwd dir
                               :env #js {:HOME home :PATH bin :DISPLAY display :AKASHI_HOME dir}})
             hear (fn [data]
                    ;; of the desktop it only misses what it doesn't need
                    (when-not (re-find #"dbus/" (str data)) (js/process.stdout.write data))
                    (swap! said str data)
                    (let [{:keys [node browser] :as found} (remote/addresses @said)]
                      (when (and node browser) (resolve {:app app :addresses found}))))]
         (.on (.-stdout app) "data" hear)
         (.on (.-stderr app) "data" hear)
         (.on app "error" reject)
         (.on app "exit" #(reject (js/Error. (str "The app ended by itself\n" @said)))))))))

(defn- newest "When any of the files in a folder was last written." [dir]
  (reduce max 0 (for [f (fs/readdirSync dir #js {:recursive true})] (.-mtimeMs (fs/statSync (path/join dir f))))))

(defn- check-built! []
  (let [file (path/join built "app" "main.js")]
    (when-not (fs/existsSync file) (throw (js/Error. "The app isn't built for this yet: npm run olympiad:app")))
    (when (< (.-mtimeMs (fs/statSync file)) (newest "src")) (throw (js/Error. "The app was built for this before the source changed: npm run olympiad:app")))))

(defaction start "Starts the app on what is in a folder. Gives it as running, which is not yet that it shows anything." [dir]
  (check-built!)
  (let [began (js/performance.now)]
    (.then (screen!)
           (fn [{:keys [^js process display]}]
             (-> (launch! dir display)
                 (.then (fn [{:keys [app addresses]}]
                          (.then (js/Promise.all #js [(remote/connect! (:node addresses)) (remote/page! (:browser addresses))])
                                 (fn [[main page]] {:began began :app app :screen process :main main :page page}))))
                 (.catch (fn [e] (.kill process) (throw e))))))))

(defaction main "Of a running app, the process with the log and the graph." [running] (remote/subject :node (get-in running [:main :post!])))
(defaction window "Of a running app, its window." [running] (remote/subject :page (get-in running [:page :post!])))

(defn- ask [running code] (remote/evaluate! (get-in running [:page :post!]) code))

(defaction shown? "Whether its window has the graph, with the timeline of it." [running]
  (ask running "!!document.querySelector('.timeline input[type=range]') && /of [1-9]/.test(document.body.innerText)"))

(defaction since-start "How many ms ago it was started." [{:keys [began]}] (- (js/performance.now) began))

(defaction look-back "Drags the timeline to a part of the log, 0.5 being the middle, and waits until the window is there." [running part]
  (.then (ask running (str "(async () => { const r = document.querySelector('.timeline input[type=range]');
           const to = Math.max(1, Math.round(r.max * " part "));
           Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(r, to);
           for (const e of ['input', 'change', 'mouseup', 'pointerup']) r.dispatchEvent(new Event(e, {bubbles: true}));
           const digits = () => document.querySelector('.timeline').innerText.replace(/\\D/g, ' ').split(' ');
           for (let i = 0; i < 1000; i++) { await new Promise(f => setTimeout(f, 20)); if (digits().includes(String(to))) { await new Promise(f => setTimeout(f, 100)); return true; } }
           return document.querySelector('.timeline').innerText; })()"))
         (fn [there]
           (when-not (true? there) (throw (js/Error. (str "The timeline is not there but at " there))))
           ;; The label is there first. The graph is made in one go, 60 ms after that, so the next
           ;; answer comes after it, and that of the window after it took in the graph.
           (.then (remote/turn! (get-in running [:main :post!]))
                  #(ask running "new Promise(f => requestAnimationFrame(() => requestAnimationFrame(() => f(true))))")))))

(defaction stop "Ends the app and its screen, and gives the ms that the app took. Fails if it doesn't end, as when it shows an error." [{:keys [^js app ^js screen main page]}]
  (let [began (js/performance.now)
        ended (js/Promise. (fn [resolve] (.removeAllListeners app "exit") (.on app "exit" resolve)))]
    ((:close! main)) ((:close! page))
    (.kill app)
    (.then (js/Promise.race #js [ended (.then (sleep 15000) (constantly :still-there))])
           (fn [how]
             (when (= :still-there how) (.kill app "SIGKILL"))
             (.kill screen)
             (if (= :still-there how) (throw (js/Error. "The app didn't end when it was asked to")) (- (js/performance.now) began))))))
