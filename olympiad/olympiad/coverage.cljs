(ns olympiad.coverage
  "Which of the app's code was done while something was measured. What isn't has no bounds: it may
  get slower without any trial telling. Setting up, warming up and cleaning up don't count."
  (:require ["node:fs" :as fs]
            ["node:path" :as path]
            [clojure.set :as set]
            [clojure.string :as str]
            [olympiad.source :as source]))

(defn start!
  "From now on. Parts of a function are only told apart if it first ran after this."
  [post!]
  (-> (post! "Profiler.enable")
      (.then #(post! "Debugger.enable"))
      (.then #(post! "Profiler.startPreciseCoverage" {:callCount true :detailed true}))
      ;; which starts counting anew
      (.then #(post! "Profiler.takePreciseCoverage"))))

(defn- line-starts [^string text]
  (let [starts #js [0]]
    (loop [i 0] (let [at (.indexOf text "\n" i)] (when-not (neg? at) (.push starts (inc at)) (recur (inc at)))))
    starts))

(defn- counts
  "A function from an offset to how often what is there was done. To be asked in order. The ranges
  of V8 are in each other, and the innermost counts."
  [^js functions]
  (let [ranges (->> functions (mapcat #(.-ranges ^js %)) (sort-by (juxt #(.-startOffset ^js %) #(- (.-endOffset ^js %)))) into-array)
        next   (atom 0) ^js open #js []]
    (fn [offset]
      (while (let [^js r (aget ranges @next)] (and r (<= (.-startOffset r) offset))) (.push open (aget ranges @next)) (swap! next inc))
      (while (let [^js r (aget open (dec (.-length open)))] (and r (<= (.-endOffset r) offset))) (.pop open))
      (if-let [^js r (aget open (dec (.-length open)))] (.-count r) 0))))

(defn- of-script
  "{source {:all lines :hit lines}} of one script, for the sources that `ours?` says are."
  [ours? file ^string text functions]
  (let [{:keys [^js lines sources]} (source/of-file file)
        code   (fs/readFileSync file "utf8")
        ;; what runs may have been wrapped in something
        before (max 0 (.indexOf text (subs code 0 (min 300 (count code)))))
        ^js starts (line-starts code)
        count-at (counts functions)]
    (loop [line 0 found {}]
      (if (< line (.-length lines))
        (recur (inc line)
               (reduce (fn [found ^js entry]
                         (let [its (sources (aget entry 1)) n (count-at (+ before (aget starts line) (aget entry 0)))]
                           (if (ours? its)
                             (cond-> (update-in found [its :all] (fnil conj #{}) (aget entry 2))
                               (pos? n) (update-in [its :hit] (fnil conj #{}) (aget entry 2)))
                             found)))
                       found (aget lines line)))
        found))))

(defn merged [& ms] (apply merge-with (partial merge-with set/union) ms))

(defn take!
  "Resolves to {source {:all :hit}} since the last time, lines counted from 0."
  [post! ours?]
  (.then (post! "Profiler.takePreciseCoverage")
         (fn [^js result]
           (-> (js/Promise.all
                (for [^js script (.-result result)
                      :let [file (source/file-of (.-url script)) {:keys [sources]} (source/of-file file)]
                      :when (some ours? sources)]
                  (.then (post! "Debugger.getScriptSource" {:scriptId (.-scriptId script)})
                         (fn [^js answer] (of-script ours? file (.-scriptSource answer) (.-functions script))))))
               (.then (fn [found] (apply merged {} found)))))))

;; --- all of it ----------------------------------------------------------------

(defn- files-in [dir]
  (mapcat (fn [^js entry]
            (let [p (path/join dir (.-name entry))]
              (cond (.isDirectory entry) (files-in p) (re-find #"\.clj[cs]$" p) [p])))
          (fs/readdirSync dir #js {:withFileTypes true})))

(defn report
  "Of all namespaces in `dir`, as [{:ns :functions :covered :missing :lines :lines-hit}], where the
  functions are counted from the source, so that one no trial loads is there too."
  [dir found]
  (vec (for [file (sort (files-in dir))
             :let [source (str/replace (path/relative dir file) "\\" "/")
                   all    (source/functions (fs/readFileSync file "utf8"))
                   {hit :hit lines :all} (get found source)
                   done?  (fn [{:keys [from to]}] (some #(<= from % to) hit))
                   inside (fn [lines] (count (filter #(source/function-at all %) lines)))]
             :when (seq all)]
         {:ns (source/namespace-of source) :functions (count all) :covered (count (filter done? all))
          :missing (mapv :name (remove done? all)) :lines (inside lines) :lines-hit (inside hit)})))

(defn total [rows] (let [sum #(reduce + (map % rows))] {:functions (sum :functions) :covered (sum :covered)}))
