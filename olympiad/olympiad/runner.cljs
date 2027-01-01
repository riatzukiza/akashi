(ns olympiad.runner
  "Has trials done, each in a process of its own, and judges what they measured."
  (:refer-clojure :exclude [run!])
  (:require ["node:child_process" :as child]
            [cljs.reader :as reader]
            [olympiad.judge :as judge]))

(defonce ^:private running (atom #{}))

(defn- end!
  "A process and all that it started, which are a group."
  [^js worker]
  (try (.kill js/process (- (.-pid worker)) "SIGKILL") (catch :default _ nil))) ; there is nothing left of it

(defn stop! [] (doseq [worker @running] (end! worker)) (reset! running #{}))

(def ^:private patience "In ms, where a trial doesn't say." {:unit 60000 :integration 120000 :e2e 300000})

(defn- perform!
  "Resolves to what the worker found, or the :error, with its :output."
  [{:trial/keys [level timeout-ms] :as trial} {:keys [script timeout verbose] :as options}]
  (js/Promise.
   (fn [resolve]
     (let [worker  (.spawn child (.-execPath js/process) #js ["--expose-gc" "--disable-warning=ExperimentalWarning" script "--worker"]
                           #js {:stdio #js ["ignore" "pipe" "pipe" "ipc"] :detached true})
           ms      (or timeout timeout-ms (patience level))
           output  (atom "") result (atom nil)
           said    (fn [text] (when verbose (.write (.-stdout js/process) text)) (swap! output #(let [s (str % text)] (subs s (max 0 (- (count s) 20000))))))
           timer   (js/setTimeout #(do (reset! result {:error (str "Not done within " ms " ms")}) (end! worker)) ms)]
       (swap! running conj worker)
       (doseq [^js stream [(.-stdout worker) (.-stderr worker)]] (.setEncoding stream "utf8") (.on stream "data" said))
       (.on worker "message" #(when-not @result (reset! result (reader/read-string %))))
       (.on worker "error" #(swap! result (fn [r] (or r {:error (ex-message %)}))))
       ;; not "close": what the trial left running may hold on to the output
       (.on worker "exit"
            (fn [code signal]
              (js/clearTimeout timer)
              (end! worker)
              (swap! running disj worker)
              (js/setTimeout #(resolve (assoc (or @result {:error (str "Its process ended by " (or signal code))}) :output @output)) 20)))
       (.send worker (pr-str (assoc (select-keys options [:mode :passes :dir :ours]) :trial trial)))))))

(defn- judged
  "With :status, which is :passed, :failed, :error, or :done where nothing was judged."
  [{:trial/keys [id level expect]} {:keys [samples error] :as found} {:keys [mode baseline tolerance speed] :as options}]
  (let [options (assoc options :speed (or speed (:speed found) 1))
        bounds  (when (and (not error) (= :measure mode)) (judge/judge samples expect options))
        summary (when samples (judge/summary samples options))
        slower  (when (and bounds baseline) (judge/slower (get-in baseline [:trials id]) summary tolerance))]
    (-> found
        (dissoc :samples)
        (assoc :id id :level level :bounds bounds :summary summary :slower slower
               :status (cond error                                         :error
                             (not= :measure mode)                          :done
                             (or (seq slower) (not-every? :ok? bounds))    :failed
                             :else                                         :passed)))))

(defn bad? [{:keys [status]}] (contains? #{:failed :error} status))

(defn- try!
  "Once more for as often as it may fail: something else may have kept the computer busy."
  [trial {:keys [retry] :or {retry 0} :as options}]
  (let [start (js/performance.now)]
    (letfn [(go [n]
              (.then (perform! trial options)
                     (fn [found]
                       (let [result (judged trial found options)]
                         (if (and (bad? result) (< n retry))
                           (go (inc n))
                           (assoc result :tries (inc n) :took-ms (- (js/performance.now) start)))))))]
      (go 0))))

(defn run!
  "Resolves to the results, in the order they were given in. `options` are :mode, :script, :speed,
  which each finds out itself if it isn't there, :slack, :passes, :retry, :timeout, :jobs, how many at a time, :fail-fast, :baseline and
  :tolerance. `tell!` is called with each result."
  [trials {:keys [jobs fail-fast] :or {jobs 1} :as options} tell!]
  (let [trials (vec trials) next-one (atom -1) results (atom {})]
    (letfn [(work []
              (let [i (swap! next-one inc)]
                (when-let [trial (and (not (and fail-fast (some bad? (vals @results)))) (get trials i))]
                  (.then (try! trial options)
                         (fn [result] (swap! results assoc i result) (tell! result) (work))))))]
      (.then (js/Promise.all (into-array (repeatedly (max 1 (min jobs (count trials))) #(js/Promise.resolve (work)))))
             (fn [_] (mapv val (sort-by key @results)))))))
