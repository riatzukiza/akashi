(ns akashi.renderer.editor
  "A text editor for one file, with vim keys unless you turn them off. What you type is
  kept by the main process until you save it, so looking elsewhere loses nothing."
  (:require ["@codemirror/commands" :refer [defaultKeymap history historyKeymap indentWithTab]]
            ["@codemirror/language" :refer [bracketMatching indentOnInput indentUnit
                                            syntaxHighlighting]]
            ["@codemirror/search" :refer [highlightSelectionMatches search searchKeymap]]
            ["@codemirror/state" :refer [Compartment EditorState Prec]]
            ["@codemirror/view" :refer [drawSelection EditorView highlightActiveLine
                                        highlightActiveLineGutter keymap lineNumbers]]
            ["@lezer/highlight" :refer [classHighlighter]]
            ["@replit/codemirror-vim" :refer [Vim vim]]
            [akashi.renderer.code :as code]
            [akashi.renderer.remote :refer [dispatch!]]
            [reagent.core :as r]))

(defonce ^:private vim? (r/atom (not= "off" (js/localStorage.getItem "vim"))))

(defn- toggle-vim! []
  (swap! vim? not)
  (js/localStorage.setItem "vim" (if @vim? "on" "off")))

;; vim's own commands are global, so they look up which editor they were typed in
(defonce ^:private open (js/WeakMap.)) ; EditorView to {:save! :reload!}

(defn- ex! [name prefix f]
  (.defineEx Vim name prefix (fn [^js cm params] (some-> (.get open (.-cm6 cm)) (f params)))))

(ex! "write" "w" (fn [{:keys [save!]} _] (save!)))
(ex! "update" "up" (fn [{:keys [save!]} _] (save!)))
(ex! "edit" "e" (fn [{:keys [reload!]} ^js params]
                  (if (= "!" (some-> (.-argString params) .trim))
                    (reload!)
                    (dispatch! [:toast/error ":e! drops your edits and loads the file again"]))))

(def ^:private keep-ms 300)

(defn- set-text! [^js view text]
  (.dispatch view #js {:changes   #js {:from 0 :to (.. view -state -doc -length) :insert text}
                       :selection #js {:anchor (min (.. view -state -selection -main -head)
                                                    (count text))}}))

(defn- go-to-line! [^js view n]
  (let [doc  (.. view -state -doc)
        line (.line doc (min n (.-lines doc)))]
    (.dispatch view #js {:selection #js {:anchor (.-from line)}
                         :effects   (.scrollIntoView EditorView (.-from line) #js {:y "center"})})))

(defn- vim-keys [] (if @vim? (vim #js {:status true}) #js []))

(defn- editor*
  "`props`: :id, :name, :text, :version, :read-only, :modified, a :draft, and a :line to go to, again with each other :visit."
  [{:keys [id name text version read-only draft line]}]
  (let [draft   (when (not= text (:text draft)) draft)
        el      (atom nil)
        view    (atom nil)
        keys*   (Compartment.)
        timer   (atom nil)
        ;; what is on disk as far as we know, and the version edits are based on
        base    (atom {:text (when-not draft text) :version (:version draft version)})
        saving  (atom nil)
        latest  (atom {:text text :version version})
        dirty?  (r/atom (some? draft))
        text-of #(.. ^js @view -state -doc toString)
        keep!   (fn []
                  (js/clearTimeout @timer)
                  (when @timer
                    (reset! timer nil)
                    (dispatch! [:draft/keep id (when @dirty?
                                                 {:text (text-of) :version (:version @base)})])))
        later!  (fn []
                  (js/clearTimeout @timer)
                  (reset! timer (js/setTimeout keep! keep-ms)))
        rebase! (fn [now]
                  (reset! base now)
                  (reset! dirty? (not= (:text now) (text-of)))
                  (later!))
        save!   (fn []
                  (when-not read-only
                    (keep!)
                    (reset! saving (text-of))
                    (dispatch! [:command/run {:command/type :file/write :resource/id id
                                              :version (:version @base) :text @saving}]))
                  true)
        reload! (fn []
                  (set-text! @view (:text @latest))
                  (rebase! @latest)
                  (dispatch! [:resource/inspect id]))
        ;; the file was read again
        arrive! (fn [{:keys [text] :as now}]
                  (reset! latest now)
                  (cond
                    (= text (text-of))  (rebase! now)
                    (not @dirty?)       (do (set-text! @view text) (rebase! now))
                    ;; typed on while it was being saved
                    (= text @saving)    (rebase! now)
                    ;; someone else changed it: keep the old version, so that saving is refused
                    :else               nil))]
    (r/create-class
     {:display-name "editor"
      :component-did-mount
      (fn [_]
        (let [lang (code/language name)
              v (EditorView.
                 #js {:parent @el
                      :doc    (or (:text draft) text)
                      :extensions
                      (to-array
                       (remove nil?
                               [(.of keys* (vim-keys)) ; before all other keys
                                (.highest Prec (.of keymap #js [#js {:key "Mod-s" :run save!}]))
                                (lineNumbers) (highlightActiveLine) (highlightActiveLineGutter)
                                (drawSelection) (history) (bracketMatching) (indentOnInput)
                                (highlightSelectionMatches) (search #js {:top true})
                                (.of indentUnit (if (re-find #"(?m)^\t" text) "\t" "  "))
                                (syntaxHighlighting classHighlighter)
                                lang
                                (.of (.-readOnly EditorState) (some? read-only))
                                (.of (.-contentAttributes EditorView) #js {:aria-label name})
                                (.of keymap (.concat #js [indentWithTab] searchKeymap historyKeymap
                                                     defaultKeymap))
                                (.of (.-updateListener EditorView)
                                     (fn [^js u]
                                       (when (.-docChanged u)
                                         (reset! dirty? (not= (:text @base) (text-of)))
                                         (later!))))
                                (.domEventHandlers EditorView
                                                   #js {:blur (fn [_ _] (keep!) false)})]))})]
          (reset! view v)
          (.set open v {:save! save! :reload! reload!})
          (when line (go-to-line! v line))))
      :component-did-update
      (fn [this [_ old]]
        (let [{:keys [modified] :as new} (r/props this)
              now (select-keys new [:text :version])]
          (when (not= now (select-keys old [:text :version])) (arrive! now))
          (when (and (:line new) (not= (:visit new) (:visit old))) (go-to-line! @view (:line new)))
          (when (not= modified (:modified old)) (dispatch! [:resource/inspect id]))))
      :component-will-unmount
      (fn [_]
        (keep!)
        (.destroy ^js @view))
      :reagent-render
      (fn [_]
        [:div.editor {:class (when @dirty? "dirty")}
         [:div.host {:ref #(reset! el %)}]
         [:div.status
          (cond
            read-only [:span.muted (str "Read-only: " read-only)]
            @dirty?   [:<> [:span.unsaved "● unsaved"]
                       [:button.quiet {:on-click save! :title ":w or Ctrl+S"} "Save"]
                       [:button.quiet {:on-click reload! :title ":e!"} "Discard"]]
            :else     [:span.muted "saved"])
          [:span.grow]
          [:button.quiet {:aria-pressed @vim?
                          :title        (if @vim? "Turn vim keys off" "Turn vim keys on")
                          :on-click     (fn []
                                          (toggle-vim!)
                                          (.dispatch ^js @view
                                                     #js {:effects (.reconfigure keys* (vim-keys))})
                                          (.focus ^js @view))}
           (if @vim? "vim" "vim off")]]])})))

(defn editor [{:keys [id read-only] :as props}]
  ;; not editable to editable is a different editor
  ^{:key (str id read-only)} [editor* props])
