(ns akashi.renderer.review
  "What is on GitHub, laid out the way GitHub does: the conversation, the diffs with
  what was said about them, and the checks."
  (:require ["dompurify" :as dompurify]
            [akashi.renderer.code :as code]
            [akashi.renderer.diff :as diff]
            [akashi.renderer.facts :as facts]
            [akashi.renderer.icons :refer [icon mark]]
            [akashi.renderer.remote :refer [dispatch!]]
            [clojure.string :as str]
            [reagent.core :as r]))

(def ^:private DOMPurify (or (.-default dompurify) dompurify))

;; --- what people wrote -------------------------------------------------------

(defn clean
  "GitHub sanitized it already, but it is still what strangers wrote. Pictures would be
  loaded from elsewhere, so they become links. An id could pass for one of ours, so it
  becomes data-part."
  [html]
  (let [^js box (.sanitize DOMPurify html
                           #js {:RETURN_DOM true
                                :FORBID_TAGS #js ["style" "svg" "form" "button" "iframe" "video" "audio" "source"]
                                :FORBID_ATTR #js ["style"]})]
    (doseq [^js el (array-seq (.querySelectorAll box "[id]"))]
      (.setAttribute el "data-part" (.-id el))
      (.removeAttribute el "id"))
    (doseq [^js img (array-seq (.querySelectorAll box "img"))]
      (let [alt (.getAttribute img "alt")
            in-link? (.closest img "a")
            el (js/document.createElement (if in-link? "span" "a"))]
        (when-not in-link? (.setAttribute el "href" (or (.getAttribute img "src") "")))
        (set! (.-textContent el) (if (str/blank? alt) "image" alt))
        (.replaceWith img el)))
    (.-innerHTML box)))

(defn- prose [_ html]
  (let [cleaned (memoize clean)]
    (fn [id html]
      [:div.prose
       {:on-click (fn [^js e]
                    (when-let [^js a (.closest (.-target e) "a")]
                      (.preventDefault e)
                      (let [href (.getAttribute a "href")
                            url  (if (str/starts-with? (or href "") "/") (str "https://github.com" href) href)]
                        (when (re-find #"^https?://" (or url ""))
                          (dispatch! [:command/run {:command/type :github/open-link
                                                    :resource/id id :url url}])))))
        :dangerouslySetInnerHTML (r/unsafe-html (cleaned (or html "")))}])))

(defn- face
  "Stands in for the avatar, which would have to be loaded."
  [author]
  [:span.face {:aria-hidden true
               :style {:background (str "hsl(" (mod (hash author) 360) " 35% 38%)")}}
   (str/upper-case (subs author 0 1))])

(defn- said [id {:keys [author at state body]}]
  [:article.said {:class (when state (name (facts/tone state)))}
   [:header
    [face author]
    [:strong author]
    (when state [:span.verdict [mark (facts/tone state)] state])
    [:time.muted {:title (.toLocaleString (js/Date. at))} (facts/ago at (js/Date.now))]]
   (if (str/blank? body)
     (when-not state [:p.muted "No description."])
     [prose id body])])

;; --- code --------------------------------------------------------------------

(defn- code-line [{:keys [type old new pieces]}]
  [:tr {:class (name type)}
   [:td.num old]
   [:td.num new]
   [:td.code {:data-sign (case type :added "+" :removed "-" " ")}
    (map-indexed (fn [n [classes piece]] ^{:key n} [:span {:class classes} piece]) pieces)]])

(declare thread)

(defn- diff-table
  "`at` has the threads by [side line]."
  [_ _ _ _]
  (let [colored (memoize code/hunk-lines)]
    (fn [id path hunks at]
      (let [lang (code/language path)]
        [:table.diff
         [:tbody
          (for [[n {:keys [header lines old new]}] (map-indexed vector hunks)]
            ^{:key n}
            [:<>
             (when old [:tr.hunk [:td.num "…"] [:td.num "…"] [:td.code header]])
             (for [[m line] (map-indexed vector (colored lang lines))
                   :let [threads (mapcat at (diff/sides line))]]
               ^{:key m}
               [:<>
                [code-line line]
                (when (seq threads)
                  [:tr.threads [:td {:col-span 3}
                                (for [t threads] ^{:key (:id t)} [thread id t])]])])])]]))))

(defn- thread
  "With `hunk?`, the lines it is about come along, for when they are not around it."
  [_ {:keys [resolved? alone?]} & _]
  (let [open? (r/atom (or alone? (not resolved?)))]
    (fn [id {:keys [path line start resolved? outdated? hunk comments]} & [hunk?]]
      [:div.thread {:class (when resolved? "resolved")}
       (when (or hunk? resolved? outdated?)
         [:button.link.thread-title {:aria-expanded @open? :on-click #(swap! open? not)}
          [:span.caret (if @open? "▾" "▸")]
          [icon :comment]
          [:span.grow (when hunk? path)
           (when line (str (when hunk? ":") (when (and start (not= start line)) (str start "–")) line))
           (when-not @open? (str " " (:author (first comments))))]
          (when outdated? [:span.muted "outdated"])
          (when resolved? [:<> [mark :done] "resolved"])])
       (when @open?
         [:<>
          (when (and hunk? hunk) [diff-table id path (diff/ending 6 (diff/hunks hunk)) {}])
          (for [c comments] ^{:key (:id c)} [said id c])])])))

(defn- amounts [added removed]
  [:span.amounts {:title (str added " added, " removed " removed")}
   [:span.ok "+" added] " " [:span.bad "−" removed]
   [:span.blocks (map-indexed (fn [n b] ^{:key n} [:i {:class (name b)}]) (diff/blocks added removed))]])

(defonce ^:private viewed (r/atom {})) ; {id #{path}}, for as long as the window is open

(def ^:private file-tone
  {"added" :ok "removed" :bad "renamed" :done "modified" :warn "changed" :warn "copied" :ok})

(defn- short-path [path]
  (let [[_ dir base] (re-matches #"(.*/)?([^/]*)" path)]
    [:<> [:span.muted dir] base]))

(defn- file-box [_ _ _]
  (let [parsed (memoize diff/hunks)]
    (fn [id {:keys [path was status additions deletions patch too-large? threads anchor]} {:keys [open? toggle!]}]
      (let [seen?  (contains? (@viewed id) path)
            hunks  (when open? (parsed patch))
            {:keys [at elsewhere]} (when open? (diff/place threads hunks))]
        [:section.file {:id anchor :class (when seen? "seen")}
         [:header
          [:button.link.file-name {:aria-expanded open? :on-click toggle! :title path}
           [:span.caret (if open? "▾" "▸")]
           [:span {:title status} [mark (file-tone status :off)]]
           [:span.where-in [:bdi (when was [:span.muted was " → "]) [short-path path]]]]
          (when (seq threads) [:span.talked [icon :comment] (count threads)])
          [amounts additions deletions]
          [:label.viewed
           [:input {:type "checkbox" :checked seen?
                    :on-change (fn [_]
                                 (swap! viewed update id (fnil (if seen? disj conj) #{}) path)
                                 (when (= seen? (not open?)) (toggle!)))}]
           "Viewed"]]
         (when open?
           [:<>
            (cond
              too-large?       [:p.muted "This diff is too large to show here."]
              (empty? hunks)   [:p.muted (if (= "renamed" status) "Renamed without changes." "Nothing to show: binary, or no change in content.")]
              :else            [diff-table id path hunks at])
            (when (seq elsewhere)
              [:div.elsewhere (for [t elsewhere] ^{:key (:id t)} [thread id t true])])])]))))

(def ^:private lines-at-once
  "How much of a pull request is open to begin with."
  800)

(defn- open-first
  "Files from the top until there is plenty to read, and any that were discussed."
  [files seen]
  (loop [[{:keys [path additions deletions threads]} & more :as left] files, sum 0, open #{}]
    (if (empty? left)
      open
      (let [n    (+ additions deletions)
            fits? (<= (+ sum n) lines-at-once)]
        (recur more (if fits? (+ sum n) sum)
               (cond-> open
                 (and (not (seen path)) (or fits? (and (seq threads) (<= n lines-at-once)))) (conj path)))))))

(defn- files-tab [id {:keys [files threads changes]}]
  (let [by-path (group-by :path threads)
        files   (vec (map-indexed (fn [n f] (assoc f :threads (by-path (:path f)) :anchor (str "file-" n)))
                                  files))
        gone    (vals (apply dissoc by-path (map :path files)))
        open    (r/atom (open-first files (@viewed id #{})))
        toggle  (fn [path] (swap! open #(if (% path) (disj % path) (conj % path))))]
    (fn [_ _]
      (let [seen (@viewed id #{})]
        [:div.files
         [:nav {:aria-label "Files"}
          [:p.muted (str (count (filter seen (map :path files))) " / " (count files) " viewed")]
          [:ul
           (for [{:keys [path status threads anchor]} files]
             ^{:key path}
             [:li {:class (when (seen path) "seen")}
              [:button.link {:title path
                             :on-click (fn []
                                         (swap! open conj path)
                                         (r/after-render
                                          #(some-> (js/document.getElementById anchor)
                                                   (.scrollIntoView #js {:block "start"}))))}
               [mark (file-tone status :off)]
               [:span.where-in [:bdi [short-path path]]]
               (when (seq threads) [:span.talked [icon :comment] (count threads)])]])]]
         [:div.file-list
          (for [{:keys [path] :as f} files]
            ^{:key path} [file-box id f {:open? (contains? @open path) :toggle! #(toggle path)}])
          (when (< (count files) (:total changes))
            [:p.muted (str "and " (- (:total changes) (count files)) " more files, on GitHub only")])
          (when (seq gone)
            [:div.elsewhere (for [t (apply concat gone)] ^{:key (:id t)} [thread id t true])])]]))))

;; --- the rest ----------------------------------------------------------------

(defn- duration [s]
  (if (< s 60) (str s "s") (str (quot s 60) "m " (mod s 60) "s")))

(defn- step-list [items]
  [:ul.steps
   (for [[n {:keys [name state seconds steps]}] (map-indexed vector items)
         :let [tone  (facts/tone state)
               title [:<> [mark tone] [:span.grow name]
                      [:span.muted (if seconds (duration seconds) state)]]]]
     ^{:key n}
     [:li (if (seq steps)
            [:details {:open (not (#{:ok :off} tone))} [:summary title] [step-list steps]]
            [:div.step title])])])

(defn- worst [checks]
  (let [tones (set (map (comp facts/tone :state) checks))]
    (some tones [:bad :warn :busy :ok])))

(defn- conversation [id talk threads]
  (let [alone? (and (empty? talk) (= 1 (count threads)))]
    [:div.talk
     (for [c talk] ^{:key (:id c)} [said id c])
     (for [t threads] ^{:key (:id t)} [thread id (assoc t :alone? alone?) true])]))

(defn- pull-request [{:keys [files tab]}]
  (let [tab (r/atom (or tab (if (seq files) :files :talk)))]
    (fn [{:keys [talk files changes threads checks] :as look} id]
      [:div.review
       [:div.tabs {:role "tablist"}
        (doall
         (for [[k image label n] [[:talk :comment "Conversation" (+ (dec (count talk)) (count threads))]
                                  [:files :file "Files" (:total changes)]
                                  [:checks :check "Checks" (count checks)]]]
           ^{:key k}
           [:button {:role "tab" :aria-selected (= k @tab) :on-click (fn [^js e]
                                                                        (doseq [box [".review" ".detail"]]
                                                                          (some-> (.closest (.-currentTarget e) box)
                                                                                  (.scrollTo 0 0)))
                                                                        (reset! tab k))}
            (if-let [tone (and (= :checks k) (worst checks))] [mark tone] [icon image])
            label " " [:span.count n]]))
        [:span.grow]
        [:span.branches {:title (str (:head changes) " into " (:base changes))}
         (:base changes) " ← " (:head changes)]
        [amounts (:additions changes) (:deletions changes)]]
       (case @tab
         :talk   [conversation id talk threads]
         :files  [files-tab id look]
         :checks (if (seq checks) [step-list checks] [:p.muted "No checks ran."]))])))

(defn look [id {:keys [changes jobs page talk threads] :as found}]
  (cond
    changes [pull-request found id]
    jobs    [:div.review [step-list jobs]]
    page    [:div.review [prose id page]]
    :else   [:div.review [conversation id talk threads]]))
