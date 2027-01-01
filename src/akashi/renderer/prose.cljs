(ns akashi.renderer.prose
  "Markdown as elements. Built from the syntax tree, so what a file says is only ever text;
  HTML in it goes through `:html`, which has to make it safe."
  (:require [akashi.markdown :as markdown]
            [akashi.renderer.code :as code]
            [clojure.string :as str]))

(defn slug
  "What a heading is called in links to it, as on GitHub."
  [text]
  (-> ^js (str/lower-case text) (.replace (js/RegExp. "[^\\p{L}\\p{N}\\s_-]" "gu") "") str/trim (str/replace #"\s" "-")))

(def ^:private marks
  #{"HeaderMark" "QuoteMark" "ListMark" "EmphasisMark" "CodeMark" "LinkMark" "StrikethroughMark" "TableDelimiter"
    "CodeInfo" "LinkTitle" "LinkReference" "Comment" "CommentBlock" "ProcessingInstruction" "ProcessingInstructionBlock"
    "SubscriptMark" "SuperscriptMark"})

(def ^:private entities {"amp" "&" "lt" "<" "gt" ">" "quot" "\"" "apos" "'" "nbsp" "\u00a0" "copy" "©" "reg" "®"
                         "mdash" "—" "ndash" "–" "hellip" "…" "rarr" "→" "larr" "←" "middot" "·" "bull" "•" "times" "×"})

(defn- entity [written]
  (let [[_ hex decimal named] (re-matches #"&(?:#[xX]([0-9a-fA-F]{1,6})|#([0-9]{1,7})|(\w+));" written)
        n (cond hex (js/parseInt hex 16) decimal (js/parseInt decimal 10))]
    (cond (and n (<= 1 n 0x10ffff)) (js/String.fromCodePoint n)
          named                     (get entities named written)
          :else                     written)))

(def ^:private endings
  "Of files in the languages that blocks of code say they are in."
  {"clojure" "clj" "clojurescript" "cljs" "javascript" "js" "typescript" "ts" "python" "py" "shell" "sh" "console" "sh"
   "rust" "rs" "ruby" "rb" "golang" "go" "c++" "cpp" "markdown" "md" "docker" "dockerfile"})

(defn- children [^js node]
  (loop [child (.-firstChild node) found []]
    (if child (recur (.-nextSibling child) (conj found child)) found)))

(defn- named [^js node] (.-name node))
(defn- written [{:keys [text]} ^js node] (subs text (.-from node) (.-to node)))
(defn- child [node kind] (some #(when (= kind (named %)) %) (children node)))

(declare element)

(defn- between
  "What is between two places in `node`: its children, and the text around them."
  [{:keys [text] :as ctx} node from to]
  (loop [[^js c & more] (filter (fn [^js c] (and (<= from (.-from c)) (<= (.-to c) to))) (children node)) at from found []]
    (let [plain (when (< at (if c (.-from c) to)) (subs text at (if c (.-from c) to)))
          found (cond-> found plain (conj plain))]
      (if-not c
        found
        (recur more (.-to c) (cond-> found (not (marks (named c))) (conj (element ctx c))))))))

(defn- inside [ctx ^js node] (between ctx node (.-from node) (.-to node)))
(defn- blocks [ctx node] (keep #(when-not (marks (named %)) (element ctx %)) (children node)))

(defn- link
  "`entry` is what main knows about where it leads, nil if that is nowhere."
  [{:keys [entry go]} mention content]
  (if-let [{:keys [state url label folder part] :as to} (entry mention)]
    (into [:a {:href     "#"
               :class    (str "to-" (name state))
               :title    (case state
                           :web     url
                           :missing (str folder "/" label " doesn't exist yet")
                           :here    (str "#" part)
                           (str folder "/" label))
               :on-click (fn [^js e] (.preventDefault e) (go to))}]
          content)
    (into [:span] content)))

(defn- address
  "The mention a link or picture is about, looked up among the definitions if it only has a name."
  [{:keys [refs] :as ctx} node]
  (if-let [url (child node "URL")]
    [:url (markdown/unwrapped (written ctx url))]
    (let [label (some-> (child node "LinkLabel") (->> (written ctx)))
          label (if (contains? #{nil "[]"} label) (str/replace (written ctx node) #"^!|\[\]$" "") label)]
      (some->> (get refs (str/lower-case label)) (vector :url)))))

(defn- label-of
  "Where the text of a link starts and ends."
  [node]
  (let [[^js a ^js b] (filter #(= "LinkMark" (named %)) (children node))]
    [(.-to a) (.-from b)]))

(defn- code-block [ctx ^js node]
  (let [text (str/join (map #(written ctx %) (filter #(= "CodeText" (named %)) (children node))))
        info (some->> (child node "CodeInfo") (written ctx) (re-find #"^[^\s{,]+") str/lower-case)
        lang (when info (code/language (str "x." (get endings info info))))]
    [:pre {:tab-index 0}
     (into [:code]
           (mapcat (fn [line] (conj (mapv (fn [[classes piece]] [:span {:class classes} piece]) line) "\n")))
           (code/lines lang text))]))

(defn- table-row [ctx cell row]
  (into [:tr] (map #(into [cell] (inside ctx %))) (filter #(= "TableCell" (named %)) (children row))))

(defn- heading [{:keys [headings] :as ctx} ^js node level]
  (let [text (markdown/plain (written ctx node))
        base (slug text)
        used (count (filter #(= base (:base %)) @headings))
        id   (if (zero? used) base (str base "-" used))]
    (vswap! headings conj {:base base :id id :level level :text text})
    (into [(keyword (str "h" level)) {:data-heading id}] (inside ctx node))))

(defn- element [{:keys [html picture] :as ctx} ^js node]
  (let [kind (named node)]
    (case kind
      "Paragraph"                       (into [:p] (inside ctx node))
      ("ATXHeading1" "SetextHeading1")  (heading ctx node 1)
      ("ATXHeading2" "SetextHeading2")  (heading ctx node 2)
      "ATXHeading3"                     (heading ctx node 3)
      "ATXHeading4"                     (heading ctx node 4)
      "ATXHeading5"                     (heading ctx node 5)
      "ATXHeading6"                     (heading ctx node 6)
      "Blockquote"                      (into [:blockquote] (blocks ctx node))
      "BulletList"                      (into [:ul] (blocks ctx node))
      "OrderedList"                     (into [:ol {:start (js/parseInt (written ctx node) 10)}] (blocks ctx node))
      "ListItem"                        (into [:li {:class (when (child node "Task") "task")}] (blocks ctx node))
      "Task"                            (into [:p] (inside ctx node))
      "TaskMarker"                      [:input {:type "checkbox" :read-only true :disabled true
                                                 :checked (some? (re-find #"[xX]" (written ctx node)))}]
      ("FencedCode" "CodeBlock")        (code-block ctx node)
      "HorizontalRule"                  [:hr]
      "Table"                           [:table
                                         [:thead (table-row ctx :th (child node "TableHeader"))]
                                         (into [:tbody] (map #(table-row ctx :td %))
                                               (filter #(= "TableRow" (named %)) (children node)))]
      "HTMLBlock"                       (html (written ctx node))
      "HTMLTag"                         (when (re-find #"(?i)^<br\b" (written ctx node)) [:br])
      "HardBreak"                       [:br]
      "Escape"                          (subs (written ctx node) 1)
      "Entity"                          (entity (written ctx node))
      "Emphasis"                        (into [:em] (inside ctx node))
      "StrongEmphasis"                  (into [:strong] (inside ctx node))
      "Strikethrough"                   (into [:del] (inside ctx node))
      "InlineCode"                      (into [:code] (inside ctx node))
      "Link"                            (if-let [mention (address ctx node)]
                                          (let [[from to] (label-of node)] (link ctx mention (between ctx node from to)))
                                          (written ctx node))
      "Image"                           (if-let [mention (address ctx node)]
                                          (let [[from to] (label-of node) {:keys [text]} ctx]
                                            (picture ((:entry ctx) mention) (subs text from to)))
                                          (written ctx node))
      "Autolink"                        (let [url (written ctx (child node "URL"))] (link ctx [:url (markdown/unwrapped url)] [url]))
      "URL"                             (let [url (written ctx node)] (link ctx [:url (markdown/unwrapped url)] [url]))
      "WikiLink"                        (let [whole (written ctx node)
                                              {:keys [name part shown]} (markdown/wiki-parts whole)
                                              embed? (and (str/starts-with? whole "!") (re-find #"(?i)\.(png|jpe?g|gif|webp|svg|avif)$" name))
                                              entry  (:entry ctx)
                                              ctx    (assoc ctx :entry (fn [mention]
                                                                         (if (= "" name)
                                                                           {:state :here :part part}
                                                                           (cond-> (entry mention) part (assoc :part part)))))]
                                          (if embed?
                                            (picture (entry [:name name]) name)
                                            (link ctx [:name name] [(or shown (if (= "" name) part name))])))
      (if (marks kind) nil (into [:span] (inside ctx node))))))

(defn- definitions
  "The addresses of links written as [text][name], by name."
  [text ^js tree]
  (let [ctx {:text text} found (volatile! {})]
    (.iterate tree #js {:enter (fn [^js at]
                                 (when (= "LinkReference" (.-name at))
                                   (let [node (.-node at) label (child node "LinkLabel") url (child node "URL")]
                                     (when (and label url)
                                       (vswap! found update (str/lower-case (written ctx label))
                                               #(or % (markdown/unwrapped (written ctx url)))))))
                                 js/undefined)})
    @found))

(defn render
  "{:content elements :headings [{:id :level :text}]}. `with` has :entry, from a mention as in
  markdown/about to what is known of where it leads, :go for following that, :picture for
  an entry and a description, and :html for HTML."
  [text with]
  (let [front    (markdown/front-matter text)
        text     (subs text (count front))
        tree     (markdown/parse text)
        headings (volatile! [])
        ctx      (assoc with :text text :refs (definitions text tree) :headings headings)
        content  (into [:div.prose]
                       (concat (when front
                                 [[:details.front [:summary "Settings of this file"]
                                   [:pre (str/trim (str/replace front #"(?m)^---[ \t]*$" ""))]]])
                               (doall (blocks ctx (.-topNode tree)))))]
    {:content content :headings (mapv #(dissoc % :base) @headings)}))
