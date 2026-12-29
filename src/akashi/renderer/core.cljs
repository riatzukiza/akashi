(ns akashi.renderer.core
  (:require [akashi.renderer.events :as events]
            [akashi.renderer.ipc :as ipc]
            [akashi.renderer.subs]
            [akashi.renderer.views :as views]
            [re-frame.core :as rf]
            [re-posh.core :as rp]
            [reagent.dom.client :as rdc]))

(defonce ^:private root (delay (rdc/create-root (js/document.getElementById "app"))))

(defn- mount []
  (rdc/render @root [views/app]))

(defn ^:dev/after-load reload!
  "Development only. Replays the log, in case the projection is what changed."
  []
  (rf/clear-subscription-cache!)
  (rf/dispatch-sync [:graph/replay])
  (mount))

(defn- on-key [^js e]
  (when (= "Escape" (.-key e)) (rf/dispatch [:link/cancel])))

(defn init []
  (rp/connect! events/conn)
  (rf/dispatch-sync [:app/init])
  (ipc/listen!)
  (js/window.addEventListener "keydown" on-key)
  (mount))
