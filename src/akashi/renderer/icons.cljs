(ns akashi.renderer.icons
  "Line icons on a 16 by 16 grid, in the color of the text around them.")

(def ^:private paths
  {;; kinds of resources
   :directory    "M1.5 12.5v-9h4.5l1.5 2h7v7z"
   :file         "M3.5 1.5h6l3 3v10h-9zM9.5 1.5v3h3"
   :process      "M4 4h8v8H4zM6 1.5V4M10 1.5V4M6 12v2.5M10 12v2.5M1.5 6H4M1.5 10H4M12 6h2.5M12 10h2.5"
   :repo         "M3 13V3a1.5 1.5 0 0 1 1.5-1.5H13v13H4.5A1.5 1.5 0 0 1 3 13a1.5 1.5 0 0 1 1.5-1.5H13"
   :branch       "M4.5 5.5v5M11.5 6.5c0 3-7 1.5-7 4M4.5 5.5a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM11.5 6.5a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM4.5 14.5a2 2 0 1 0 0-4 2 2 0 0 0 0 4z"
   :commit       "M1 8h4M11 8h4M8 11a3 3 0 1 0 0-6 3 3 0 0 0 0 6z"
   :container    "M1.5 4h13v8.5h-13zM5 6.5V10M8 6.5V10M11 6.5V10"
   :image        "M8 1.5L14.5 5 8 8.5 1.5 5zM1.5 8L8 11.5 14.5 8M1.5 11L8 14.5l6.5-3.5"
   :missing      "M1.5 12.5v-9h4.5l1.5 2h7v7zM6 7.5l4 3.5M10 7.5L6 11"
   :project      "M2 2h5v5H2zM9 2h5v5H9zM2 9h5v5H2zM9 9h5v5H9z"
   :package      "M8 1.5l6 3v7l-6 3-6-3v-7zM2 4.5l6 3 6-3M8 7.5v7"
   :namespace    "M6 2C3 2 5.5 7 2.5 8c3 1 .5 6 3.5 6M10 2c3 0 .5 5 3.5 6-3 1-.5 6-3.5 6"
   :github-repo  "M4.5 12.5a3.5 3.5 0 0 1-.3-7 4 4 0 0 1 7.6 1 3 3 0 0 1-.3 6z"
   :issue        "M8 14.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM8 4.5v4M8 11v.5"
   :pull-request "M4 5.5v5M12 10.5V6a2 2 0 0 0-2-2H7.5M9.5 2l-2 2 2 2M4 5.5a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM4 14.5a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM12 14.5a2 2 0 1 0 0-4 2 2 0 0 0 0 4z"
   :comment      "M1.5 2.5h13v8.5H7l-3 3v-3H1.5z"
   :review       "M1.5 2.5h13v8.5H7l-3 3v-3H1.5zM5.5 6.5l2 2 3.5-3.5"
   :thread       "M1.5 2h9v6H5L2.5 10V8h-1zM12.5 5.5h2v6h-1v2l-2.5-2H6.5V10"
   :workflow     "M1.5 2h5v5h-5zM9.5 9h5v5h-5zM4 7v4.5h5.5"
   :run          "M8 14.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM6.5 5.5v5l4-2.5z"
   :runner       "M2 2.5h12v4.5H2zM2 9h12v4.5H2zM4.5 4.75h1M4.5 11.25h1"
   :alert        "M8 1.5l5.5 2v4c0 3.5-2.5 6-5.5 7-3-1-5.5-3.5-5.5-7v-4zM8 5v3.5M8 10.5v.5"
   :race         "M3 14.5v-13M3 2.5h10.5l-2.5 3 2.5 3H3"
   :case         "M8 14.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM8 10.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z"
   :solution     "M5.5 13h5M6 14.8h4M5.5 11c0-2-2.5-2.5-2.5-5.2a5 5 0 0 1 10 0c0 2.7-2.5 3.2-2.5 5.2z"
   :category     "M8 1.5l3.5 5.5h-7zM2 9.5h5v5H2zM11.5 14.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z"
   :session      "M3 5.5h10v8H3zM8 5.5v-3M8 2.5h.1M6 8.5v1.5M10 8.5v1.5M1 8.5v2M15 8.5v2"
   :note         "M2.5 2.5h11v7l-4 4h-7zM13.5 9.5h-4v4"
   :window       "M1.5 2.5h13v11h-13zM1.5 5.5h13"
   :desktop      "M1.5 2.5h13v9h-13zM5.5 14.5h5M8 11.5v3M8 2.5v9"
   :frame        "M1.5 2.5h13v11h-13zM1.5 11h13M4 5.5l2.5 1.7L4 9"
   :buffer       "M2.5 1.5h11v13h-11zM5 5h6M5 8h6M5 11h3"
   :layer        "M8 2l6.5 3.5L8 9 1.5 5.5zM1.5 9.5L8 13l6.5-3.5"
   :elisp        "M8 1.5l6 3v7l-6 3-6-3v-7zM5.5 11l2.5-6 2.5 6"
   :command      "M2 3l5 5-5 5M8.5 13H14"
   :shortcut     "M1.5 4h13v8.5h-13zM4 6.5h.5M7.7 6.5h.5M11.5 6.5h.5M5 10h6"
   ;; how windows share a container
   :splith       "M1.5 2.5h13v11h-13zM8 2.5v11"
   :splitv       "M1.5 2.5h13v11h-13zM1.5 8h13"
   :tabbed       "M1.5 5.5h13v8h-13zM1.5 5.5v-3h13v3M6 2.5v3M10.5 2.5v3"
   :stacked      "M1.5 8.5h13v5h-13zM1.5 8.5v-6h13v6M1.5 5.5h13"
   :float        "M1.5 2.5h9v7h-9zM5.5 9.5v4h9v-7h-4"
   ;; facts
   :clock        "M8 14.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM8 4.5V8l2.5 1.5"
   :size         "M2 13.5h12M3.5 11V8M8 11V5M12.5 11V2.5"
   :number       "M6 2L4.5 14M11.5 2L10 14M2.5 5.5h11.5M2 10.5h11.5"
   :person       "M8 7.5a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM2 14.5c0-6 12-6 12 0"
   :eye          "M1 8c3-6 11-6 14 0-3 6-11 6-14 0zM8 10a2 2 0 1 0 0-4 2 2 0 0 0 0 4z"
   :lock         "M3 7.5h10v7H3zM5 7.5V5a3 3 0 0 1 6 0v2.5"
   ;; actions
   :open         "M9 2h5v5M14 2L7.5 8.5M12 9.5V14H2V4h4.5"
   :web          "M8 14.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM1.5 8h13M8 1.5c-4.5 4-4.5 9 0 13M8 1.5c4.5 4 4.5 9 0 13"
   :site         "M8 14.5a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13zM1.5 8h13M8 1.5c-4.5 4-4.5 9 0 13M8 1.5c4.5 4 4.5 9 0 13"
   :page         "M1.5 2.5h13v11h-13zM1.5 5.5h13M4 8.5h8M4 11h5"
   :server       "M3 2.5h10v4H3zM3 9.5h10v4H3zM5.5 4.5v.1M5.5 11.5v.1"
   :channel      "M6 2L4.5 14M11.5 2L10 14M2.5 5.5h11.5M2 10.5h11.5"
   :message      "M2 2.5h12v8.5H7L4 14v-3H2zM5 5.5h6M5 8h4"
   :attachment   "M12.5 7.5l-5 5a3 3 0 0 1-4.300-4.300l6-6a2 2 0 0 1 2.900 2.900l-5.700 5.700a.9.9 0 0 1-1.400-1.400l5-5"
   :member       "M8 8a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM2.5 14c.5-3 2.500-4.500 5.500-4.500s5 1.500 5.500 4.500"
   :around       "M8 10a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM2.5 5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM2.5 14a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM13.5 9.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM3.7 4.5L6.4 6.8M3.7 11.5L6.4 9.2M10 8h2"
   :read         "M8 4C6 2.5 3.5 2.5 1.5 3v10c2-.5 4.5-.5 6.5 1 2-1.5 4.5-1.5 6.5-1V3C12.5 2.5 10 2.5 8 4zM8 4v10"
   :expand       "M9.5 2H14v4.5M14 2L9 7M6.5 14H2V9.5M2 14l5-5"
   :trash        "M2 4h12M6 4V2h4v2M3.5 4l.7 10.5h7.6L12.5 4M6.5 7v4.5M9.5 7v4.5"
   :edit         "M2 14l1-4 8-8 3 3-8 8zM9 4l3 3"
   :stop         "M3.5 3.5h9v9h-9z"
   :kill         "M5 1.5h6L14.5 5v6L11 14.5H5L1.5 11V5zM5.5 5.5l5 5M10.5 5.5l-5 5"
   :pause        "M5 3v10M11 3v10"
   :play         "M4 2.5v11l9-5.5z"
   :restart      "M13.5 8A5.5 5.5 0 1 1 11.5 3.7M12 1v3.2H8.8"
   :stage        "M2 2h12v12H2zM8 5v6M5 8h6"
   :fetch        "M8 1.5V10M4.5 6.5L8 10l3.5-3.5M2 13.5h12"
   :save         "M2 2h9l3 3v9H2zM5 2v4h5V2M4.5 14V9.5h7V14"
   :dock         "M2 2h12v12H2zM10 5L6 9M6 5.5V9h3.5"
   :check        "M2.5 8.5l3.5 4 7.5-9"
   :switch       "M2 5h11M10 2l3 3-3 3M14 11H3M6 8l-3 3 3 3"
   :tag          "M1.5 1.5H8l6.5 6.5L8 14.5 1.5 8zM5 5v.1"
   :link         "M6.5 9.5l3-3M7 4.5L9 2.5a3 3 0 0 1 4.5 4.5l-2 2M9 11.5l-2 2A3 3 0 0 1 2.5 9l2-2"})

(defn icon
  "Decoration: whatever it stands for has to be in a label or title beside it."
  ([k] (icon k nil))
  ([k color]
   [:svg.icon {:viewBox "0 0 16 16" :aria-hidden true :style (when color {:color color})}
    [:path {:d (paths k "M8 8.1V8")}]]))

(defn mark
  "A tone as a shape, so that it doesn't take color vision to tell them apart."
  [tone]
  [:svg.mark {:viewBox "0 0 10 10" :aria-hidden true :class (name tone)}
   (case tone
     :ok   [:circle {:cx 5 :cy 5 :r 4}]
     :bad  [:path {:d "M5 .5l4.7 8.7H.3z"}]
     :warn [:path {:d "M1.2 1.2h7.6v7.6H1.2z"}]
     :busy [:<> [:circle.hollow {:cx 5 :cy 5 :r 3.5}] [:path {:d "M5 1.5a3.5 3.5 0 0 1 0 7z"}]]
     :done [:path {:d "M5 .2L9.8 5 5 9.8.2 5z"}]
     [:circle.hollow {:cx 5 :cy 5 :r 3.2}])])
