(ns olympiad.measure
  "What is measured while steps are done. Of each pass:

    :wall-ms     how long it took
    :cpu-ms      processor time, of all threads
    :blocked-ms  the longest that nothing else got a turn, which is when a window stands still
    :gc-ms       of it, collecting garbage
    :heap-mb     what is in use afterwards

  and what was counted with `tally!`, like how many programs were started. A subject is what can
  be measured: {:start, which resolves to a function that stops and resolves to the metrics, and
  :sessions {name post!}, where `post!` asks the debugger of a process something}."
  (:require ["node:inspector" :as inspector]
            ["node:perf_hooks" :refer [monitorEventLoopDelay PerformanceObserver]]))

(defonce ^:private tallies (atom {}))

(defn tally! "Counts something, as part of what is measured now." [k n] (swap! tallies update k (fnil + 0) n))

(defn- cpu-ms [] (let [^js used (js/process.cpuUsage)] (/ (+ (.-user used) (.-system used)) 1000)))

(defn- start! []
  (let [delay    (doto (monitorEventLoopDelay #js {:resolution 1}) .enable)
        gcs      (atom 0)
        note     (fn [^js entries] (doseq [^js e entries] (swap! gcs + (.-duration e))))
        observer (doto (PerformanceObserver. (fn [^js found] (note (.getEntries found)))) (.observe #js {:entryTypes #js ["gc"]}))
        turn     (fn [] (js/Promise. (fn [resolve] (js/setTimeout resolve 3))))]
    ;; the monitor needs a turn to begin, and after a reset another: what blocks before that it misses
    (-> (turn)
        (.then (fn [_] (.reset delay) (turn)))
        (.then
           (fn [_]
             (reset! gcs 0)
             (let [counted @tallies cpu (cpu-ms) wall (js/performance.now)]
               (fn []
                 (let [wall (- (js/performance.now) wall) cpu (- (cpu-ms) cpu) now @tallies]
                   ;; and the last for it to notice how long this took
                   (.then (turn)
                          (fn [_]
                            (note (.takeRecords observer))
                            (.disable delay)
                            (.disconnect observer)
                            (merge (into {} (for [[k n] now] [k (- n (get counted k 0))]))
                                   {:wall-ms wall :cpu-ms cpu :gc-ms @gcs
                                    :blocked-ms (max 0 (dec (/ (.-max delay) 1e6)))
                                    :heap-mb (/ (.-heapUsed (js/process.memoryUsage)) 1048576)})))))))))))

(defn- own-session []
  (let [session (doto (inspector/Session.) .connect)]
    (fn post!
      ([method] (post! method nil))
      ([method params]
       (js/Promise. (fn [resolve reject]
                      (.post session method (clj->js params)
                             (fn [e result] (if e (reject (js/Error. (str method ": " (.-message e)))) (resolve result))))))))))

(defonce ^{:doc "This process."} self {:start start! :sessions {:node (own-session)}})

;; --- how fast this computer is ------------------------------------------------

(def reference-ms
  "What `work` took on the computer that the bounds were set on." 15.7)

(defn- work
  "Some of what the app does most: making maps and texts, and looking things up."
  []
  (let [t (js/performance.now)
        m (persistent! (reduce (fn [m i] (assoc! m (str "thing:" i) {:n i :label (str "Number " i)})) (transient {}) (range 20000)))
        n (reduce (fn [sum i] (+ sum (:n (get m (str "thing:" i))))) 0 (range 20000))]
    (when (neg? n) (throw (js/Error. "never")))
    (- (js/performance.now) t)))

(defn speed
  "How many times as fast as the reference: 0.5 takes twice as long. Of the quickest of some
  tries, which is the one that was disturbed least."
  []
  (dotimes [_ 10] (work))
  (/ reference-ms (apply min (repeatedly 15 work))))
