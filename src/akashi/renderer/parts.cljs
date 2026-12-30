(ns akashi.renderer.parts
  "Small things that several panels have in them."
  (:require [akashi.renderer.kinds :as kinds]
            [akashi.renderer.remote :refer [<sub dispatch!]]))

(defn detach-button
  "Moves a panel to its own window. Closing that window brings it back."
  [panel]
  (when (false? (some-> (<sub [:detached]) (contains? panel)))
    [:button.quiet {:aria-label "Open in its own window"
                    :title      "Open in its own window"
                    :on-click   #(dispatch! [:panel/detach panel])}
     "↗"]))

(defn dot [kind]
  [:span.dot {:style {:background (get-in kinds/style [kind :color])}}])
