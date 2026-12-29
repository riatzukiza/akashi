(ns akashi.renderer.code
  "Colors for code. The editor and the diffs share the parsers and the tok- classes."
  (:require ["@codemirror/lang-cpp" :refer [cpp]]
            ["@codemirror/lang-css" :refer [css]]
            ["@codemirror/lang-go" :refer [go]]
            ["@codemirror/lang-html" :refer [html]]
            ["@codemirror/lang-java" :refer [java]]
            ["@codemirror/lang-javascript" :refer [javascript]]
            ["@codemirror/lang-json" :refer [json]]
            ["@codemirror/lang-markdown" :refer [markdown]]
            ["@codemirror/lang-python" :refer [python]]
            ["@codemirror/lang-rust" :refer [rust]]
            ["@codemirror/lang-sql" :refer [sql]]
            ["@codemirror/lang-xml" :refer [xml]]
            ["@codemirror/lang-yaml" :refer [yaml]]
            ["@codemirror/language" :refer [StreamLanguage]]
            ["@codemirror/legacy-modes/mode/clojure" :refer [clojure]]
            ["@codemirror/legacy-modes/mode/diff" :as diff-mode]
            ["@codemirror/legacy-modes/mode/dockerfile" :refer [dockerFile]]
            ["@codemirror/legacy-modes/mode/lua" :refer [lua]]
            ["@codemirror/legacy-modes/mode/properties" :refer [properties]]
            ["@codemirror/legacy-modes/mode/ruby" :refer [ruby]]
            ["@codemirror/legacy-modes/mode/shell" :refer [shell]]
            ["@codemirror/legacy-modes/mode/toml" :refer [toml]]
            ["@lezer/highlight" :refer [classHighlighter highlightCode]]
            [clojure.string :as str]))

(defn- legacy [mode] #(.define StreamLanguage mode))
(defn- js-with [options] #(javascript (clj->js options)))

(def ^:private languages
  (into {} (for [[endings make]
                 {["clj" "cljs" "cljc" "edn" "bb"] (legacy clojure)
                  ["js" "mjs" "cjs" "jsx"]         (js-with {:jsx true})
                  ["ts" "mts" "cts"]               (js-with {:typescript true})
                  ["tsx"]                          (js-with {:typescript true :jsx true})
                  ["json" "jsonc" "webmanifest"]   json
                  ["css" "scss" "less"]            css
                  ["html" "htm" "vue" "svelte"]    html
                  ["md" "markdown" "mdx"]          markdown
                  ["py" "pyi"]                     python
                  ["rs"]                           rust
                  ["yml" "yaml"]                   yaml
                  ["java" "kt"]                    java
                  ["c" "h" "cc" "cpp" "hpp" "cxx"] cpp
                  ["go"]                           go
                  ["sql"]                          sql
                  ["xml" "svg" "plist"]            xml
                  ["sh" "bash" "zsh" "bashrc" "zshrc" "profile" "env"] (legacy shell)
                  ["toml"]                         (legacy toml)
                  ["ini" "conf" "cfg" "properties" "gitconfig" "editorconfig" "service"] (legacy properties)
                  ["rb" "gemfile" "rakefile"]      (legacy ruby)
                  ["lua"]                          (legacy lua)
                  ["dockerfile" "containerfile"]   (legacy dockerFile)
                  ["diff" "patch"]                 (legacy diff-mode/diff)}
                 ending endings]
             [ending make])))

(def ^:private made (atom {}))

(defn language
  "For a file name or path, as an extension for the editor. nil for plain text."
  [path]
  (let [name   (str/lower-case (last (str/split path #"/")))
        ending (last (str/split name #"\."))
        k      (cond (languages ending) ending
                     (str/starts-with? name "dockerfile") "dockerfile"
                     (str/starts-with? name ".env") "env")]
    (when k
      (or (@made k) (let [l ((languages k))] (swap! made assoc k l) l)))))

(defn- parser ^js [^js lang]
  (or (.-parser lang) (.. lang -language -parser)))

(defn lines
  "Each line of `text` as [[classes piece]]."
  [lang text]
  (if-not lang
    (mapv #(vector ["" %]) (str/split text #"\n" -1))
    (let [done (volatile! [[]])]
      (highlightCode text (.parse (parser lang) text) classHighlighter
                     (fn [piece classes]
                       (vswap! done #(conj (pop %) (conj (peek %) [classes piece]))))
                     (fn [] (vswap! done conj [])))
      @done)))

(defn hunk-lines
  "The lines of a hunk with :pieces. Both sides are read as code of their own, since
  lines that replace each other rarely make sense together."
  [lang lines-of-hunk]
  (let [side (fn [type]
               (let [own (remove #(= type (:type %)) lines-of-hunk)]
                 (zipmap own (lines lang (str/join "\n" (map :text own))))))
        old  (side :added)
        new  (side :removed)]
    (mapv #(assoc % :pieces ((if (= :removed (:type %)) old new) %)) lines-of-hunk)))
