(ns olympiad.profile
  "Which functions the time went to, from what the profiler of V8 notes."
  (:require [clojure.string :as str]
            [olympiad.source :as source]))

(defn- called
  "How a function is named in a report."
  [^js frame]
  (let [script (.-url frame) line (.-lineNumber frame) name (.-functionName frame)
        {its :source f :function :keys [line]} (when (seq script) (source/locate script line (.-columnNumber frame)))]
    (cond
      (= "node:inspector" script) "(root)" ; the profiler itself
      (and its f)    (str (source/namespace-of its) "/" f)
      its            (str (source/namespace-of its) ":" (inc line) (when (seq name) (str " " name)))
      (seq name)     (str name (when (and (seq script) (not (str/starts-with? script "node:"))) (str " " (last (str/split script #"/")))))
      :else          "(anonymous)")))

(defn hottest
  "{:busy-ms, :self and :total [[function ms] ...]}, the `n` that took most. :total is with all
  that a function calls, without those of ClojureScript, which nearly everything goes through."
  [^js profile n]
  (let [nodes   (js/Map. (.map (.-nodes profile) (fn [^js x] #js [(.-id x) x])))
        parents (js/Map.)
        names   (js/Map.)
        name-of (fn [id] (or (.get names id) (let [s (called (.-callFrame ^js (.get nodes id)))] (.set names id s) s)))
        self    (js/Map.) total (js/Map.)
        add     (fn [^js m k ms] (.set m k (+ ms (or (.get m k) 0))))
        most    (fn [^js m] (vec (take n (sort-by (comp - second) (map vec (es6-iterator-seq (.entries m)))))))
        by-node (js/Map.)]
    (doseq [^js x (.-nodes profile), child (or (.-children x) [])] (.set parents child (.-id x)))
    (let [^js samples (.-samples profile) ^js deltas (.-timeDeltas profile)]
      (dotimes [i (.-length samples)] (add by-node (aget samples i) (/ (aget deltas i) 1000))))
    (doseq [entry (es6-iterator-seq (.entries by-node))]
      (let [id (aget entry 0) ms (aget entry 1) own (name-of id)]
        (when-not (#{"(idle)" "(program)" "(root)"} own)
          (add self own ms)
          (loop [id id seen #{}]
            (when id
              (let [s (name-of id)]
                (when-not (or (seen s) (= "(root)" s)) (add total s ms))
                (recur (.get parents id) (conj seen s))))))))
    {:busy-ms (reduce + (es6-iterator-seq (.values self))) :self (most self)
     :total (most (js/Map. (.filter (js/Array.from total) (fn [^js e] (re-find #"^(?!cljs\.core|clojure\.)[^/ ]+[/:]" (aget e 0))))))}))

(defn start! [post!]
  (-> (post! "Profiler.enable")
      (.then #(post! "Profiler.setSamplingInterval" {:interval 500}))
      (.then #(post! "Profiler.start"))))

(defn stop! "Resolves to the profile, which browsers and editors can open once it is a file." [post!]
  (.then (post! "Profiler.stop") (fn [^js result] (.-profile result))))
