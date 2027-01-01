(ns akashi.bundles-test
  (:require [akashi.patch :as patch]
            [akashi.renderer.bundles :as bundles]
            [akashi.renderer.layout :as layout]
            [cljs.test :refer [deftest is testing]]))

(defn- scene [nodes links]
  {:nodes (into {} (for [[id kind] nodes] [id {:id id :kind kind :label id}]))
   :edges (into {} (for [[from rel to] links] [(str from ">" rel ">" to) {:from from :to to :rel rel :origin :observed}]))})

(def ^:private files (for [i (range 6)] (str "f" i)))

(def ^:private folder
  (scene (into {"d" :directory "e" :directory "p" :person} (map #(vector % :file)) files)
         (concat [["d" "in" "e"]] (for [f files] [f "in" "d"]))))

(defn- fold [scene & [opened before]] (bundles/fold scene #{"written by"} (or opened #{}) before))
(defn- bundled [{:keys [scene]}] (filter :bundle (vals (:nodes scene))))

(deftest a-ball-becomes-one
  (let [{:keys [scene] :as folded} (fold folder)
        [{:keys [id bundle label kind]} & others] (bundled folded)]
    (is (= [6 "6 Files" :file nil] [bundle label kind others]))
    (is (bundles/bundle? id))
    (is (= #{"d" "e" "p" id} (set (keys (:nodes scene)))))
    (is (= #{["d" "in" "e"] [id "in" "d"]} (set (map (juxt :from :rel :to) (vals (:edges scene))))))
    (is (= folder (:scene (fold folder #{id}))) "until it is opened")
    (is (= (:scene folded) (:scene (fold (update folder :edges #(into {} (reverse %)))))) "in any order")))

(deftest only-what-has-nothing-else
  (let [linked (update folder :edges merge (:edges (scene {} [["f0" "links to" "e"]])))]
    (is (= [5] (map :bundle (bundled (fold linked)))))
    (is (contains? (:nodes (:scene (fold linked))) "f0")))
  (testing "a few stay as they are, and so does each kind by itself"
    (let [mixed (-> folder (assoc-in [:nodes "f0" :kind] :directory) (assoc-in [:nodes "f1" :kind] :directory))]
      (is (= mixed (:scene (fold mixed))) "four files and two folders"))))

(deftest branches
  (let [dirs  (for [i (range 6)] (str "s" i))
        tree  (fn [files-in] ; folders in "top", each with some files
                (scene (into {"top" :directory "x" :project "y" :project}
                             (concat (map #(vector % :directory) dirs)
                                     (for [d dirs, i (range (files-in d))] [(str d "/" i) :file])))
                       (concat [["x" "described by" "top"] ["y" "described by" "top"] ["x" "depends on" "y"]]
                               (for [d dirs] [d "in" "top"])
                               (for [d dirs, i (range (files-in d))] [(str d "/" i) "in" d]))))
        small (tree (constantly 2))
        one   (fold small)
        id    (:id (first (bundled one)))]
    (is (= ["6 Folders"] (map :label (bundled one))) "little ones fold with what is in them")
    (is (= #{"top" "x" "y" id} (set (keys (:nodes (:scene one))))))
    (is (= 4 (count (:edges (:scene one)))))
    (is (= id (.get ^js (:home one) "s3/1")))
    (is (= small (:scene (fold small #{id}))) "and come back with it")
    (let [{:keys [scene] :as some-large} (fold (tree #(if (= "s0" %) 20 1)))]
      (is (= #{"5 Folders" "20 Files"} (set (map :label (bundled some-large)))))
      (is (contains? (:nodes scene) "s0") "one with much in it stays"))
    (let [nested (tree (constantly 7))]
      (is (= ["6 Folders"] (map :label (bundled (fold nested)))))
      (is (= (repeat 6 "7 Files") (map :label (bundled (fold nested #{id})))) "one in another shows once that is open"))))

(deftest links-that-are-not-drawn
  (let [written (update folder :edges merge (:edges (scene {} (for [f files] [f "written by" "p"]))))
        {:keys [scene] :as folded} (fold written)
        [{:keys [id]}] (bundled folded)]
    (is (= #{["d" "in" "e"] [id "in" "d"] [id "written by" "p"]}
           (set (map (juxt :from :rel :to) (vals (:edges scene))))) "don't keep it from folding, and become one")))

(deftest what-stands-out
  (let [folded (fold folder)
        [{:keys [id]}] (bundled folded)
        looks (bundles/looks folded {:selected "f1" :matches #{"f1" "e"}
                                     :problems {"f1" {:severity :failing} "f2" {:severity :stopped} "e" {:severity :stopped}}
                                     :marks {:light {:nodes #{"f3"} :edges #{"f3>in>d" "d>in>e"}} :colors {"f4" "#fff" "e" "#000"}}})]
    (is (= [id #{id "e"}] ((juxt :selected :matches) looks)))
    (is (= {id {:severity :failing} "e" {:severity :stopped}} (:problems looks)))
    (is (= {id "#fff" "e" "#000"} (get-in looks [:marks :colors])))
    (is (= #{id} (get-in looks [:marks :light :nodes])))
    (is (every? (:edges (:scene folded)) (get-in looks [:marks :light :edges])))
    (is (= {:selected nil :matches nil} (select-keys (bundles/looks folded {}) [:selected :matches])))))

(deftest the-same-values-again
  (let [before (fold folder)
        after  (fold (assoc-in folder [:nodes "e" :label] "Renamed") #{} before)
        [{:keys [id]}] (bundled before)]
    (is (identical? (get-in before [:scene :nodes id]) (get-in after [:scene :nodes id])))
    (is (every? true? (for [[k edge] (:edges (:scene before))] (identical? edge (get-in after [:scene :edges k])))))))

;; --- by place ----------------------------------------------------------------

(defn- site
  "A website with `n` pages, each linked from a message in a small channel, and a busy page."
  [n]
  (scene (into {"s" :site "c" :channel "m" :message "busy" :page}
               (concat (for [i (range n)] [(str "p" i) :page]) (for [i (range 12)] [(str "x" i) :note])))
         (concat [["busy" "in" "s"] ["m" "in" "c"]]
                 (for [i (range n)] [(str "p" i) "in" "s"])
                 (for [i (range n)] ["m" "links to" (str "p" i)]))))

(defn- links [{:keys [scene]}] (set (map (juxt :from :rel :to) (vals (:edges scene)))))
(defn- shown [folded] [(:nodes (:scene folded)) (:edges (:scene folded)) (into {} (map vec) (es6-iterator-seq (.entries ^js (:home folded))))])

(deftest large-balls-by-place
  (let [folded (bundles/gather (site 600) #{} nil)
        [{:keys [id label bundle]} & others] (bundled folded)]
    (is (= ["601 Web pages" 601 nil] [label bundle others]))
    (is (= #{[id "in" "s"] ["m" "links to" id] ["m" "in" "c"]} (links folded)) "whatever else links to them")
    (is (= "s" (get (layout/parents (:scene folded)) id)) "it belongs where they did")
    (is (= (site 600) (:scene (bundles/gather (site 600) #{id} folded))) "until it is opened")
    (is (empty? (bundled (bundles/gather (site 400) #{} nil))) "a few hundred stay")))

(deftest what-holds-much-stays
  (let [busy   (update (site 600) :edges merge
                       (:edges (scene {} (for [i (range 12)] [(str "x" i) "about" "p3"]))))
        issues (scene (into {"r" :github-repo} (concat (for [i (range 600)] [(str "i" i) :issue]) (for [i (range 23)] [(str "c" i) :comment])))
                      (concat (for [i (range 600)] [(str "i" i) "in" "r"])
                              (for [i (range 20)] [(str "c" i) "on" "i1"])
                              (for [i (range 20 23)] [(str "c" i) "on" "i2"])))
        folded (bundles/gather issues #{} nil)]
    (is (= ["600 Web pages"] (map :label (bundled (bundles/gather busy #{} nil)))))
    (is (contains? (:nodes (:scene (bundles/gather busy #{} nil))) "p3") "with notes of its own")
    (is (= ["599 Issues"] (map :label (bundled folded))))
    (is (contains? (:nodes (:scene folded)) "i1") "with its twenty comments")
    (is (= 23 (count (:nodes (:scene folded)))) "r, i1, the bundle and those twenty")
    (is (= (.get ^js (:home folded) "i2") (.get ^js (:home folded) "c21")) "a few go along")))

(deftest in-small-steps-as-all-at-once
  (let [with    (fn [s nodes links] (let [more (scene nodes links)] (merge-with merge s more)))
        without (fn [s id] {:nodes (dissoc (:nodes s) id)
                            :edges (into {} (remove (fn [[_ {:keys [from to]}]] (or (= id from) (= id to)))) (:edges s))})
        steps   [["a page comes" #(with % {"new" :page} [["new" "in" "s"] ["m" "links to" "new"]])]
                 ["a label changes" #(assoc-in % [:nodes "c" :label] "Other")]
                 ["one in it too" #(assoc-in % [:nodes "p7" :label] "Other")]
                 ["a page goes" #(without % "p3")]
                 ["something else comes" #(with % {"m2" :message} [["m2" "in" "c"] ["m2" "links to" "p9"]])]
                 ["a link goes, others like it stay" #(update % :edges dissoc "m>links to>p8")]
                 ["the last of its kind goes" #(update % :edges dissoc "m2>links to>p9")]
                 ["one gets more than a little" #(with % (into {} (for [i (range 15)] [(str "n" i) :page])) (for [i (range 15)] ["p5" "links to" (str "n" i)]))]
                 ["one is a claim" #(assoc-in % [:nodes "p6" :claim?] true)]
                 ["and no longer" #(update-in % [:nodes "p6"] dissoc :claim?)]
                 ["the message goes" #(without % "m")]
                 ["too few are left" #(reduce without % (for [i (range 10 150)] (str "p" i)))]
                 ["and many again" #(with % (into {} (for [i (range 200)] [(str "q" i) :page])) (for [i (range 200)] [(str "q" i) "in" "s"]))]]]
    (loop [now (site 600) before (bundles/gather (site 600) #{} nil) [[what f] & more] steps]
      (let [next-one (f now)
            old      (:scene before)
            after    (bundles/gather next-one #{} before)
            anew     (bundles/gather next-one #{} nil)]
        (testing what
          (is (= (shown anew) (shown after)))
          (is (every? (:nodes (:scene after)) (mapcat (juxt :from :to) (vals (:edges (:scene after))))) "every link has its ends")
          (doseq [k [:nodes :edges]
                  :let [a (k old) b (k (:scene after)) told (set (patch/changed-keys a b))]]
            (is (every? told (remove #(= (a %) (b %)) (into (set (keys a)) (keys b)))) "and it says all that is different")))
        (when more (recur next-one after more))))))

(deftest what-was-used-up
  (let [one   (bundles/gather (site 600) #{} nil)
        more  (assoc-in (site 600) [:nodes "z"] {:id "z" :kind :note :label "z"})]
    (bundles/gather more #{} one)
    (is (= (shown (bundles/gather (site 550) #{} nil)) (shown (bundles/gather (site 550) #{} one))) "is not gone on from")))

(deftest room-for-a-bundle
  (let [size  (fn [n] (let [{:keys [scene]} (bundles/gather (site n) #{} nil)
                            places (:places (layout/arrange scene (constantly 5)))]
                        (map #(:size (places %)) ["s" (:id (first (filter :bundle (vals (:nodes scene)))))])))
        [hub ball] (size 600) [_ larger] (size 5000)]
    (is (< 20 hub) "what holds it is still a landmark")
    (is (< 20 ball larger 100) "and it is larger for more")))

(deftest many-random-steps
  (let [seed  (atom 7)
        rand! (fn [n] (mod (swap! seed #(mod (+ (* % 1103515245) 12345) 2147483648)) n))
        pick  (fn [s] (let [ids (sort (keys (:nodes s)))] (nth ids (rand! (count ids)))))
        drop  (fn [s id] {:nodes (dissoc (:nodes s) id)
                          :edges (into {} (remove (fn [[_ {:keys [from to]}]] (or (= id from) (= id to)))) (:edges s))})
        add   (fn [s nodes links] (let [more (scene nodes links)] (merge-with merge s more)))
        step  (fn [s i]
                (let [id (str "z" i)]
                  (case (rand! 8)
                    (0 1) (add s {id :page} [[id "in" "s"]])
                    2     (add s {id :page} [[id "in" "s"] [(pick s) "links to" id]])
                    3     (add s {id :note} [[id "about" (pick s)]])
                    4     (let [to (pick s)]
                            (add s (into {} (for [j (range 9)] [(str id "." j) :note]))
                                 (for [j (range 9)] [(str id "." j) "about" to])))
                    (5 6) (drop s (pick s))
                    7     (update s :edges dissoc (first (sort (keys (:edges s))))))))]
    (loop [i 0 now (site 505) before (bundles/gather (site 505) #{} nil)]
      (when (< i 250)
        (let [now (step now i) after (bundles/gather now #{} before)]
          (when (is (= (shown (bundles/gather now #{} nil)) (shown after)) (str "after step " i))
            (recur (inc i) now after)))))))
