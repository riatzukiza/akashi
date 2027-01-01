(ns akashi.layout-test
  (:require [akashi.patch :as patch]
            [akashi.renderer.layout :as layout]
            [cljs.test :refer [deftest is testing]]))

(defn- scene [nodes edges]
  {:nodes (into {} (for [[id kind] nodes] [id {:id id :kind kind}]))
   :edges (into {} (for [[from rel to origin :as e] edges]
                     [(str e) {:from from :rel rel :to to :origin (or origin :observed)}]))})

(deftest what-belongs-to-what
  (testing "a chain of commits shares the branch's area"
    (is (= {"b" "r" "c1" "b" "c2" "b" "c3" "b"}
           (layout/parents (scene {"r" :repo "b" :branch "c1" :commit "c2" :commit "c3" :commit}
                                  [["b" "branch of" "r"] ["b" "points to" "c1"]
                                   ["c1" "child of" "c2"] ["c2" "child of" "c3"]])))))
  (testing "commits that only a pull request has stay with it, and the others where they were"
    (is (= {"b" "r" "c1" "b" "c2" "b" "x" "pr" "y" "pr"}
           (layout/parents (scene {"b" :branch "r" :repo "c1" :commit "c2" :commit "pr" :pull-request "x" :commit "y" :commit}
                                  [["b" "branch of" "r"] ["b" "points to" "c1"] ["c1" "child of" "c2"] ["pr" "has commit" "c2"]
                                   ["pr" "has commit" "x"] ["x" "only in" "pr"] ["y" "only in" "pr"] ["y" "child of" "x"]
                                   ["x" "child of" "c2"]])))))
  (testing "packages needed by packages stay with the project"
    (is (= {"a" "p" "b" "p"}
           (layout/parents (scene {"p" :project "a" :package "b" :package}
                                  [["p" "depends on" "a"] ["a" "depends on" "b"]])))))
  (testing "linked things without a home share one"
    (is (= {"x" [:group "x"] "y" [:group "x"]}
           (layout/parents (scene {"x" :namespace "y" :namespace "z" :namespace}
                                  [["x" "requires" "y"] ["y" "requires" "x"]])))))
  (testing "circles are broken"
    (is (= 1 (count (layout/parents (scene {"a" :process "b" :process}
                                           [["a" "child of" "b"] ["b" "child of" "a"]]))))))
  (testing "your own connections don't move anything"
    (is (= {} (layout/parents (scene {"a" :file "d" :directory} [["a" "in" "d" :user]]))))))

(deftest nothing-overlaps
  (let [dirs  (for [d (range 6)] [(str "d" d) :directory])
        files (for [d (range 6) f (range (* 7 d))] [(str "d" d "/" f) :file])
        s     (scene (into {} (concat dirs files))
                     (concat (for [d (range 1 6)] [(str "d" d) "in" (str "d" (quot d 2))])
                             (for [[id] files] [id "in" (subs id 0 2)])))
        size  {:directory 7 :file 4}
        {:keys [places]} (layout/arrange s size)
        ps    (vec (vals places))]
    (is (= (set (keys (:nodes s))) (set (keys places))))
    (is (every? true?
                (for [i (range (count ps)) j (range i)
                      :let [a (ps i) b (ps j)]]
                  (> (js/Math.hypot (- (:x a) (:x b)) (- (:y a) (:y b)))
                     (+ (:size a) (:size b))))))
    (is (= places (:places (layout/arrange s size))) "the same scene looks the same")
    (let [{:keys [span areas]} (layout/arrange s size)
          more  (-> s
                    (assoc-in [:nodes "new"] {:id "new" :kind :file})
                    (assoc-in [:edges "new"] {:from "new" :rel "in" :to "d3" :origin :observed}))
          after (:places (layout/arrange more size areas))
          moved (for [[id a] places :let [b (after id)]]
                  (js/Math.hypot (- (:x a) (:x b)) (- (:y a) (:y b))))]
      (is (contains? after "new"))
      (is (< (/ (reduce + moved) (count moved)) (* 0.05 span)) "an arrival barely moves the rest"))
    (is (= {} (:places (layout/arrange (scene {} []) size))))))

(deftest options-and-parts
  (let [s    (scene {"r" :directory "a" :directory "b" :directory "a1" :file "a2" :file "b1" :file "z" :file}
                    [["a" "in" "r"] ["b" "in" "r"] ["a1" "in" "a"] ["a2" "in" "a"] ["b1" "in" "b"] ["b1" "like" "a1"]])
        size {:directory 7 :file 4}
        up   (layout/parents s)]
    (is (apply = (map #(:places (apply layout/arrange s size %)) [[] [nil {}] [nil layout/defaults]])))
    (is (> (:span (layout/arrange s size nil {:gap 10})) (:span (layout/arrange s size))))
    (is (= [{:id "r" :held 5 :areas 2} {:id "a" :held 2 :areas 0} {:id "b" :held 1 :areas 0}] (layout/parts up)))
    (is (= #{"a" "a1" "a2"} (set (keys (:nodes (layout/part s up "a"))))))
    (is (= 2 (count (:edges (layout/part s up "a")))) "a link to elsewhere is left out")))

(defn- overlaps [places]
  (let [ps (vec (vals places))]
    (count (for [i (range (count ps)) j (range i)
                 :let [a (ps i) b (ps j)]
                 :when (<= (js/Math.hypot (- (:x a) (:x b)) (- (:y a) (:y b))) (+ (:size a) (:size b)))]
             1))))

(deftest small-steps-end-up-where-starting-over-does
  ;; any order of comings and goings, with chains, circles and groups among them
  (let [seed  (atom 7)
        roll  (fn [n] (mod (quot (swap! seed #(mod (+ (* % 1103515245) 12345) 2147483648)) 65536) n))
        kinds [:directory :directory :file :file :commit :branch :pull-request :comment :process :namespace]
        size  {:directory 7 :file 4 :commit 3 :branch 5 :pull-request 5 :comment 3 :process 4 :namespace 4}
        rels  ["in" "in" "child of" "points to" "on" "working in" "requires" "only in" "defined in" "branch of" "like"]
        put   (fn [scene]
                (let [ids (vec (keys (:nodes scene)))
                      id  (str "n" (roll 1000))
                      any #(nth ids (roll (count ids)))]
                  (case (if (< (count ids) 40) (roll 2) (roll 5))
                    (0 1) (let [to (if (seq ids) (any) id) rel (nth rels (roll (count rels)))]
                            (cond-> (update-in scene [:nodes id] #(or % {:id id :kind (nth kinds (roll (count kinds)))}))
                              (seq ids) (assoc-in [:edges (str [id rel to])] {:from id :rel rel :to to :origin :observed})))
                    2     (let [a (any) b (any) rel (nth rels (roll (count rels)))]
                            (assoc-in scene [:edges (str [a rel b])] {:from a :rel rel :to b :origin :observed}))
                    3     (update scene :edges #(if (seq %) (dissoc % (nth (vec (keys %)) (roll (count %)))) %))
                    4     (let [gone (any)]
                            {:nodes (dissoc (:nodes scene) gone)
                             :edges (into {} (remove (fn [[_ {:keys [from to]}]] (or (= gone from) (= gone to)))) (:edges scene))}))))]
    (loop [n 0 scene {:nodes {} :edges {}} before nil]
      (when (< n 400)
        (let [scene  (nth (iterate put scene) (inc (roll 3)))
              layout (layout/arrange scene size (:areas before))]
          (is (= (layout/parents scene) (:parents layout)))
          (is (= (set (keys (:nodes scene))) (set (keys (:places layout)))))
          (is (zero? (overlaps (:places layout))) (str "step " n))
          (when before
            (is (every? (set (patch/changed-keys (:places before) (:places layout)))
                        (filter #(not= (get (:places before) %) (get (:places layout) %)) (keys (:nodes scene))))
                "it says what moved"))
          (recur (inc n) scene layout))))))

(deftest a-few-things-have-room-for-their-labels
  (let [size  {:directory 7 :file 4 :pull-request 7 :github-repo 12}
        wide  (fn [id] (+ 60 (mod (* 37 (hash id)) 120)))
        pulls (fn [n] (scene (into {} (for [i (range n)] [(str "pr" i) :pull-request]))
                             (for [i (range 1 n)] [(str "pr" i) "stacked on" "pr0"])))
        tree  (scene (into {"r" :directory} (for [i (range 40)] [(str "f" i) :file]))
                     (for [i (range 40)] [(str "f" i) "in" "r"]))
        boxes (fn [{:keys [places] :as layout} scale]
                (for [[id {:keys [x y size]}] places :let [x (* scale x) y (* scale y) r (* scale size)]]
                  [(- x r) (+ x r 3 (wide id)) (- y (max 7 r)) (+ y (max 7 r))]))
        hits  (fn [boxes]
                (let [boxes (vec boxes)]
                  (count (for [i (range (count boxes)) j (range i)
                               :let [[a b c d] (boxes i) [e f g h] (boxes j)]
                               :when (and (< a f) (< e b) (< c h) (< g d))]
                           1))))]
    (doseq [[what s] [["one" (pulls 1)] ["two" (pulls 2)] ["22" (pulls 22)] ["60" (pulls 60)] ["a folder" tree]]
            :let [tight (layout/arrange s size)
                  loose (layout/loosen tight wide)]]
      (testing what
        (is (= (set (keys (:places tight))) (set (keys (:places loose)))))
        (is (= (update-vals (:places tight) :size) (update-vals (:places loose) :size)))
        (is (= [0 0] (map #(hits (boxes loose %)) [2 1.6])) "also in a window that is a bit small")
        (is (every? (fn [[from to]] (<= 319.9 (- to from))) (vals (:frame loose))) "nothing fills the window")
        (is (apply = (map #(select-keys % [:places :frame]) [loose (layout/loosen (layout/arrange s size) wide)])) "the same each time")))
    (testing "but it changes nothing for many, or for none"
      (doseq [s [(pulls 61) (scene {} [])] :let [layout (layout/arrange s size)]]
        (is (identical? layout (layout/loosen layout wide)))))))

(deftest names-that-do-not-overlap
  (is (= #{} (layout/unobstructed [])))
  (is (= #{"a" "c" "d"} (layout/unobstructed [["a" 0 0 10 10] ["b" 5 5 15 15] ["c" 12 5 20 15] ["d" 0 10 10 20]]))
      "one left out is in nobody's way, and touching is fine"))
