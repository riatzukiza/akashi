(ns akashi.renderer.remote
  "The window's line to the main process, which holds all data. A window only has
  copies of the views it shows, for as long as it shows them."
  (:require [akashi.patch :as patch]
            [akashi.wire :as wire]
            [reagent.core :as r]))

(defonce ^:private copies (atom {})) ; {feed-id ratom}
(defonce ^:private last-id (atom 0))

(defn- bridge ^js [] (.-akashiBridge js/window))

(defn dispatch! [event] (.dispatch (bridge) (pr-str event)))

(defn listen! []
  (let [receive (wire/receiver)]
    (.onPatches (bridge)
                (fn [text]
                  (doseq [[id p] (receive text)]
                    (some-> (@copies id) (swap! patch/patch p)))))))

(defn- watch! [query]
  (let [id (swap! last-id inc)
        copy (r/atom nil)]
    (swap! copies assoc id copy)
    (.watch (bridge) (pr-str [id query]))
    {:id id :copy copy}))

(defn- unwatch! [{:keys [id]}]
  (swap! copies dissoc id)
  (.unwatch (bridge) (pr-str id)))

(defn- view [query]
  (r/with-let [feed (watch! query)]
    @(:copy feed)
    (finally (unwatch! feed))))

(defn <sub
  "The current value of a view, nil until it arrives. Only for use while rendering."
  [query]
  @(r/track view query))
