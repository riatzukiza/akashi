(ns akashi.renderer.core
  "Fills a window. The address says which: #main is the graph with the panels around
  it that are not in a window of their own, any other name is that one panel."
  (:require [akashi.renderer.graph :as graph]
            [akashi.renderer.panels :as panels]
            [akashi.renderer.remote :as remote :refer [<sub dispatch!]]
            [reagent.dom.client :as rdc]))

(defonce ^:private root (delay (rdc/create-root (js/document.getElementById "app"))))

(defn- docked [k]
  (when-let [detached (<sub [:detached])]
    (when-not (detached k) [(panels/panels k)])))

(defn- main-window []
  [:div.app
   [docked :sidebar]
   [:main
    [graph/view]
    [panels/empty-state]
    [panels/banner]
    [docked :timeline]]
   [docked :inspector]])

(defn- panel-window [panel]
  [:div.window [panel] [panels/banner]])

(defn- ^:dev/after-load mount []
  (let [panel (panels/panels (keyword (subs js/location.hash 1)))]
    (rdc/render @root (if panel [panel-window panel] [main-window]))))

(defn- on-key [^js e]
  (when (= "Escape" (.-key e)) (dispatch! [:link/cancel])))

(defn init []
  (remote/listen!)
  (js/window.addEventListener "keydown" on-key)
  (mount))
