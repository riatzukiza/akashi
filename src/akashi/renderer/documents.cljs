(ns akashi.renderer.documents
  "Documents to read and move through: one in the middle, what links to it on its left and
  what it links to on its right."
  (:require [akashi.renderer.around :as around]
            [akashi.renderer.editor :refer [editor]]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.graph :as graph]
            [akashi.renderer.icons :refer [icon mark]]
            [akashi.renderer.kinds :as kinds]
            [akashi.renderer.parts :refer [detach-button]]
            [akashi.renderer.pdf :as pdf]
            [akashi.renderer.prose :as prose]
            [akashi.renderer.remote :refer [<sub dispatch!]]
            [akashi.renderer.review :as review]
            [akashi.renderer.ties :as ties]
            [akashi.renderer.tiles :refer [tool]]
            [clojure.string :as str]
            [reagent.core :as r]))

(defn section []
  [:section
   [:h2.with-button [:span.grow "Documents"] [detach-button :documents]]
   [:p.muted "Read your Markdown files and follow the links between them."]])

(defn- command! [type id & {:as more}]
  (dispatch! [:command/run (merge {:command/type type :resource/id id} more)]))

(defn- go!
  "Follows a link in the document `from`. A web page opens in the browser, after a question."
  [from {:keys [state id url part]}]
  (case state
    :web  (command! :github/open-link from :url url)
    :here (dispatch! [:document/open from part])
    (dispatch! [:document/open id part])))

;; --- the neighbours ----------------------------------------------------------

(def ^:private shown-at-first 60)

(defn- kind-of [{:keys [state kind]}] (case state :folder :directory :web :open :remote (case kind (nil :folder) :file :page :web kind) :file))

(defn- place
  "Where a document is, in a line."
  [{:keys [state kind title label folder]}]
  (cond (= :page kind)                           (str label folder)
        (and (= :remote state) (not (#{:file :directory} kind))) (str folder label)
        (and title (not= :web state))                            (str folder "/" label)
        :else                                                    folder))

(defn- about [{:keys [state kind title status] :as entry}]
  (str/join "\n" (remove nil? [title (place entry) status
                               (when (= :remote state) (if (= :page kind) "On the web. It is fetched when you go there" "On GitHub"))
                               (when (= :missing state) "Doesn't exist yet")])))

(defn- detail
  "What tells it from others of the same name, in a word."
  [{:keys [kind title label folder]}]
  (cond (and (= :page kind) title) label
        :else                      (last (remove str/blank? (str/split (str folder) #"[/?]")))))

(def ^:private ways
  "To show what a document is linked to, as [way icon label]."
  [["around" :around "What is linked to this one"]
   ["all" :workflow "All documents and websites on the graph"]
   ["lists" :stacked "What is linked to this one, as lists"]])

(defonce ^:private way (r/atom (or (some #{(js/localStorage.getItem "documents-way")} (map first ways)) "around")))

(defn- show-as! [w]
  (js/localStorage.setItem "documents-way" w)
  (reset! way w))

(defn- neighbour [{:keys [state title label status] :as entry} go]
  [:button.row {:class    (when state (str "to-" (name state)))
                :title    (about entry)
                :on-click #(go entry)}
   [icon (kind-of entry) (get-in kinds/style [(kind-of entry) :color])]
   [:span.row-text (or title label)
    [:span.place [:bdi (when status [:span.status-word status " "]) (place entry)]]]])

(defn- side [_ _ _ _]
  (r/with-let [all? (r/atom false)]
    (fn [class heading entries go]
      [:nav {:class [class "side"] :aria-label heading}
       [:h2 heading " " [:span.count (count entries)]]
       [:ul
        (for [[n entry] (map-indexed vector (if @all? entries (take shown-at-first entries)))]
          ^{:key n} [:li [neighbour entry go]])]
       (when (and (not @all?) (< shown-at-first (count entries)))
         [:button.quiet {:on-click #(reset! all? true)} (str "Show all " (count entries))])])))

(defn- neighbours
  "What it links to, each once, those that are there first."
  [out]
  (let [each (vals (reduce (fn [m {:keys [id url] :as e}] (let [k (or id url)] (if (contains? m k) m (assoc m k e))))
                           (array-map) (remove #(= :here (:state %)) out)))]
    (concat (remove #(= :web (:state %)) each) (filter #(= :web (:state %)) each))))

;; --- the document ------------------------------------------------------------

(defn- picture [{:keys [id state url] :as entry} text go]
  (let [text (if (str/blank? text) "picture" text)]
    (cond
      (nil? entry)     [:span text]
      (= :remote state) [:a.to-remote {:href "#" :on-click (fn [^js e] (.preventDefault e) (go entry))} text]
      ;; loading it would tell whoever has it that you read this
      (= :web state)   [:a.to-web {:href "#" :title url :on-click (fn [^js e] (.preventDefault e) (.stopPropagation e) (go entry))} text]
      (= :file state)  (if-let [data (<sub [:documents/picture id])] [:img {:src data :alt text}] [:span.muted text])
      :else            [:span.muted (str text " (missing)")])))

(defn- html [go text]
  [:div {:on-click (fn [^js e]
                     (when-let [^js a (.closest (.-target e) "a")]
                       (.preventDefault e)
                       (let [url (or (.getAttribute a "href") "")]
                         (when (re-find #"^https?://" url) (go {:state :web :url url})))))
         :dangerouslySetInnerHTML (r/unsafe-html (review/clean text))}])

(defonce ^:private places (atom {})) ; {id how far you had read}, for as long as the window is open

(defn- reveal!
  "Scrolls to a heading, called by its text or by its slug."
  [^js box part]
  (when-let [^js el (let [wanted #{part (prose/slug part)}]
                      (some #(when (wanted (.getAttribute ^js % "data-heading")) %)
                            (array-seq (.querySelectorAll box "[data-heading]"))))]
    (.scrollIntoView el)
    true))

(defn- text-of
  "The text, drawn again only when it or where its links lead changed."
  [_]
  (let [box    (atom nil)
        last-one (atom nil)
        draw   (fn [id text out]
                 (let [by (into {} (map (juxt :mention identity)) out)
                       go #(go! id %)]
                   (prose/render text {:entry   by
                                       :go      go
                                       :html    (fn [text] [html go text])
                                       :picture (fn [entry text] [picture entry text go])})))
        drawn  (fn [& args]
                 (:drawn (swap! last-one #(if (= args (:args %)) % {:args args :drawn (apply draw args)}))))
        arrive! (fn [{:keys [id part]}]
                  (when-not (and part (reveal! @box part))
                    (set! (.-scrollTop ^js @box) (if part 0 (get @places id 0)))))]
    (r/create-class
     {:display-name "document-text"
      :component-did-mount  (fn [this] (arrive! (r/props this)))
      :component-did-update (fn [this [_ old]]
                              (let [now (r/props this)] (when (not= (:visit old) (:visit now)) (arrive! now))))
      :reagent-render
      (fn [{:keys [id text out]}]
        (let [{:keys [content headings]} (drawn id text out)]
          [:<>
           (when (next headings)
             [:select.outline {:aria-label "Go to a heading" :value ""
                               :on-change  #(reveal! @box (.. % -target -value))}
              [:option {:value "" :disabled true} "Headings…"]
              (for [{:keys [id level text]} headings]
                ^{:key id} [:option {:value id} (str (str/join (repeat (dec level) "\u2003")) text)])])
           [:div.sheet {:ref       #(when % (reset! box %))
                        :tab-index 0
                        :on-scroll #(swap! places assoc id (.. % -target -scrollTop))}
            content]]))})))

(defn- talk
  "An issue, a pull request or a web page. Links in it to other documents are followed here; the rest go the
  way they go in an inspector."
  [{:keys [id title label status out]} look]
  (let [by (into {} (map (juxt :mention identity)) out)]
    [:div.sheet.detail {:tab-index 0
                        :on-click-capture
                        (fn [^js e]
                          (when-let [^js a (.closest (.-target e) ".prose a")]
                            (let [href (or (.getAttribute a "href") "")
                                  {:keys [state] :as entry} (by [:url href])]
                              (cond
                                (str/starts-with? href "#")
                                (let [part (try (js/decodeURIComponent (subs href 1)) (catch :default _ (subs href 1)))]
                                  (.preventDefault e) (.stopPropagation e)
                                  (some-> (.querySelector (.-currentTarget e) (str "[data-part=\"" (js/CSS.escape part) "\"]"))
                                          .scrollIntoView))

                                (#{:remote :file} state)
                                (do (.preventDefault e) (.stopPropagation e)
                                    (go! id entry))))))}
     [:h1 (or title label) " " (when title [:span.muted label])]
     (when status [:p.state [mark (facts/tone status)] " " status])
     [review/look id (assoc look :tab :talk)]]))

(defn- pages [id]
  (let [data (<sub [:documents/pdf id])]
    (case data
      nil   [:p.muted {:role "status"} "Opening the PDF…"]
      :none [:p.muted "This PDF is too large to show here, or can't be read."]
      ^{:key id} [pdf/view {:data      data
                            :top       (get @places id 0)
                            :on-scroll #(swap! places assoc id %)
                            ;; some are for your browser only, such as those on your own network
                            :follow!   (fn [url] (dispatch! [:document/open (str "web:" url)]))}])))

(defn- elsewhere [{{:keys [id kind url markdown? folder? out label] :as page} :page :keys [part visit]}]
  (let [{:keys [text look error read-only] :as found} (<sub [:documents/remote])]
    (cond
      (not= id (:id found)) [:p.muted {:role "status"} (if (= :page kind) "Fetching the page…" "Asking GitHub…")]
      error                 [:div.nothing [:p.problem error]
                             [:button {:on-click #(command! :github/open-link id :url url)} "Open in your browser"]]
      (:pdf found)          ^{:key id} [pages id]
      look                  ^{:key id} [talk page look]
      folder?               [:p.muted "A folder on GitHub. What is in it is on the right."]
      markdown?             ^{:key id} [text-of {:id id :text text :out out :part part :visit visit}]
      :else                 [:div.detail [editor {:id id :name label :text text :read-only read-only}]])))

(defn middle
  "A file. `why` says why it can't be changed here, and `line` is where to go in one that isn't Markdown."
  [{{:keys [id state label markdown? pdf? out modified path]} :page :keys [part visit editing? ready? line why]}]
  (let [{:keys [text error version read-only draft] :as found} (<sub [:inspection id])
        text? (and text (or version read-only))]
    (case state
      :outside [:p.muted "This is in no folder that you added."]
      :folder  [:p.muted "A folder. What is in it is on the right."]
      :missing [:div.nothing
                [:p (str "“" label "” doesn't exist yet.")]
                (when markdown? [:button.primary {:on-click #(command! :document/create id)} "Create it"])]
      (cond
        pdf?                       ^{:key id} [pages id]
        (not= id (:id found))      [:p.muted {:role "status"} "Loading…"]
        error                      [:p.problem error]
        (not text?)                [:p.muted (or text "There is no text in this.")]
        (or editing? (not markdown?))
        [:div.detail [editor {:id id :name path :text text :version version :modified modified :draft draft
                              :line line :visit visit
                              :read-only (or read-only (when-not editing? (or why "press Edit to change it")))}]]
        :else
        [:<>
         (when (and draft (not why)) [:p.notice "You have changes here that aren't saved. " [:button {:on-click #(dispatch! [:document/edit true])} "Go on editing"]])
         (when read-only [:p.notice (str "Read-only: " read-only)])
         (when-not ready? [:p.notice {:role "status"} "Looking up where the links lead…"])
         ^{:key id} [text-of {:id id :text text :out out :part part :visit visit}]]))))

;; --- finding one -------------------------------------------------------------

(defn- results [text close!]
  (let [{:keys [total all address]} (<sub [:documents/found text])
        open! (fn [id] (dispatch! [:document/open id]) (close!))]
    [:div.results
     (when address
       [:button.row {:on-click #(open! (:id address))}
        [icon (if (= :page (:kind address)) :web :github-repo)] [:span.row-text (if (= :page (:kind address)) "Read this page" "Open from GitHub") [:span.place [:bdi (place address)]]]])
     [:h2 (if (str/blank? text) "Changed last" "Found") " " [:span.count total]]
     [:ul
      (for [{:keys [id label title modified] :as entry} all]
        ^{:key id}
        [:li [:button.row {:on-click #(open! id)}
              [icon (kind-of entry) (get-in kinds/style [(kind-of entry) :color])]
              [:span.row-text (or title label) [:span.place [:bdi (place (update entry :title #(or % label)))]]]
              (when (pos? (or modified 0)) [:time.count (facts/ago modified (js/Date.now))])]])
      (cond (zero? (or total 0))    [:li.muted "None like that."]
            (< (count all) total)   [:li.count (str "+" (- total (count all)) " more")])]]))

(defn- bar [{:keys [page known trail at editing?]} finding? find! text]
  (let [{:keys [id state kind label title url own github]} page
        step #(dispatch! [:document/step %])
        file? (= :file state)]
    [:header.bar-above
     [:div.toolbar
      [:button.tool {:aria-label "Back" :disabled (not (pos? at)) :on-click #(step -1)
                     :title (str "Back" (when (pos? at) (str " to " (get trail (dec at)))) " (Alt+Left)")} "←"]
      [:button.tool {:aria-label "Forward" :disabled (>= (inc at) (count trail)) :on-click #(step 1)
                     :title "Forward (Alt+Right)"} "→"]]
     [:input {:type "search" :placeholder "Find a document (Ctrl+K)" :aria-label "Find a document"
              :value       (if finding? @text "")
              :on-focus    #(when-not finding? (reset! text "") (find! true))
              :on-change   (fn [e] (reset! text (.. e -target -value)) (find! true))
              :on-key-down (fn [^js e]
                             (case (.-key e)
                               "Escape" (do (find! false) (.blur (.-target e)))
                               "Enter"  (when-let [^js one (some-> (.closest (.-target e) ".documents") (.querySelector ".results .row"))]
                                          (.blur (.-target e))
                                          (.click one))
                               nil))}]
     (when id
       [:<>
        [:div.name.grow {:title (place (assoc page :title label))} [:strong (or title label)] " " [:span.muted (place (assoc page :title label))]]
        (when file?
          [:div.toolbar
           [tool :edit (if editing? "Back to reading" "Edit") {:aria-pressed editing? :on-click #(dispatch! [:document/edit (not editing?)])}]
           (when (<sub [:emacs/summary]) [tool :buffer "Open in Emacs" {:on-click #(command! :file/edit id)}])
           [tool :open "Open with its program" {:on-click #(command! :file/open id)}]
           (when github [tool :github-repo "See it as it is on GitHub" {:on-click #(dispatch! [:document/open github])}])
           [tool :directory "Show in folder" {:on-click #(command! :file/reveal id)}]
           (when known [tool :commit "Show it on the graph" {:on-click #(dispatch! [:resource/select known :documents])}])])
        (when (= :remote state)
          [:div.toolbar
           [tool :open "Open in your browser" {:on-click #(command! :github/open-link id :url url)}]
           (when own [tool :file "Open your own copy" {:on-click #(dispatch! [:document/open own])}])
           (when known [tool :commit "Show it on the graph" {:on-click #(dispatch! [:resource/select known :documents])}])])
        [:div.toolbar {:role "group" :aria-label "Show"}
         (for [[w k label] ways]
           ^{:key w} [tool k label {:aria-pressed (= w @way) :on-click #(show-as! w)}])]
        [ties/of-view :documents]])]))

(defn panel []
  (r/with-let [finding (r/atom nil) ; where you were when you began to, as going anywhere ends it
               text    (r/atom "")
               el      (atom nil)
               close!  (fn [] (reset! finding nil) (reset! text ""))
               on-key  (fn [^js e]
                         (let [step (when (.-altKey e) ({"ArrowLeft" -1 "ArrowRight" 1} (.-key e)))]
                           (cond
                             step (do (.preventDefault e) (dispatch! [:document/step step]))
                             (and (.-ctrlKey e) (= "k" (.-key e)))
                             (do (.preventDefault e) (some-> ^js @el (.querySelector "input[type=search]") .focus)))))
               _       (js/window.addEventListener "keydown" on-key)]
    (let [{:keys [page ready? progress visit editing?] :as shown} (<sub [:documents/view])
          {:keys [id out in state]} page
          here     [visit editing?]
          finding? (= here @finding)]
      [:aside.documents {:ref #(when % (reset! el %))}
       [bar shown finding? #(reset! finding (when % here)) text]
       (when progress
         [:p.notice {:role "status"} (str "Reading your documents: " (:done progress) " of " (:of progress))])
       (cond
         (nil? shown)                [:p.muted {:role "status"} "Loading…"]
         (and (nil? id) (not ready?)) [:p.muted {:role "status"} "Looking for documents…"]
         (or finding? (nil? id))     [results @text close!]
         :else
         [:div.linked {:class (when (not= "lists" @way) "mapped")}
          (case @way
            "all"
            ^{:key "all"}
            [:div.all [graph/about "documents" {:source   :documents
                                                :name     "Graph of all documents"
                                                :selected (:known shown)
                                                :choose   #(dispatch! [:document/choose %])
                                                :here     "This document"
                                                :all      "All documents"}]]
            "around"
            ^{:key "around"}
            [around/view {:page    page
                          :among   (:among shown)
                          :folder? (or (= :folder state) (:folder? page))
                          :draw    (fn [e] (let [k (kind-of e)] {:kind k :color (get-in kinds/style [k :color]) :about (about e) :state (:state e) :detail (detail e)}))
                          :go      #(go! id %)}]
            ^{:key (str "in " id)} [side "in" "Links here" in #(go! id %)])
          ^{:key "article"} [:article {:aria-label (:label page)} ^{:key id} [(if (= :remote state) elsewhere middle) shown]]
          (when (= "lists" @way)
            ^{:key (str "out " id)} [side "out" (if (or (= :folder state) (:folder? page)) "In this folder" "Links to") (neighbours out) #(go! id %)])])])
    (finally (js/window.removeEventListener "keydown" on-key))))
