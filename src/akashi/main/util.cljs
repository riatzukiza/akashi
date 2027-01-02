(ns akashi.main.util
  (:require ["child_process" :as cp]
            ["path" :as path]
            [clojure.string :as str]))

(def ^:private paused "A timer that is this late, in ms, means that the app was paused." 1000)
(def ^:private grace "For reading what a program said during a pause, in ms." 5000)

(defn- after
  "Calls `f` after `ms`. Waits a little longer if the app was paused meanwhile, as what came
  in during a pause is only read after it. Returns what calls it off."
  [ms f]
  (let [timer (atom nil)]
    (letfn [(wait [ms]
              (let [due (+ (js/performance.now) ms)]
                (reset! timer (js/setTimeout #(if (< (- (js/performance.now) due) paused)
                                                (f)
                                                (wait (min ms grace)))
                                             ms))))]
      (wait ms)
      #(js/clearTimeout @timer))))

(defn exec
  "Runs a program without a shell, with :input as what it reads, if given. Resolves to stdout.
  Doesn't leave the :timeout to execFile: after a pause longer than that, it throws away what
  a program that had finished said, and calls that a success."
  ([program args] (exec program args nil))
  ([program args {:keys [timeout merge-stderr? env input] :or {timeout 15000}}]
   (js/Promise.
    (fn [resolve reject]
      (let [call-off (atom nil)
            child    (cp/execFile program (clj->js args)
                                  #js {:maxBuffer (* 16 1024 1024) :env (or env js/process.env)}
                                  (fn [err stdout stderr]
                                    (@call-off)
                                    (if err
                                      (reject (ex-info (let [s (str/trim (str stderr))]
                                                         (if (seq s) s (.-message err)))
                                                       {:timed-out? false}))
                                      (resolve (if merge-stderr? (str stdout stderr) stdout)))))]
        (reset! call-off
                (after timeout
                       (fn []
                         (reject (ex-info (str program " timed out after " (/ timeout 1000) " s") {:timed-out? true}))
                         ;; what it started may hold on to these, and would keep them open
                         (.destroy (.-stdout child))
                         (.destroy (.-stderr child))
                         (.kill child))))
        (when input
          ;; it may be gone before it has read everything
          (.on (.-stdin child) "error" (fn [_]))
          (.end (.-stdin child) input)))))))

(defn in-turns
  "Calls `f`, which returns a promise, with each of `xs`, no more than `n` at a time. Resolves
  to the results in order. Starting a program takes a process this large some 10 ms, so
  starting them all at once is a pause everyone notices."
  [n f xs]
  (let [xs   (vec xs)
        next (atom -1)
        out  (make-array (count xs))]
    (letfn [(work []
              (let [i (swap! next inc)]
                (if (< i (count xs))
                  (.then (f (nth xs i)) (fn [found] (aset out i found) (work)))
                  (js/Promise.resolve))))]
      (.then (js/Promise.all (into-array (repeatedly (min n (count xs)) work)))
             (fn [_] (vec out))))))

(defn inside?
  "Is `p` equal to or below `root`? Both absolute."
  [root p]
  (let [rel (path/relative root p)]
    (or (= "" rel)
        (not (or (= ".." rel)
                 (str/starts-with? rel (str ".." path/sep))
                 (path/isAbsolute rel))))))

(defn poller
  "Calls `f` (returning a promise) now and then `ms` after each run finishes, so
  slow runs never overlap. Returns :poke, which asks for a run right away, and
  :stop."
  [ms f]
  (let [timer   (atom nil)
        running (atom false)
        again   (atom false)
        stopped (atom false)]
    (letfn [(run []
              (js/clearTimeout @timer)
              (if @running
                (reset! again true)
                (do (reset! running true)
                    (-> (js/Promise.resolve)
                        (.then f)
                        ;; what it was at when it was stopped has nowhere to go: the log may be closed
                        (.catch #(when-not @stopped (js/console.error "poll failed:" %)))
                        (.then (fn []
                                 (reset! running false)
                                 (when-not @stopped
                                   (reset! timer (js/setTimeout run (if @again 0 ms))))
                                 (reset! again false)))))))]
      (run)
      {:poke run
       :stop (fn []
               (reset! stopped true)
               (js/clearTimeout @timer))})))
