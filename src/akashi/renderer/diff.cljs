(ns akashi.renderer.diff
  "Patches as data: hunks of lines with their numbers on both sides."
  (:require [clojure.string :as str]))

(defn hunks
  "[{:header :lines [{:type :same | :added | :removed, :old, :new, :text}]}]"
  [patch]
  (loop [[line & more :as left] (some-> patch str/split-lines), old 0, new 0, done []]
    (if (empty? left)
      done
      (let [add (fn [l] (update-in done [(dec (count done)) :lines] conj l))
            text (subs line (min 1 (count line)))]
        (if-let [[_ o n about] (re-find #"^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@ ?(.*)" line)]
          (recur more (js/parseInt o 10) (js/parseInt n 10)
                 (conj done {:header about :old (js/parseInt o 10) :new (js/parseInt n 10) :lines []}))
          (case (first line)
            "+"  (recur more old (inc new) (add {:type :added :new new :text text}))
            "-"  (recur more (inc old) new (add {:type :removed :old old :text text}))
            "\\" (recur more old new done) ; no newline at end of file
            (recur more (inc old) (inc new) (add {:type :same :old old :new new :text text}))))))))

(defn sides
  "Where a comment on this line would be: unchanged lines are on both sides."
  [{:keys [old new]}]
  (cond-> [] old (conj [:old old]) new (conj [:new new])))

(defn place
  "{:at {[side line] threads}, :elsewhere threads}: which threads have their line in
  the diff, and which are about lines that it no longer shows."
  [threads hunks]
  (let [shown (into #{} (comp (mapcat :lines) (mapcat sides)) hunks)
        spot  (juxt :side :line)
        here? #(and (not (:outdated? %)) (shown (spot %)))]
    {:at        (group-by spot (filter here? threads))
     :elsewhere (vec (remove here? threads))}))

(defn ending
  "The last `n` lines of a hunk: the ones a comment is about."
  [n hunks]
  (when-let [{:keys [lines] :as h} (peek hunks)]
    [(assoc h :lines (vec (take-last n lines)))]))

(defn blocks
  "Five squares split between what was added and removed, like on GitHub."
  [added removed]
  (let [all (+ added removed)]
    (if (zero? all)
      (repeat 5 :same)
      (let [n (if (<= all 5) all 5)
            a (js/Math.round (* n (/ added all)))
            a (cond (zero? added) 0 (zero? removed) n :else (max 1 (min (dec n) a)))]
        (concat (repeat a :added) (repeat (- n a) :removed) (repeat (- 5 n) :same))))))
