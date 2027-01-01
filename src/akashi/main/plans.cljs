(ns akashi.main.plans
  "What solutions of Race to Zero have in common, from the Safe Bean they are written in.
  Each is taken apart into what doesn't depend on how it was written down: the values that a
  circuit works out, whatever it calls them and in whatever order; the runs of steps in a
  schedule; the pieces of a cover. What two share says how alike they are, not who copied whom."
  (:require ["crypto" :as crypto]
            [clojure.string :as str]))

;; --- values of a circuit -------------------------------------------------------
;; A sum is {what how-often}, so (a+b)+c and a+(c+b) are the same. What isn't a sum is
;; named by a digest: written out, products of products would double in length each time.

(defn- text-of [value] (pr-str (sort-by (comp str key) value)))

(defn- digest [& parts]
  (-> (crypto/createHash "sha1") (.update (str/join "|" parts)) (.digest "hex") (subs 0 16)))

(defn- opaque [op & args] {(apply digest op (map str args)) 1})

(defn- plus [a b k]
  (reduce-kv (fn [m what n] (let [n (+ (get m what 0) (* k n))]
                              (if (zero? n) (dissoc m what) (assoc m what n))))
             a b))

(defn- times [a k] (if (zero? k) {} (update-vals a #(* k %))))

(defn- unsigned
  "[value sign], the same value for a-b and b-a: one is as good as the other to build on."
  [a]
  (if (some-> (first (sort-by (comp str key) a)) val neg?) [(times a -1) -1] [a 1]))

(defn- product [a b]
  (let [[a sa] (unsigned a) [b sb] (unsigned b)]
    (times (apply opaque "mul" (sort [(text-of a) (text-of b)])) (* sa sb))))

(defn- arithmetic [op a b]
  (case op
    "add"   (plus a b 1)
    "sub"   (plus a b -1)
    "neg"   (times a -1)
    "shl"   (times a (js/Math.pow 2 b))
    "scale" (times b a)
    "mul"   (product a b)
    nil))

(defn- boolean-value
  "Sums without carry: what is in twice is out."
  [op a b]
  (let [xor  (fn [a b] (into {} (concat (remove #(contains? b (key %)) a) (remove #(contains? a (key %)) b))))
        both (fn [] (if (= a b) a (apply opaque "and" (sort [(text-of a) (text-of b)]))))]
    (case op
      "xor" (xor a b)
      "not" (xor a {"one" 1})
      "and" (both)
      "or"  (xor (xor a b) (both))
      nil)))

(defn- tropical
  "The least or most of some inputs, each with something added."
  [op a b]
  (case op
    "add" (cond (number? b) (update-vals a #(+ b %))
                (number? a) (update-vals b #(+ a %)))
    "min" (merge-with min a b)
    "max" (merge-with max a b)
    nil))

(def ^:private circuits
  {"dag"          [arithmetic 1]
   "quant_linear" [arithmetic 1]
   "bitdag"       [boolean-value 1]
   "tropdag"      [tropical 0]})

(defn- values-in
  "What the nodes of a circuit are worth, without the inputs."
  [form statements]
  (let [[work-out unit] (circuits form)]
    (loop [[s & more] statements known {} found #{}]
      (if-not s
        found
        (if-let [[_ node op args] (re-find #"^(?:node )?(\w+) = (\w+)\((.*)\)$" s)]
          (let [[a b :as args] (for [arg (str/split args #"\s*,\s*")]
                                 (cond (re-find #"^-?\d+$" arg) (js/parseInt arg 10)
                                       (contains? known arg)    (known arg)
                                       :else                    {arg unit}))
                value (or (work-out op a b) (apply opaque op (map #(if (map? %) (text-of %) %) args)))]
            (recur more (assoc known node value)
                   (conj found (text-of (if (= 1 unit) (first (unsigned value)) value)))))
          (recur more known found))))))

;; --- other plans ---------------------------------------------------------------

(defn- runs
  "Each `n` that follow each other."
  [n steps]
  (into #{} (map #(str/join ";" %)) (if (< (count steps) n) [steps] (partition n 1 steps))))

(defn- in-order [[order]] (runs 2 (re-seq #"\d+" (or (second (re-find #"\[([^\[\]]*)\]$" (str order))) ""))))

(defn- by-round [statements]
  (first (reduce (fn [[found n] s] (if (= "round" s) [found (inc n)] [(conj found (str n " " s)) n]))
                 [#{} 0] statements)))

(defn- by-layer
  "Comparators that don't touch the same wires can go in any order."
  [statements]
  (first (reduce (fn [[found depth] s]
                   (if-let [[_ a b] (re-find #"^cmp\((\d+), *(\d+)\)$" s)]
                     (let [layer (inc (max (depth a 0) (depth b 0)))]
                       [(conj found (str layer " " a "-" b)) (assoc depth a layer b layer)])
                     [found depth]))
                 [#{} {}] statements)))

(defn fingerprint
  "The same for two texts of one plan, also when one of them has another header or name, as a
  draft has. nil if it isn't one."
  [text]
  (let [body (str/join "\n" (remove #(re-find #"^\s*#" %) (str/split-lines (str text))))]
    (when-let [[_ steps] (re-find #"(?s)^\s*alg \w+ \{(.*)$" body)]
      (digest (str/replace steps #"\s+" "")))))

(defn plan
  "{:form :parts}, or nil when there is no telling: settings of a search are not a plan."
  [text]
  (let [body (str/join "\n" (remove #(str/starts-with? % "#") (str/split-lines (str text))))]
    (when-let [[_ form body] (re-find #"(?s)^\s*alg \w+ \{\s*(\w+)(.*)$" body)]
      (let [;; the certificate says why it is right, not what it does
            body       (first (str/split body #"\bcert \w+ \{"))
            statements (->> (str/split body #"[;{}]")
                            (map #(str/trim (str/replace % #"\s+" " ")))
                            (remove str/blank?))
            ;; the first is the name and limits, except that an order comes right away
            steps      (rest statements)
            parts      (case form
                         ("dag" "quant_linear" "bitdag" "tropdag")               (values-in form steps)
                         ("memsched" "fusion_remat_dag" "hier_schedule")         (runs 3 steps)
                         "perm"       (in-order statements)
                         "graph_elim" (in-order steps)
                         "commsched"  (by-round steps)
                         "network"    (by-layer steps)
                         (set steps))]
        (when (seq parts) {:form form :parts parts})))))

;; --- comparing -----------------------------------------------------------------

(def ^:private enough "Smaller plans are alike by chance." 5)
(def ^:private alike "Few pairs are near this: most share much more, or much less." 0.5)

(defn- shared [a b]
  (let [[a b] (if (< (count a) (count b)) [a b] [b a])] (count (filter #(contains? b %) a))))

(defn kept
  "How much of plan `a` was in `b` already, from 0 to 1. nil if they can't be compared."
  [a b]
  (when (and a b (= (:form a) (:form b))) (/ (shared (:parts a) (:parts b)) (count (:parts a)))))

(defn relate
  "By id, how each of `solutions` (with :id :at :case :version :plan, and the :before it says
  it improves on) relates to those that came earlier:
  :same       the first with the same plan
  :resembles  {id share}, the most alike for the same case and for another, when that is much
              and not known already
  :kept       how much of its plan was in the one before"
  [solutions]
  (let [ordered (vec (sort-by (juxt :at :id) (filter :plan solutions)))
        by-id   (into {} (map (juxt :id identity)) ordered)
        holders (js/Map.)] ; part to the indexes of the plans with it
    (into {}
          (map-indexed
           (fn [i {:keys [id before] {:keys [form parts] :as plan} :plan :as s}]
             (let [counts (js/Map.)
                   home   (juxt :case :version)]
               (doseq [part parts :let [k (str form " " part)]]
                 (if-let [earlier (.get holders k)]
                   (do (.forEach earlier (fn [j] (.set counts j (inc (or (.get counts j) 0)))))
                       (.push earlier i))
                   (.set holders k #js [i])))
               (let [found (when (<= enough (count parts))
                             (for [[j n] (es6-iterator-seq (.entries counts))
                                   :let  [other (ordered j)
                                          share (/ n (- (+ (count parts) (count (:parts (:plan other)))) n))]
                                   :when (and (<= alike share) (<= enough (count (:parts (:plan other)))))]
                               {:id (:id other) :at j :share share :home? (= (home s) (home other))}))
                     same  (first (sort-by :at (filter #(= 1 (:share %)) found)))
                     best  (fn [home?] (first (sort-by (juxt (comp - :share) :at) (filter #(= home? (:home? %)) found))))
                     near  (when-not same
                             (into {} (comp (keep best) (remove #(= before (:id %))) (map (juxt :id :share))) [true false]))]
                 [id (cond-> {}
                       same       (assoc :same (:id same))
                       (seq near) (assoc :resembles near)
                       before     (assoc :kept (kept plan (:plan (by-id before)))))]))))
          ordered)))
