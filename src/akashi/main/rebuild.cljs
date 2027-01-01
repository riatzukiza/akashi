(ns akashi.main.rebuild
  "What takes minutes for a long log, in a process of its own: windows go on responding, and what
  it needs of memory is gone with it. Started by akashi.main.background, which it tells how
  far it is. It ends when the app does, and nothing it leaves unfinished is ever used."
  (:require [akashi.log :as log]
            [akashi.main.disk :as disk]
            [akashi.main.known :as known]
            [akashi.main.old-log :as old-log]
            [akashi.main.store :as store]
            [akashi.projection :as projection]
            [clojure.string :as str]))

(def jobs
  {;; the old log becomes a journal
   "take over" (fn [tell file dir]
                 (old-log/take-over! file dir (fn ([known] (tell #js {:known known}))
                                                ([done all] (tell #js {:done done :of all})))))
   ;; what is known goes up to the last event
   "catch up"  (fn [tell dir]
                 (tell #js {:known (str dir "-known.db")})
                 (store/prepare! dir (fn [done all] (tell #js {:done done :of all}))))
   ;; the graph as of the last event there is now
   "graph"     (fn [tell dir file]
                 (let [log      (store/reader dir)
                       n        (log/latest log)
                       part     (projection/part)
                       written  (volatile! [])]
                   (reduce (fn [i event]
                             (projection/add! part [event])
                             (when (str/starts-with? (namespace (:event/type event)) "knowledge") (vswap! written conj event))
                             (when (zero? (mod i 5000)) (tell #js {:done (:event/seq event) :of n}))
                             (inc i))
                           1 (log/upto log n))
                   ;; what the user wrote, which the app can't find elsewhere
                   (tell #js {:written (pr-str @written)})
                   (disk/write! file (projection/part->db part) (log/event-at log n))))})

(defn main [job & args]
  (let [tell (fn [message] (when (.-connected js/process) (.send js/process message)))
        end  (fn [message code]
               ;; exits once it was sent
               (if (.-connected js/process) (.send js/process message #(.exit js/process code)) (.exit js/process code)))]
    (.on js/process "disconnect" #(.exit js/process 1))
    (-> (js/Promise.resolve)
        (.then #(apply (get jobs job) tell args))
        (.then #(end #js {:finished true} 0))
        (.catch (fn [e]
                  (js/console.error job e)
                  (end #js {:error (or (ex-message e) (str e))} 1))))))
