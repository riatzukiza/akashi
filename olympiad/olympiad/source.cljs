(ns olympiad.source
  "From a place in compiled JavaScript to the function in the source that it was."
  (:require ["node:fs" :as fs]
            ["node:path" :as path]
            ["node:url" :as url]
            [clojure.string :as str]))

(def ^:private digits
  "By character code."
  (let [all (js/Array. 128)]
    (doseq [[i c] (map-indexed vector "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/")] (aset all (.charCodeAt c 0) i))
    all))

(defn mapped
  "The `mappings` of a source map: for each generated line, an array of [column source line],
  counted from 0."
  [^string mappings]
  (let [lines #js [] state #js [0 0 0 0 0] n (.-length mappings)]
    (loop [i 0 line #js [] fields #js [] value 0 shift 0]
      (let [c    (when (< i n) (.charCodeAt mappings i))
            end? (or (nil? c) (== c 44) (== c 59))]
        (if end?
          (do
            (when (pos? (.-length fields))
              (aset state 0 (+ (aget state 0) (aget fields 0)))
              (when (< 3 (.-length fields))
                (aset state 1 (+ (aget state 1) (aget fields 1)))
                (aset state 2 (+ (aget state 2) (aget fields 2)))
                (.push line #js [(aget state 0) (aget state 1) (aget state 2)])))
            (cond
              (nil? c)  (do (.push lines line) lines)
              (== c 59) (do (.push lines line) (aset state 0 0) (recur (inc i) #js [] #js [] 0 0))
              :else     (recur (inc i) line #js [] 0 0)))
          (let [d (aget digits c) value (+ value (* (bit-and d 31) (js/Math.pow 2 shift)))]
            (if (pos? (bit-and d 32))
              (recur (inc i) line fields value (+ shift 5))
              (do (.push fields (if (odd? value) (- (js/Math.floor (/ value 2))) (js/Math.floor (/ value 2))))
                  (recur (inc i) line fields 0 0)))))))))

(defn functions
  "{:name :from :to} of each function in the text of a namespace, with lines counted from 0. What
  isn't at the start of a line is part of what is before it."
  [text]
  (let [lines  (vec (str/split-lines text))
        starts (filterv #(re-find #"^[(#]" (lines %)) (range (count lines)))]
    (vec (for [[from next-one] (map vector starts (concat (rest starts) [(count lines)]))
               :let [[_ kind more] (re-find #"^\((defn-?|defmethod|defaction)\s+(.*)" (lines from))
                     ;; without what is said about it
                     more (some-> more (str/replace #"^(\^(\{[^}]*\}|\S+)\s+)+" ""))
                     called (when more (if (= "defmethod" kind) (str/join " " (take 2 (str/split more #"\s+"))) (re-find #"^[^\s()\[\]]+" more)))]
               :when (seq called)]
           {:name called :from from :to (dec next-one)}))))

(defn function-at [fs line] (some (fn [{:keys [from to] :as f}] (when (<= from line to) f)) fs))

(defn file-of "The file that a script was loaded from, or nil." [^string script]
  (let [file (cond (str/starts-with? script "file://") (url/fileURLToPath script) (path/isAbsolute script) script)]
    (when (and file (fs/existsSync file)) file)))

(defn read-map
  "{:lines :sources :functions} of a source map, which may have sections, each from another line on."
  [^js m]
  (if-let [sections (.-sections m)]
    (reduce (fn [{:keys [^js lines sources] :as all} ^js section]
              (let [{its :lines :as part} (read-map (.-map section))
                    from (.. section -offset -line) right (.. section -offset -column) before (count sources)]
                (while (< (.-length lines) from) (.push lines #js []))
                (doseq [[i ^js line] (map-indexed vector its)
                        :let [entries (.map line (fn [^js e] #js [(cond-> (aget e 0) (zero? i) (+ right)) (+ before (aget e 1)) (aget e 2)]))
                              at      (+ from i)]]
                  (aset lines at (.concat (or (aget lines at) #js []) entries)))
                (-> all (update :sources into (:sources part)) (update :functions into (:functions part)))))
            {:lines #js [] :sources [] :functions []} sections)
    {:lines (mapped (.-mappings m)) :sources (vec (.-sources m))
     :functions (mapv #(functions (or % "")) (or (.-sourcesContent m) []))}))

(defonce ^:private loaded (atom {}))

(defn of-file
  "{:lines, as `mapped` has them, :sources, and :functions of each of those}, or nil without a map."
  [file]
  (when file
    (if (contains? @loaded file)
      (@loaded file)
      (let [found (when (fs/existsSync (str file ".map"))
                    (read-map (js/JSON.parse (fs/readFileSync (str file ".map") "utf8"))))]
        (swap! loaded assoc file found)
        found))))

(defn namespace-of "Of the file of a namespace." [source]
  (-> source (str/replace #"^.*?(?=[^/]+(/[^/]+)*\.clj[cs]?$)" "") (str/replace #"\.clj[cs]?$" "") (str/replace "/" ".") (str/replace "_" "-")))

(defn locate
  "{:source :line :function} of a place in a script, or nil. Lines are counted from 0."
  [script line column]
  (when-let [{:keys [^js lines sources functions]} (of-file (file-of script))]
    (when-let [^js entries (aget lines line)]
      (when-let [^js entry (or (last (take-while #(<= (aget % 0) column) entries)) (first entries))]
        (let [source (aget entry 1) at (aget entry 2)]
          {:source (sources source) :line at :function (:name (function-at (get functions source) at))})))))
