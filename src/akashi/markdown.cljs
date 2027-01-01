(ns akashi.markdown
  "Reads Markdown, the same way for the links on the graph and for showing it. Pure."
  (:require ["@lezer/markdown" :refer [GFM parser]]
            [clojure.string :as str]))

(defn- starting
  "What matches `re`, which starts with ^, from `pos` on in the text being parsed."
  [^js cx pos re]
  (re-find re (.slice cx pos (min (.-end cx) (+ pos 400)))))

(def ^:private wiki-links
  "[[name]], [[name#heading|text]] and ![[name]]. Not [[text]](url), which is an ordinary link:
  there the inner brackets are passed over, or the parser takes them for the link."
  #js {:defineNodes #js ["WikiLink"]
       :parseInline
       #js [#js {:name   "WikiLink"
                 :before "Link"
                 :parse  (fn [^js cx next pos]
                           (if-not (or (= 91 next) (= 33 next)) ; [ or !
                             -1
                             (if-let [link (starting cx pos #"^!?\[\[[^\[\]\n]+\]\](?![(\[])")]
                               (.addElement cx (.elt cx "WikiLink" pos (+ pos (count link))))
                               (if-let [inner (when (= 91 (.char cx (dec pos)))
                                                (starting cx pos #"^\[[^\[\]\n]+\](?=\][(\[])"))]
                                 (+ pos (count inner))
                                 -1))))}]})

(def ^:private flavored (.configure ^js parser #js [GFM wiki-links]))

(defn markdown? [p] (boolean (re-find #"(?i)\.(md|markdown|mdx)$" p)))

(defn parse
  "The syntax tree of `text`."
  ^js [text]
  (.parse ^js flavored text))

(defn unwrapped
  "An address without the < > around it and the \\ in it."
  [url]
  (-> url (str/replace #"^<|>$" "") (str/replace #"\\([!-/:-@\[-`{-~])" "$1")))

(defn wiki-parts
  "{:name :part :shown} of a [[wiki link]]: the file, the heading in it, and the text to show
  if there is one. In a table, the | has a \\ before it."
  [link]
  (let [[target shown] (str/split (str/replace link #"^!?\[\[|\]\]$" "") #"\\?\|" 2)
        [name part]    (str/split target #"#" 2)]
    {:name (str/trim name) :part (some-> part str/trim not-empty) :shown (some-> shown str/trim not-empty)}))

(defn front-matter
  "The settings some programs write at the start of a file, with the lines around them."
  [text]
  (re-find #"^---\r?\n(?:[\s\S]*?\r?\n)?---[ \t]*(?:\r?\n|$)" text))

(defn- unmarked
  "A heading without what makes it one. Not by a pattern for what it ends in: that takes very
  long if there are many spaces inside."
  [text]
  (let [text  (.trimEnd (str/replace text #"^#+\s*" ""))
        line  (.lastIndexOf text "\n")
        under (when (<= 0 line) (subs text (inc line)))]
    (if (and under (re-find #"^[=-]+$" under))
      (subs text 0 line)
      (loop [end (count text)]
        (if (and (pos? end) (= "#" (.charAt text (dec end)))) (recur (dec end)) (subs text 0 end))))))

(defn plain
  "The text of a heading without most of its markup."
  [text]
  (-> (unmarked text)
      (str/replace #"!?\[([^\[\]]*)\]\([^()]*\)" "$1")
      (str/replace #"[*`]|\[\[|\]\]" "")
      str/trim))

(defn about
  "{:title :mentions}: the first heading of the highest level, and all that `text` links to or
  shows in the order it does, each once, as [:url address] or [:name name] for a [[wiki
  link]]. What is in code doesn't count."
  [text]
  (let [text  (subs text (count (front-matter text)))
        title (volatile! nil)
        found (volatile! [])]
    (.iterate ^js (parse text)
              #js {:enter (fn [^js node]
                            (let [written #(subs text (.-from node) (.-to node))]
                              (case (.-name node)
                                "URL"      (vswap! found conj [:url (unwrapped (written))])
                                "WikiLink" (when-let [name (not-empty (:name (wiki-parts (written))))]
                                             (vswap! found conj [:name name]))
                                ("ATXHeading1" "SetextHeading1") (when-not @title (vreset! title (not-empty (plain (written)))))
                                nil))
                            js/undefined)})
    {:title @title :mentions (into [] (distinct) @found)}))

(defn links
  "{:urls :names} of all that `text` mentions, see `about`."
  [text]
  (let [mentions (:mentions (about text))
        of       (fn [how] (into [] (comp (filter #(= how (first %))) (map second)) mentions))]
    {:urls (of :url) :names (of :name)}))
