(ns akashi.renderer.core
  "Fills a window. The address says which: #main is the graphs and the panels around
  them that are not in a window of their own, any other name is that one panel or graph."
  (:require [akashi.graphs :as graphs]
            [akashi.inspectors :as inspectors]
            [akashi.renderer.graph :as graph]
            [akashi.renderer.panels :as panels]
            [akashi.renderer.remote :as remote :refer [<sub dispatch!]]
            [akashi.renderer.walk :as walking]
            [akashi.walk :as walk]
            [reagent.dom.client :as rdc]))

(defonce ^:private root (delay (rdc/create-root (js/document.getElementById "app"))))

(defn- docked [k]
  (when-let [detached (<sub [:detached])]
    (when-not (detached k) [(panels/panels k)])))

(defn- docked-graphs []
  (when-let [detached (<sub [:detached])]
    (let [docked (remove (comp detached graphs/panel :id) (<sub [:graphs]))]
      [:div.graphs
       (for [{:keys [id]} docked]
         ^{:key id} [graph/view id {:docked? true :only? (= 1 (count docked))}])])))

(defn- docked-inspectors []
  (when-let [detached (<sub [:detached])]
    [:div.inspectors
     (for [{:keys [id]} (:all (<sub [:inspectors])) :when (not (detached (inspectors/panel id)))]
       ^{:key id} [panels/inspector id])]))

(defn- main-window []
  [:div.app
   [docked :sidebar]
   [:main
    [docked-graphs]
    [panels/empty-state]
    [panels/banner]
    [docked :timeline]]
   [docked-inspectors]])

(defn- panel-window [& panel]
  [:div.window (vec panel) [panels/banner]])

(defn- ^:dev/after-load mount []
  (let [k         (keyword (subs js/location.hash 1))
        panel     (panels/panels k)
        graph     (graphs/panel->id k)
        inspector (inspectors/panel->id k)]
    (rdc/render @root (cond panel     [panel-window panel]
                            graph     [panel-window graph/view graph {}]
                            inspector [panel-window panels/inspector inspector]
                            (= walk/guide k)   [panel-window walking/guide]
                            (walk/panel->n k)  [panel-window walking/view k]
                            :else     [main-window]))))

(defn- on-key [^js e]
  (when (= "Escape" (.-key e)) (dispatch! [:link/cancel])))

(defn init []
  (remote/listen!)
  (js/window.addEventListener "keydown" on-key)
  (mount))
