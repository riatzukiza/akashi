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

(defonce ^:private held (atom nil))
(defaction hold-index
  "Keeps the index of so many links, as read from the disk at a start. A third of them lead to
  something nobody has seen, as the files of repositories that aren't here do." [n]
  (let [things (quot n 3)
        id     #(str "file:/home/someone/projects/one/src/part/file" % ".cljs")]
    (reset! held (index/from-rows
                  (.values (into-array (for [i (range things)]
                                         #js {:e i :id (id i) :label (str "file" i ".cljs") :state "present"
                                              :kind (when (pos? (mod i 3)) "file")})))
                  (.values (into-array (for [i (range n)]
                                         #js {:f (inc (* 3 (mod (quot i 2) (quot things 3)))) :t (mod (* 7 i) things)
                                              :rel (if (even? i) "changed" "in") :origin "observed"})))
                  identity))
    nil))
(defaction let-go "Keeps it no longer." [] (reset! held nil) nil)

(deftrial what-the-index-holds
  "All nodes and links are in memory all the time, and there can be millions of them."
  {:level :integration :tags #{:graph :memory}}
  (given [_ (hold-index 150000)])
  (perform
    (sample :with (gc))
    (let-go)
    (sample :without (gc)))
  (expect (<= (- (median :with :heap-mb) (median :without :heap-mb)) 115)))

(defaction send-others "Sends so many things to a window that weren't sent before, `times` over." [n times]
  (dotimes [t times]
    (wire/write! {:nodes (into {} (for [i (range n)] (let [id (str "file:/home/someone/" t "/" i)] [id {:id id :kind :file}])))} identity)))

(deftrial what-sending-leaves
  "What was sent to a window is not kept for that."
  {:level :integration :tags #{:windows :memory}}
  (perform
    (send-others 20000 1)
    (sample :before (gc))
    (send-others 20000 10)
    (sample :after (gc)))
  (expect (<= (- (median :after :heap-mb) (median :before :heap-mb)) 2)))
