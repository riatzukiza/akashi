(ns akashi.main.shapes
  "The shape of a problem of Race to Zero: what depends on what, whatever things are called
  and in whatever order they are listed. Two cases with one shape are the same up to that,
  and to what a shape leaves out: prices, sizes, limits, signs, the order in which a row reads,
  and the order that rows are to end up in. Compared exactly, part by part. When that would take too long they count as
  different, so that a shape in common is never a guess."
  (:require [clojure.string :as str]))

;; --- a problem as a graph --------------------------------------------------------
;; {:nodes {id label} :edges [[from to label]]}

(defn- graph [edges labels]
  {:nodes labels :edges (vec edges)})

(defn- bits [n] (filter #(bit-test n %) (range 31)))

(defn- monomials
  "Which products of inputs a table of zeros and ones is the sum of, without carry."
  [table]
  (let [t (into-array table) n (count table)]
    (loop [step 1]
      (when (< step n)
        (dotimes [i n]
          (when-not (zero? (bit-and i step)) (aset t i (bit-xor (aget t i) (aget t (bit-xor i step))))))
        (recur (* 2 step))))
    (filter #(= 1 (aget t %)) (range n))))

(defn- sums-of-products
  "`outputs` are lists of [inputs coefficient]."
  [weigh outputs]
  (let [terms (for [[o terms] (map-indexed vector outputs), [t [in k]] (map-indexed vector terms)] [[:o o] [:t o t] in k])]
    (graph (concat (for [[o t _ k] terms] [t o (weigh k)])
                   (for [[_ t in] terms, i in] [[:i i] t 1]))
           (into {} (concat (for [o (range (count outputs))] [[:o o] "out"])
                            (for [[_ t] terms] [t "term"])
                            (for [[_ _ in] terms, i in] [[:i i] "in"]))))))

(defn- bipartite
  "`outputs` are lists of [input coefficient]."
  [weigh outputs]
  (graph (for [[o in] (map-indexed vector outputs), [i k] in] [[:i i] [:o o] (weigh k)])
         (into {} (concat (for [o (range (count outputs))] [[:o o] "out"])
                          (for [in outputs, [i] in] [[:i i] "in"])))))

(defn- where [f row] (keep-indexed (fn [i v] (when (f v) [i 1])) row))

(defn- network [with edges ranks]
  [(for [[a b & prices] edges] [[:r a] [:r b] (with "link" prices)]) (into {} (for [r (range ranks)] [[:r r] "rank"]))])

(defn problem
  "[form graph], or nil for what isn't about how things hang together. When `exact?` with the
  prices, sizes and signs where they belong: it matters which link is the dear one."
  [exact? {:keys [nodes matrix_W target_rows target_polys target_truth_tables target_matrix rows entries edges
           mask tasks init_masks target_masks init_chunks target_chunks target_tasks num_ranks inputs outputs chunk_sizes]}]
  (let [with  (fn [label more] (if exact? (str label " " (pr-str more)) label))
        weigh (if exact? identity js/Math.abs)]
    (cond
      nodes
      ["schedule" (graph (for [{:keys [id deps]} nodes, d deps] [d id 1])
                         (into {} (for [{:keys [id is_input is_output size recompute_cost]} nodes]
                                    [id (with (cond is_input "in" is_output "out" :else "step") [size recompute_cost])])))]
      matrix_W            ["linear" (bipartite weigh (for [row matrix_W] (keep-indexed (fn [i k] (when-not (zero? k) [i k])) row)))]
      target_rows         ["linear" (bipartite weigh target_rows)]
      target_polys        ["products" (sums-of-products weigh target_polys)]
      target_truth_tables ["logic" (sums-of-products weigh (for [t target_truth_tables] (for [m (monomials t)] [(bits m) 1])))]
      target_matrix       ["tropical" (bipartite (if exact? identity (constantly 1))
                                                 (for [row target_matrix] (keep-indexed (fn [i k] (when k [i k])) row)))]
      (sequential? mask)  ["mask" (bipartite weigh (map #(where pos? %) mask))]
      (sequential? rows)  ["order" (bipartite weigh (for [row rows]
                                                             ;; what is read first is the first to be forgotten
                                                             (map-indexed (fn [at i] [i (if exact? at 1)]) row)))]
      ;; the inputs of the two sides are different ones, though they are numbered alike
      entries             ["products" (sums-of-products
                                       weigh
                                       (vals (into (sorted-map)
                                                   (update-vals (group-by #(nth % 2) entries)
                                                                (fn [es] (for [[a b _ k] es] [[[:a a] [:b b]] k]))))))]
      tasks
      (let [[links ranks] (network with edges num_ranks)
            chunk         (fn [c] [:c c])]
        ["tasks" (graph (concat links
                                (for [[r c] init_chunks] [[:r r] (chunk c) "has"])
                                (for [[r c] target_chunks] [(chunk c) [:r r] "wants"])
                                (for [{:keys [id rank deps_chunks deps_tasks out_chunks]} tasks
                                      e (concat [[[:t id] [:r rank] "on"]]
                                                (for [c deps_chunks] [(chunk c) [:t id] "needs"])
                                                (for [t deps_tasks] [[:t t] [:t id] "needs"])
                                                (for [c out_chunks] [[:t id] (chunk c) "makes"]))]
                                  e))
                        (let [wanted (set target_tasks)]
                          (into ranks (concat (for [{:keys [id min_dur compute_slots]} tasks]
                                                [[:t id] (with (if (wanted id) "goal" "task") [min_dur compute_slots])])
                                              (for [c (concat (map second init_chunks) (map second target_chunks)
                                                              (mapcat :deps_chunks tasks) (mapcat :out_chunks tasks))]
                                                [(chunk c) (with "chunk" (get chunk_sizes c))])))))])
      init_masks
      (let [[links ranks] (network with edges num_ranks)
            held          (fn [masks] (for [[r row] (map-indexed vector masks), [c] (where pos? row)] [r c]))]
        ["transfers" (graph (concat links
                                    (for [[r c] (held init_masks)] [[:r r] [:c c] "has"])
                                    (for [[r c] (held target_masks)] [[:c c] [:r r] "wants"]))
                            (into ranks (for [[_ c] (concat (held init_masks) (held target_masks))] [[:c c] "chunk"])))])
      (and edges inputs)
      (let [in (set inputs) out (set outputs)]
        ["elimination" (graph (for [[a b & more] edges] [a b (with "" more)])
                              (into {} (for [[a b] edges, v [a b]] [v (cond (in v) "in" (out v) "out" :else "step")])))]))))

;; --- parts -----------------------------------------------------------------------
;; {:labels [..] :next [[[to label] ..] ..] :prev ..}, the nodes numbered, which is quicker

(defn- parts [{:keys [nodes edges]}]
  (let [index  (into {} (map-indexed (fn [i id] [id i])) (keys nodes))
        n      (count nodes)
        labels (vec (vals nodes))
        lists  #(vec (repeatedly n (fn [] #js [])))
        next   (lists) prev (lists)
        place  (js/Array. n)] ; in its own part
    (doseq [[a b k] edges :let [a (index a) b (index b)]]
      (.push (next a) #js [b k])
      (.push (prev b) #js [a k]))
    (loop [start 0 found []]
      (cond
        (= start n)          found
        (aget place start)   (recur (inc start) found)
        :else
        (let [seen #js [start]]
          (aset place start 1) ; from 1, as 0 would be nowhere
          (loop [i 0]
            (when (< i (.-length seen))
              (doseq [links [(next (aget seen i)) (prev (aget seen i))], link links :let [to (aget link 0)]]
                (when-not (aget place to)
                  (.push seen to)
                  (aset place to (.-length seen))))
              (recur (inc i))))
          (let [own (fn [lists] (mapv (fn [v] (mapv (fn [link] [(dec (aget place (aget link 0))) (aget link 1)]) (lists v))) seen))]
            (recur (inc start) (conj found {:labels (mapv labels seen) :next (own next) :prev (own prev)}))))))))

;; --- comparing parts ---------------------------------------------------------------

(defn- interner
  "Gives equal texts the same number."
  []
  (let [known (js/Map.)]
    (fn [text] (or (.get known text) (let [n (inc (.-size known))] (.set known text n) n)))))

(defn- around [colors links] (.join (.sort (into-array (map (fn [[to k]] (str (aget colors to) ":" k)) links))) ","))

(defn- refine
  "Colors nodes by the colors around them until that tells no more of them apart. Also how
  many rounds that took, for two that are the same take the same."
  [number {:keys [next prev]} colors]
  (loop [colors colors kinds (.-size (js/Set. colors)) rounds 0]
    (let [finer (into-array (map-indexed (fn [i c] (number (str c "|" (around colors (next i)) "|" (around colors (prev i))))) colors))
          more  (.-size (js/Set. finer))]
      (if (= more kinds) [finer rounds] (recur finer more (inc rounds))))))

(defn- summary [[colors rounds]] (str rounds "/" (.join (.sort (.slice colors)) ",")))

(def ^:private patience "How often to try before two parts count as different." 600)

(defn- same-part?
  "Whether there is a way to lay one part over the other: pick a node that others look like,
  try each that it may be in the other part, and see whether the rest falls in place."
  [number a b]
  (let [tries (volatile! 0)
        links (fn [part name-of] (into #{} (for [[i to] (map-indexed vector (:next part)), [j k] to] [(name-of i) (name-of j) k])))]
    (letfn [(lay [ca cb]
              ;; counted first, as refining is what takes long
              (when (<= (vswap! tries inc) patience)
                (let [[ca :as ra] (refine number a ca) [cb :as rb] (refine number b cb)]
                  (when (= (summary ra) (summary rb))
                    (let [twins (->> (frequencies ca) (filter #(< 1 (val %))) (sort-by (juxt val key)) ffirst)]
                      (if-not twins
                        (= (links a #(aget ca %)) (links b #(aget cb %)))
                        (let [mark (number (str "picked " twins))
                              pick (fn [colors i] (let [c (.slice colors)] (aset c i mark) c))
                              ia   (.indexOf ca twins)]
                          (some #(lay (pick ca ia) (pick cb %))
                                (filter #(= twins (aget cb %)) (range (.-length cb)))))))))))]
      (let [start (fn [part] (into-array (map number (:labels part))))]
        (boolean (lay (start a) (start b)))))))

(defn classifier
  "A function that numbers parts, the same number for the same part."
  []
  (let [number (interner) known (js/Map.) total (volatile! 0)]
    (fn [part]
      (let [k      (summary (refine number part (into-array (map number (:labels part)))))
            alikes (or (.get known k) (let [l #js []] (.set known k l) l))]
        (or (some (fn [[other n]] (when (same-part? number part other) n)) alikes)
            (let [n (vswap! total inc)] (.push alikes [part n]) n))))))

;; --- what is known by name -----------------------------------------------------------

(defn- matrix-product [l n m]
  (sums-of-products identity (for [i (range l), j (range m)] (for [k (range n)] [[[:a i k] [:b k j]] 1]))))

(defn- product-sizes
  "What product of matrices a part could be, from how many of everything it has."
  [{:keys [labels next prev]}]
  (let [{outs "out" terms "term" ins "in"} (frequencies labels)
        plain? (every? (fn [[label links]] (or (not= "out" label) (every? #(= 1 (second %)) links))) (map vector labels prev))]
    (when (and outs terms ins plain? next)
      (let [n (/ terms outs)]
        (first (for [l (range 2 (inc (js/Math.sqrt outs))) :let [m (/ outs l)]
                     :when (and (int? n) (int? m) (< 1 n) (= ins (* n (+ l m))))]
                 [l n m]))))))

(defn- signs-plain? [{:keys [target_polys entries]}]
  (every? pos? (concat (for [p target_polys, [_ k] p] k) (map #(nth % 3) entries))))

(defn- name-of
  "Like \"matrix product 2×2×4\", if all of it is that."
  [classify form ps numbers spec]
  (when (and (= "products" form) (signs-plain? spec))
    (let [sizes (map (fn [part number]
                       (when-let [[l n m :as size] (product-sizes part)]
                         (when (= [number] (map classify (parts (matrix-product l n m)))) size)))
                     ps numbers)]
      (when (and (seq sizes) (every? some? sizes))
        (->> (sort-by key (frequencies sizes))
             (map (fn [[[l n m] times]] (str (when (< 1 times) (str times " × ")) "matrix product " l "×" n "×" m)))
             (interpose " + ")
             (apply str))))))

;; --- all of it -------------------------------------------------------------------------

(defn- limits
  "Not how far a search may go, which is no part of the problem."
  [spec]
  (sort-by key (remove (fn [[k v]] (or (coll? v) (re-find #"^max_" (name k)))) spec)))

;; The fewest multiplications known for a product of matrices without a×b being b×a, by its sizes in
;; order. They are the same whichever of the three sizes comes first.
(def ^:private fewest
  {[2 2 2] 7 [2 2 3] 11 [2 2 4] 14 [2 2 5] 18 [2 2 6] 21 [2 2 7] 25 [2 2 8] 28 [2 3 3] 15 [2 3 4] 20 [2 3 5] 25
   [2 4 4] 26 [3 3 3] 23 [3 3 4] 29 [3 3 5] 36 [3 4 4] 38 [4 4 4] 48})

(defn known
  "The best cost that is known anywhere for what a structure names, if it is known here."
  [structure]
  (let [found (for [part (str/split (str structure) #" \+ ")
                    :let [[_ times sizes] (re-matches #"(?:(\d+) × )?matrix product ([\d×]+)" part)
                          each (when sizes (fewest (vec (sort (map js/parseInt (str/split sizes #"×"))))))]]
                (when each (* each (js/parseInt (or times 1)))))]
    (when (every? some? found) (reduce + found))))

(defn- turned
  "What a bilinear problem is whichever of its three sides are the inputs and which is the output.
  A plan for one is a plan for all, with the sides swapped in each multiplication. So all its
  parts have to be turned the same way, which takes telling the two sides of inputs apart."
  [classify {:keys [entries] :as spec}]
  (when entries
    (->> [[0 1 2] [1 2 0] [2 0 1] [1 0 2] [0 2 1] [2 1 0]]
         (map (fn [sides]
                (let [g    (second (problem true (assoc spec :entries (for [e entries] (conj (mapv #(nth e %) sides) (nth e 3))))))
                      side (fn [[kind of :as id] label] (if (= :i kind) (str label " " (name (first of))) label))]
                  (pr-str (sort (map classify (parts (update g :nodes #(into {} (map (fn [[id label]] [id (side id label)])) %)))))))))
         sort
         first)))

(defn shape
  "{:shape :structure :terms} of what a case asks for: cases with the same :shape are the same but for
  names, order and what a shape leaves out, and :structure says what it is, if that is known.
  With the same :terms too, only names and the order of rows are left to differ. Bilinear cases
  with the same :turned are the same but for which side is the output, and :known is the best cost
  known for them, by anyone."
  [classify spec]
  (when-let [[form g] (problem false spec)]
    (let [ps        (parts g)
          numbers   (mapv classify ps)
          structure (name-of classify form ps numbers spec)]
      {:shape     (str form " " (pr-str (sort numbers)))
       :terms     (hash (pr-str (limits spec) (sort (map classify (parts (second (problem true spec)))))))
       :structure structure
       :turned    (turned classify spec)
       ;; a circuit may count on a×b being b×a, and need fewer
       :known     (when (and structure (:entries spec)) (known structure))})))
