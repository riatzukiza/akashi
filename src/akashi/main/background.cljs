(ns akashi.main.background
  "Runs a job of akashi.main.rebuild in another process."
  (:require ["child_process" :as child]
            ["path" :as path]))

(defonce ^:private running (atom #{}))

(defn stop! "All of them. They can be killed at any time." []
  (doseq [^js process @running] (.kill process "SIGKILL"))
  (reset! running #{}))

(defn start!
  "Resolves once it is done. Calls `f` with what it tells meanwhile, see akashi.main.rebuild."
  [job args f]
  (js/Promise.
   (fn [resolve reject]
     (let [^js process (.fork child (path/join js/__dirname "rebuild.js") (into-array (cons job args))
                              #js {:execArgv #js ["--max-old-space-size=4000"]})
           finished (volatile! nil)]
       (swap! running conj process)
       (.on process "message" (fn [^js message]
                                (if (or (.-finished message) (.-error message))
                                  (vreset! finished message)
                                  (f message))))
       (.on process "error" reject)
       (.on process "exit" (fn [code signal]
                             (swap! running disj process)
                             (let [^js message @finished]
                               (if (and message (.-finished message))
                                 (resolve nil)
                                 (reject (js/Error. (or (some-> message .-error)
                                                        (str "The process for “" job "” ended early (" (or signal code) ")"))))))))))))
