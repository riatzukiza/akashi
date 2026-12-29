(ns akashi.main.feeds
  "Keeps each window's copy of the views it watches up to date. What changed at the
  same moment goes out as one message, so a window never shows half of a change."
  (:require [akashi.main.views :as views]
            [akashi.patch :as patch]
            [re-frame.core :as rf]
            [reagent.core :as r]))

(defonce ^:private feeds (atom {})) ; {window-id {feed-id {:query :value :sent :track}}}
(defonce ^:private due? (atom false))
(defonce ^:private send! (atom nil))

(defn connect!
  "`f` delivers a message, {feed-id patch}, to a window."
  [f]
  (reset! send! f))

(defn- flush! []
  (reset! due? false)
  (doseq [[window open] @feeds]
    (let [patches (into {} (keep (fn [[id {:keys [sent value]}]]
                                   (when-let [p (patch/diff sent value)] [id p])))
                        open)]
      (swap! feeds update window update-vals #(assoc % :sent (:value %)))
      (when (seq patches) (@send! window patches)))))

(defn- changed! [window id value]
  (swap! feeds assoc-in [window id :value] value)
  (when-not @due?
    (reset! due? true)
    (js/queueMicrotask flush!)))

(defn- start! [window id]
  (let [query (get-in @feeds [window id :query])
        track (r/track! (fn [] (changed! window id @(rf/subscribe query))))]
    (swap! feeds assoc-in [window id :track] track)))

(defn unwatch! [window id]
  (some-> (get-in @feeds [window id :track]) r/dispose!)
  (swap! feeds update window dissoc id))

(defn watch! [window id query]
  (when-not (views/for-windows (first query))
    (throw (js/Error. (str "No such view: " (pr-str query)))))
  (unwatch! window id)
  (swap! feeds assoc-in [window id] {:query query})
  (start! window id))

(defn close!
  "The window is gone, or its page starts over and has no copies any more."
  [window]
  (doseq [id (keys (get @feeds window))] (unwatch! window id))
  (swap! feeds dissoc window))

(defn restart!
  "Development only. Works everything out again with new code; windows get the difference."
  [reset-state!]
  (let [all (for [[window open] @feeds, id (keys open)] [window id])]
    (doseq [[window id] all] (some-> (get-in @feeds [window id :track]) r/dispose!))
    (rf/clear-subscription-cache!)
    (reset-state!)
    (doseq [[window id] all] (start! window id))))
