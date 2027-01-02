(ns olympiad.report
  "Results for people, and for programs. Pure: gives text."
  (:require [clojure.string :as str]
            [olympiad.interpret :as interpret]
            [olympiad.judge :as judge]
            [olympiad.source]))

(defn- short-number [n]
  (cond (nil? n) "nothing" (integer? n) (str n) (< (abs n) 10) (.toFixed n 2) (< (abs n) 100) (.toFixed n 1) :else (.toFixed n 0)))

(defn amount "With its unit." [metric n]
  (let [text (short-number n) metric (name metric)]
    (cond (nil? n) text (str/ends-with? metric "-ms") (str text " ms") (str/ends-with? metric "-mb") (str text " MB") :else text)))

(defn- title [id] (subs (str id) 1))
(def ^:private mark {:passed "ok   " :failed "FAIL " :error "ERROR" :done "done "})

(defn- measured [summary]
  (for [[label metrics] (sort-by key summary)]
    (str "        " (name label) ": "
         (str/join ", " (for [[metric {:keys [median min max n]}] (sort-by key metrics)]
                          (str (name metric) " " (amount metric median)
                               (when (and (< 1 n) (not= min max)) (str " (" (short-number min) "–" (short-number max) ")"))))))))

(defn- metric-of
  "Of a side of a bound, for its unit."
  [x] (when (and (vector? x) (not= :n (first x))) (if (#{:+ :- :* :/} (first x)) (when (#{:+ :-} (first x)) (some metric-of (rest x))) (peek x))))

(defn- told [{[_ a b :as bound] :bound :keys [left right ok?]}]
  (let [metric (or (metric-of a) (metric-of b) :n)]
    (str "        " (if ok? "within " "OUTSIDE ") (interpret/told-bound bound) ": " (amount metric left)
         (when-not (number? b) (str " against " (amount metric right))))))

(defn- hot [{:keys [label process file busy-ms self total]}]
  (let [row (fn [[f ms]] (str "          " (.padStart (str (js/Math.round (/ (* 100 ms) (max 1 busy-ms)))) 3) "% " (.padStart (amount :x-ms ms) 9) "  " f))]
    (concat [(str "        " (name label) " in " (name process) ", " (amount :x-ms busy-ms) " busy. Itself:")] (map row self)
            ["        With all it calls:"] (map row total)
            [(str "        " file)])))

(defn trial
  "Lines about one result: one if all is well, unless `verbose`."
  [{:keys [speed id status bounds summary slower error stack output tries took-ms profiles]} {:keys [verbose]}]
  (let [bad? (#{:failed :error} status)]
    (concat [(str (mark status) " " (title id) "  " (.toFixed (/ took-ms 1000) 1) " s" (when (< 1 tries) (str ", at try " tries))
                  (when (and verbose speed) (str ", with a computer " (.toFixed speed 2) " times as fast as the reference")))]
            (when error [(str "        " error)])
            (when (and error stack) (map #(str "        " %) (take 8 (rest (str/split-lines stack)))))
            (when (or bad? verbose) (map told bounds))
            (for [{:keys [label metric before now]} slower] (str "        SLOWER " label " " metric ": " (amount metric now) ", was " (amount metric before)))
            (when (or bad? verbose) (measured summary))
            (mapcat hot profiles)
            (when (and bad? (not verbose) (seq (str/trim (or output "")))) (cons "        It said:" (map #(str "          " %) (take-last 15 (str/split-lines (str/trim output)))))))))

(defn totals [results left-out ms]
  (let [by (frequencies (map :status results))]
    (str "\nRan " (count results) (if (= 1 (count results)) " trial" " trials") " in " (.toFixed (/ ms 1000) 1) " s: "
         (str/join ", " (for [[k text] [[:passed "within bounds"] [:done "done, not judged"] [:failed "outside"] [:error "with errors"]] :when (by k)] (str (by k) " " text)))
         (when (pos? left-out) (str ", " left-out " not run")) ".")))

(defn- percent [a b] (if (zero? b) 100 (* 100 (/ a b))))

(defn coverage
  "Lines: each namespace, all of them, and with `verbose` also the functions that are missing."
  [rows verbose]
  (let [wide (reduce max 9 (map (comp count :ns) rows))
        line (fn [name covered of] (str (.padEnd name wide) "  " (.padStart (.toFixed (percent covered of) 1) 5) "%  " (.padStart (str covered) 5) " of " of))
        sum  (fn [k] (reduce + (map k rows)))]
    (concat ["\nFunctions reached by what was measured:"]
            (mapcat (fn [{:keys [ns functions covered missing]}]
                      (cons (line ns covered functions)
                            (when (and verbose (seq missing)) [(str "    not " (str/join ", " missing))])))
                    rows)
            [(line "All" (sum :covered) (sum :functions))])))

(defn covered-percent [rows] (percent (reduce + (map :covered rows)) (reduce + (map :functions rows))))

;; --- for programs -------------------------------------------------------------

(defn data [results about]
  (assoc about :olympiad/results 1
         :trials (into (sorted-map) (map (juxt :id #(select-keys % [:status :level :speed :summary :bounds :slower :error :tries :took-ms :profiles]))) results)))

(defn baseline
  "To compare with later: an earlier one with what was measured now."
  [before results]
  {:olympiad/baseline 1
   :trials (into (into (sorted-map) (:trials before)) (keep (fn [{:keys [id status summary]}] (when (and summary (not= :error status)) [id summary]))) results)})

(defn- escape [s]
  (-> (str s) (str/replace #"[\u0000-\u0008\u000b\u000c\u000e-\u001f]" "") (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;") (str/replace "\"" "&quot;")))

(defn junit
  "What most systems for continuous integration can show."
  [results]
  (let [count-of (fn [status rs] (count (filter #(= status (:status %)) rs)))
        seconds  #(.toFixed (/ (reduce + (map :took-ms %)) 1000) 3)]
    (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuites name=\"olympiad\">\n"
         (str/join
          (for [[suite rs] (sort-by key (group-by (comp namespace :id) results))]
            (str "  <testsuite name=\"" (escape suite) "\" tests=\"" (count rs) "\" failures=\"" (count-of :failed rs) "\" errors=\"" (count-of :error rs) "\" time=\"" (seconds rs) "\">\n"
                 (str/join
                  (for [{:keys [id status] :as r} rs]
                    (str "    <testcase classname=\"" (escape suite) "\" name=\"" (escape (name id)) "\" time=\"" (seconds [r]) "\">"
                         (when-let [tag ({:failed "failure" :error "error"} status)]
                           (str "<" tag ">" (escape (str/join "\n" (trial r {}))) "</" tag ">"))
                         "</testcase>\n")))
                 "  </testsuite>\n")))
         "</testsuites>\n")))
