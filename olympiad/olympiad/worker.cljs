(ns olympiad.worker
  "The process that does one trial, so that none finds the memory or the compiled code of another."
  (:require ["node:fs" :as fs]
            ["node:path" :as path]
            [cljs.reader :as reader]
            [clojure.string :as str]
            [olympiad.coverage :as coverage]
            [olympiad.interpret :as interpret]
            [olympiad.measure :as measure]
            [olympiad.profile :as profile]))

(defn- each [f sessions] (js/Promise.all (into-array (map f sessions))))

(defn- file-name [& parts] (str (str/replace (str/join "-" parts) #"[^A-Za-z0-9.]+" "-") ".cpuprofile"))

(defn- around
  "What to do before and after the passes of a sample, in the `mode`: :measure, :profile or
  :coverage. Notes what comes of it in `found`."
  [{:keys [mode dir ours]} id found]
  (case mode
    :measure  {:begin (fn [_ _]) :end (fn [_ _])}
    :profile  {:begin (fn [_ {:keys [sessions]}] (each (comp profile/start! val) sessions))
               :end   (fn [label {:keys [sessions]}]
                        (each (fn [[process post!]]
                                (.then (profile/stop! post!)
                                       (fn [data]
                                         (let [file (path/join dir (file-name (subs (str id) 1) (name label) (name process)))]
                                           (fs/mkdirSync dir #js {:recursive true})
                                           (fs/writeFileSync file (js/JSON.stringify data))
                                           (swap! found update :profiles (fnil conj [])
                                                  (assoc (profile/hottest data 12) :label label :process process :file file))))))
                              sessions))}
    :coverage {:begin (fn [_ {:keys [sessions]}] (each (comp coverage/start! val) sessions))
               :end   (fn [_ {:keys [sessions]}]
                        (each (fn [[_ post!]]
                                (.then (coverage/take! post! #(contains? ours %))
                                       (fn [lines] (swap! found update :coverage coverage/merged lines))))
                              sessions))}))

(defn- perform! [{:keys [trial mode passes] :as job}]
  (let [found (atom {})]
    (when (= :measure mode) (swap! found assoc :speed [(measure/speed)]))
    (-> (if (= :coverage mode) (coverage/start! (get-in measure/self [:sessions :node])) (js/Promise.resolve))
        (.then #(interpret/run! trial {:self measure/self :passes passes :around (around job (:trial/id trial) found)}))
        (.then (fn [samples] (cond-> (assoc @found :samples samples)
                             ;; it may have changed meanwhile, as others used the computer more or less
                             (= :measure mode) (update :speed (fn [[before]] (/ (+ before (measure/speed)) 2))))))
        (.catch (fn [e] {:error (or (ex-message e) (str e)) :stack (some-> e .-stack)})))))

(defn main
  "Is told what to do by its parent, tells it what came of that, and ends."
  []
  (.once js/process "message"
         (fn [job]
           (-> (perform! (reader/read-string job))
               (.then (fn [result] (.send js/process (pr-str result) (fn [_] (.exit js/process 0)))))))))
