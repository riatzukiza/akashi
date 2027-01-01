(ns akashi.bundles-test
  (:require [akashi.renderer.bundles :as bundles]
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
