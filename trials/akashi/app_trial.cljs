(ns akashi.app-trial
  "What you notice: how soon it is there, what it costs while you do nothing, and how long you wait."
  (:require [akashi.app :as app]
            [akashi.world :as world]
            [olympiad.dsl :refer [deftrial]]))

(deftrial a-day-with-it
  {:level :e2e :tags #{:app :start :idle}}
  (given [dir     (world/folder)
          repos   (world/clones dir {:repos 6 :commits 2000})]
    (world/ask-git)
    (world/close)
    ;; the first start makes the graph, which the next goes on from
    (let [first-time (app/start dir)]
      (until {:within 120000} (app/shown? first-time))
      (record :first-start :ready-ms (app/since-start first-time))
      (app/stop first-time)))
  (perform
    (let [running (app/start dir)]
      (until {:within 60000 :every 20} (app/shown? running))
      (record :start :ready-ms (app/since-start running))
      (let [main (app/main running) window (app/window running)]
        (pause 8000)
        (parallel
          (sample :idle {:of main} (pause 10000))
          (sample :idle-window {:of window} (pause 10000)))
        (repeat 3
          (sample :look-back {:of main}
            (sample :look-back-window {:of window} (app/look-back running 0.5) (app/look-back running 0.9)))))
      ;; while it is still at work on the past
      (record :end :ready-ms (app/stop running))))
  (cleanup (world/clean-up dir))
  (expect (<= (median :start :ready-ms) 2500)
          (<= (median :idle :cpu-ms) 1500)
          (<= (median :idle :blocked-ms) 150)
          (<= (median :idle :heap-mb) 250)
          (<= (median :idle-window :cpu-ms) 500)
          (<= (median :look-back :wall-ms) 3500)
          (<= (median :look-back :blocked-ms) 900)
          (<= (median :look-back-window :blocked-ms) 1200)
          (<= (median :end :ready-ms) 2500)))
