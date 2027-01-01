(ns akashi.renderer.pdf
  "PDFs as their pages, drawn by pdf.js when they come near. Text can be selected and links
  work; scripts and forms in them don't."
  (:require [clojure.string :as str]
            [reagent.core :as r]))

(defonce ^:private loading (atom nil))

(defn- file [name] (.-href (js/URL. (str "pdf/" name) js/document.baseURI)))

(defn- library
  "Resolves to pdf.js, which is only loaded once there is a PDF to show."
  []
  (or @loading
      (reset! loading
              (js/Promise.
               (fn [resolve reject]
                 (let [script (js/document.createElement "script")
                       fail!  (fn []
                                (reset! loading nil)
                                (.remove script)
                                (reject (js/Error. "What draws PDFs isn't there. Run `npm install` and `node scripts/pdf.mjs`.")))]
                   (set! (.-type script) "module")
                   (set! (.-src script) "pdf.mjs")
                   (set! (.-onerror script) fail!)
                   (set! (.-onload script)
                         (fn []
                           (if-let [^js lib (unchecked-get js/window "pdfLibrary")]
                             (do (unchecked-set (unchecked-get lib "GlobalWorkerOptions") "workerSrc" (file "pdf.worker.min.mjs"))
                                 (resolve lib))
                             (fail!))))
                   (.append js/document.head script)))))))

(defn- bytes-of [base64]
  (let [text (js/atob base64) bytes (js/Uint8Array. (.-length text))]
    (dotimes [i (.-length text)] (aset bytes i (.charCodeAt text i)))
    bytes))

(defn- element [kind class] (doto (js/document.createElement kind) (-> .-className (set! class))))

(defn- gone? [^js e] (contains? #{"RenderingCancelledException" "AbortException"} (.-name e)))

(defn- link!
  "Puts a link over the place on the page where it is drawn."
  [^js layer ^js viewport ^js note follow!]
  (let [url  (unchecked-get note "url")
        dest (unchecked-get note "dest")]
    (when (and (= "Link" (unchecked-get note "subtype")) (or url dest))
      (let [[x1 y1 x2 y2] (unchecked-get note "rect")
            [a b]     (.convertToViewportPoint viewport x1 y1)
            [c d]     (.convertToViewportPoint viewport x2 y2)
            part      (fn [n whole] (str (* 100 (/ n whole)) "%"))
            el        (element "a" "")
            style     (.-style el)]
        (set! (.-href el) "#")
        (set! (.-title el) (or url "Elsewhere in this document"))
        (set! (.-left style) (part (min a c) (.-width viewport)))
        (set! (.-top style) (part (min b d) (.-height viewport)))
        (set! (.-width style) (part (abs (- a c)) (.-width viewport)))
        (set! (.-height style) (part (abs (- b d)) (.-height viewport)))
        (.addEventListener el "click" (fn [^js e] (.preventDefault e) (follow! (if url {:url url} {:dest dest}))))
        (.append layer el)))))

(defn- draw!
  "Draws a page into its `sheet`. Returns what stops that and empties it again."
  [^js lib ^js document ^js sheet n follow!]
  (let [state (atom {})
        stop  (fn []
                (swap! state assoc :stopped? true)
                (some-> ^js (:task @state) .cancel)
                (some-> ^js (:text @state) .cancel)
                (some-> ^js (:page @state) .cleanup)
                (.replaceChildren sheet))]
    (-> (.getPage document n)
        (.then
         (fn [^js page]
           (when-not (:stopped? @state)
             (let [^js own  (.getViewport page #js {:scale 1})
                   _        (set! (.. sheet -style -aspectRatio) (str (.-width own) " / " (.-height own)))
                   scale    (/ (max 1 (.-clientWidth sheet)) (.-width own))
                   ^js view (.getViewport page #js {:scale scale})
                   ;; as sharp as the screen, within reason
                   dense    (min (or js/window.devicePixelRatio 1) (js/Math.sqrt (/ 16e6 (* (.-width view) (.-height view)))))
                   canvas   (element "canvas" "")
                   text     (element "div" "text-layer")
                   links    (element "div" "link-layer")]
               (set! (.-width canvas) (js/Math.floor (* dense (.-width view))))
               (set! (.-height canvas) (js/Math.floor (* dense (.-height view))))
               (.setProperty (.-style sheet) "--total-scale-factor" scale)
               (.replaceChildren sheet canvas text links)
               (let [^js task (.render page #js {:canvas canvas :viewport view :transform #js [dense 0 0 dense 0 0]})]
                 (swap! state assoc :page page :task task)
                 (js/Promise.all
                  #js [(.-promise task)
                       (.then (.getAnnotations page)
                              (fn [notes] (doseq [note notes] (link! links view note follow!))))
                       (.then (.getTextContent page)
                              (fn [content]
                                (when-not (:stopped? @state)
                                  (let [^js/Object layer (js/Reflect.construct (unchecked-get lib "TextLayer")
                                                                     #js [#js {:textContentSource content :container text :viewport view}])]
                                    (swap! state assoc :text layer)
                                    (.render ^js layer)))))]))))))
        (.catch (fn [e] (when-not (or (:stopped? @state) (gone? e)) (js/console.warn "A page can't be drawn" e)))))
    stop))

(defn- outline-of
  "[{:level :text :dest}] of the headings that a PDF lists, if it does."
  [items]
  (letfn [(under [level items]
            (mapcat (fn [^js item]
                      (cons {:level level :text (str/trim (str (unchecked-get item "title"))) :dest (unchecked-get item "dest")}
                            (when (< level 3) (under (inc level) (unchecked-get item "items")))))
                    items))]
    (vec (take 500 (filter :dest (under 1 items))))))

(defn- show!
  "Lays out the pages in `box` and draws those near what is in view. Returns what takes it all
  down. `tell!` gets {:outline :total :go!} or {:error}."
  [^js box base64 {:keys [top tell! follow!]}]
  (let [state  (atom {:drawn {}})
        sheets (atom [])
        reach! (fn [dest]
                 (let [^js document (:document @state)
                       found        (atom nil)]
                   (-> (if (string? dest) (.getDestination document dest) (js/Promise.resolve dest))
                       (.then (fn [place]
                                (reset! found place)
                                (let [at (when place (aget place 0))]
                                  (if (number? at) at (when at (.getPageIndex document at))))))
                       (.then (fn [n]
                                (when-let [^js sheet (get @sheets n)]
                                  (.then (.getPage document (inc n))
                                         (fn [^js page]
                                           (let [^js view (.getViewport page #js {:scale 1})
                                                 [_ kind a b] (if (string? dest) @found dest)
                                                 y        (case (some-> kind (unchecked-get "name")) "XYZ" b ("FitH" "FitBH") a nil)
                                                 down     (if (number? y) (/ (aget (.convertToViewportPoint view 0 y) 1) (.-height view)) 0)]
                                             (set! (.-scrollTop box) (+ (.-offsetTop sheet) (* (max 0 down) (.-offsetHeight sheet)) -12))))))))
                       (.catch (fn [_])))))
        go!    (fn [{:keys [url dest]}] (if url (follow! url) (reach! dest)))
        undraw! (fn [n] (when-let [stop (get-in @state [:drawn n])] (swap! state update :drawn dissoc n) (stop)))
        near   (js/IntersectionObserver.
                (fn [entries]
                  (doseq [^js entry entries
                          :let [^js sheet (.-target entry) n (js/Number (.. sheet -dataset -page))]]
                    (if (.-isIntersecting entry)
                      (when-not (get-in @state [:drawn n])
                        (swap! state assoc-in [:drawn n] (draw! (:lib @state) (:document @state) sheet n go!)))
                      (undraw! n))))
                #js {:root box :rootMargin "100% 0px"})
        width  (atom nil)
        sizes  (js/ResizeObserver. ; drawn for one width, so again for another
                (fn []
                  (let [now (.-clientWidth box)]
                    (when (and (pos? now) (not= now @width))
                      (let [first? (nil? @width)]
                        (reset! width now)
                        (when-not first?
                          (js/clearTimeout (:timer @state))
                          (swap! state assoc :timer
                                 (js/setTimeout (fn []
                                                  (run! undraw! (keys (:drawn @state)))
                                                  (doseq [sheet @sheets] (.unobserve near sheet) (.observe near sheet)))
                                                200))))))))]
    (-> (library)
        (.then (fn [^js lib]
                 (when-not (:over? @state)
                   (let [^js task (.getDocument lib #js {:data            (bytes-of base64)
                                                         :enableXfa       false
                                                         :isEvalSupported false
                                                         ;; the policy for pages allows none
                                                         :useWasm         false
                                                         :wasmUrl         (file "wasm/")
                                                         :verbosity       0})]
                     (swap! state assoc :lib lib :task task)
                     (.-promise task)))))
        (.then (fn [^js document]
                 (when document
                   (swap! state assoc :document document)
                   (js/Promise.all #js [document (.getPage document 1) (.catch (.getOutline document) (constantly nil))]))))
        (.then (fn [found]
                 (when (and found (not (:over? @state)))
                   (let [[^js document ^js page outline] found
                         ^js view (.getViewport page #js {:scale 1})
                         total    (.-numPages document)]
                     ;; taken to be as large as the first until they are drawn
                     (reset! sheets (mapv (fn [n]
                                            (let [sheet (element "div" "pdf-page")]
                                              (set! (.. sheet -dataset -page) (str (inc n)))
                                              (.setAttribute sheet "aria-label" (str "Page " (inc n) " of " total))
                                              (set! (.. sheet -style -aspectRatio) (str (.-width view) " / " (.-height view)))
                                              sheet))
                                          (range total)))
                     (.apply (.-append box) box (into-array @sheets))
                     (set! (.-scrollTop box) (or top 0))
                     (tell! {:total total :outline (outline-of outline) :go! go!})
                     (.observe sizes box)
                     (doseq [sheet @sheets] (.observe near sheet))))))
        (.catch (fn [^js e]
                  (when-not (:over? @state)
                    (tell! {:error (case (.-name e)
                                     "PasswordException"   "This PDF is locked with a password. Its own program can open it."
                                     "InvalidPDFException" "This is not a PDF, or it is damaged."
                                     (str "This PDF can't be shown: " (.-message e)))})))))
    (fn []
      (swap! state assoc :over? true)
      (js/clearTimeout (:timer @state))
      (.disconnect near)
      (.disconnect sizes)
      (run! undraw! (keys (:drawn @state)))
      (some-> ^js (:task @state) .destroy))))

(defn view
  "`data` is the file in base64, `top` how far you had read, and `follow!` gets the web
  addresses of links you click."
  [{:keys [data] :as options}]
  (r/with-let [about (r/atom nil)
               stop  (atom nil)
               at    (r/atom 1)
               place (fn [^js box]
                       (if box
                         (when-not @stop (reset! stop (show! box data (assoc options :tell! #(reset! about %)))))
                         (when-let [f @stop] (reset! stop nil) (f))))
               page! (fn [^js box] ; the one in the middle of what is in view
                       (let [middle (+ (.-scrollTop box) (/ (.-clientHeight box) 2))]
                         (reset! at (or (some (fn [^js el] (when (<= (.-offsetTop el) middle) (js/Number (.. el -dataset -page))))
                                              (reverse (array-seq (.-children box))))
                                        1))))]
    (let [{:keys [error total outline go!]} @about]
      [:<>
       (cond error        [:div.nothing [:p.problem error]]
             (nil? total) [:p.notice {:role "status"} "Opening the PDF…"]
             :else
             [:div.outline
              [:span.count (str @at " / " total)]
              (when (seq outline)
                [:select {:aria-label "Go to a heading" :value "" :on-change #(go! (select-keys (nth outline (js/Number (.. % -target -value))) [:dest]))}
                 [:option {:value "" :disabled true} "Headings…"]
                 (for [[n {:keys [level text]}] (map-indexed vector outline)]
                   ^{:key n} [:option {:value n} (str (str/join (repeat (dec level) "\u2003")) text)])])])
       [:div.sheet.pdf {:ref place :tab-index 0 :hidden (some? error)
                        :on-scroll (fn [^js e]
                                     (page! (.-currentTarget e))
                                     ((:on-scroll options) (.. e -currentTarget -scrollTop)))}]])))
