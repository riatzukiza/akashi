(ns akashi.main.util
  (:require ["child_process" :as cp]
            ["path" :as path]
            [clojure.string :as str]))

(defn exec
  "Runs a program without a shell. Resolves to stdout."
  ([program args] (exec program args nil))
  ([program args {:keys [timeout merge-stderr? env] :or {timeout 15000}}]
   (js/Promise.
    (fn [resolve reject]
      (cp/execFile program (clj->js args)
                   #js {:timeout timeout :maxBuffer (* 16 1024 1024)
                        :env (or env js/process.env)}
                   (fn [err stdout stderr]
                     (if err
                       (reject (ex-info (let [s (str/trim (str stderr))]
                                          (if (seq s) s (.-message err)))
                                        {:timed-out? (boolean (.-killed ^js err))}))
                       (resolve (if merge-stderr? (str stdout stderr) stdout)))))))))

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
                        (.catch #(js/console.error "poll failed:" %))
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
