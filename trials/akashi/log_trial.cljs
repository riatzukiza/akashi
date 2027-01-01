(ns akashi.log-trial
  "The log on disk, and what is known of each resource."
  (:require [akashi.log :as log]
            [akashi.main.store :as store]
            [akashi.world :as world]
            [olympiad.dsl :refer [defaction deftrial]]))

(defaction things "So many made-up resources, in their `version`." [n version]
  (vec (for [i (range n)] (store/snapshot (str "file:/w/" i) :file (str "file" i) {:file/path (str "/w/" i) :file/size (+ i version)} [["in" (str "file:/w/" (quot i 20))]]))))

(defaction take-in "All that is known of files, from one source." [things] (store/reconcile! :files things) nil)
(defaction read-all "Each event in the log." [] (when (zero? (reduce (fn [n _] (inc n)) 0 (log/upto (store/log) (log/latest (store/log))))) (throw (js/Error. "It is empty"))))

(deftrial recording
  {:level :integration :tags #{:log}}
  (given [dir (world/folder) first-ones (things 5000 0) others (things 5000 1)]
    (world/counting-events))
  (perform
    (sample :new (take-in first-ones))
    (sample :same {:times 8 :warmup 1} (take-in first-ones))
    (sample :changed (take-in others))
    (sample :read {:times 3} (read-all)))
  (cleanup (world/clean-up dir))
  (expect (<= (median :new :wall-ms) 1000)
          (= (median :new :events) 5000)
          (= (sum :same :events) 0)
          ;; finding that nothing changed is most of what it does
          (<= (median :same :wall-ms) 8)
          (<= (median :same :wall-ms) (/ (median :changed :wall-ms) 5))
          (<= (median :read :wall-ms) 200)))
