(ns akashi.graph-trial
  "The functions that all of the graph goes through."
  (:require [akashi.main.index :as index]
            [akashi.projection :as projection]
            [akashi.renderer.force :as force]
            [akashi.renderer.layout :as layout]
            [akashi.wire :as wire]
            [olympiad.dsl :refer [defaction deftrial]]))

(defaction events "So many observations of files in folders, each linked to some others." [n]
  (vec (for [i (range n)]
         {:event/seq (inc i) :event/at (+ 1000 i) :event/source :files :event/type :resource/observed
          :event/data {:resource/id (str "file:/w/" i) :resource/kind :file :resource/label (str "file" i)
                       :attrs {:file/path (str "/w/" i) :file/size i}
                       :edges #{["in" (str "file:/w/" (quot i 20))] ["links to" (str "file:/w/" (mod (* 7 i) n))]}}})))

(defaction replay "The graph, by one transaction after the other." [events] (projection/replay projection/empty-db events))
(defaction graph "The graph of a log, all at once." [events] (projection/graph events))
(defaction index "All nodes and links of a graph." [db] (index/build db))

(defaction scene "Something to draw with so many things." [n]
  {:nodes (into {} (for [i (range n)] [(str i) {:id (str i) :kind :file}]))
   :edges (into {} (for [i (range 1 n), to [(quot i 9) (mod (* 31 i) n)] :when (not= i to)]
                     [(str i ">" to) {:from (str i) :to (str to) :rel "links to"}]))})

(def ^:private sizes {:file 4})
(defaction arrange "The usual layout." [scene] (layout/arrange scene sizes))
(defaction pull-apart "So many steps of the layout where links pull." [scene steps]
  (let [run (force/start scene (:places (layout/arrange scene sizes)) nil #{} 1)]
    (dotimes [_ steps] (force/step! run 0))
    (force/places run)))

(defaction send-over "Writes a message as for a window, and reads it as one does." [message]
  (let [receive (wire/receiver) got (atom nil)]
    (wire/write! message #(when-some [m (receive %)] (reset! got m)))
    (when-not (= (count (:nodes message)) (count (:nodes @got))) (throw (js/Error. "Not all of it came over")))))

(deftrial from-the-log
  "Making the graph at once has to be worth having besides doing so event by event."
  {:tags #{:graph :start}}
  (given [few (events 1500) many (events 6000)])
  (perform
    (sample :one-by-one {:times 5 :warmup 2} (replay few))
    (sample :at-once {:times 5 :warmup 2} (graph few))
    (sample :larger {:times 5 :warmup 1} (graph many)))
  (expect (<= (median :one-by-one :wall-ms) 1000)
          (<= (median :at-once :wall-ms) (median :one-by-one :wall-ms))
          ;; four times as much takes about four times as long
          (<= (median :larger :wall-ms) (* 7 (median :at-once :wall-ms)))))

(deftrial nodes-and-links
  {:tags #{:graph}}
  (given [log (events 6000) db (graph log)])
  (perform (sample :index {:times 8 :warmup 2} (index db)))
  (expect (<= (median :index :wall-ms) 90)))

(deftrial usual-layout
  {:tags #{:layout}}
  (given [drawn (scene 3000)])
  (perform (sample :arrange {:times 8 :warmup 2} (arrange drawn)))
  (expect (<= (median :arrange :wall-ms) 60)))

(deftrial links-that-pull
  "A step is what stands between two frames."
  {:tags #{:layout}}
  (given [drawn (scene 3000)])
  (perform (sample :steps {:times 5 :warmup 1} (pull-apart drawn 20)))
  (expect (<= (/ (median :steps :wall-ms) 20) 35)))

(deftrial to-a-window
  {:tags #{:windows}}
  (given [message (scene 6000)])
  (perform (sample :sent {:times 8 :warmup 2} (send-over message)))
  (expect (<= (median :sent :wall-ms) 80)))
