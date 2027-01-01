(ns akashi.review-test
  (:require [akashi.main.review :as review]
            [akashi.renderer.code :as code]
            [akashi.renderer.diff :as diff]
            [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]))

(def ^:private patch
  "@@ -1,3 +1,3 @@ (ns a)\n one\n-two\n+2\n three\n@@ -10 +10,2 @@\n ten\n+--- odd\n\\ No newline at end of file")

(deftest patches-are-numbered-on-both-sides
  (let [[a b :as all] (diff/hunks patch)]
    (is (= 2 (count all)))
    (is (= "(ns a)" (:header a)))
    (is (= [[:same 1 1 "one"] [:removed 2 nil "two"] [:added nil 2 "2"] [:same 3 3 "three"]]
           (map (juxt :type :old :new :text) (:lines a))))
    (is (= [[:same 10 10 "ten"] [:added nil 11 "--- odd"]]
           (map (juxt :type :old :new :text) (:lines b)))))
  (is (= [] (diff/hunks nil))))

(deftest threads-go-to-their-line
  (let [t (fn [id side line & [outdated?]] {:id id :side side :line line :outdated? outdated?})
        {:keys [at elsewhere]} (diff/place [(t 1 :new 2) (t 2 :old 2) (t 3 :new 50) (t 4 :new nil) (t 5 :new 2 true)]
                                           (diff/hunks patch))]
    (is (= {[:new 2] [1] [:old 2] [2]} (update-vals at #(map :id %))))
    (is (= [3 4 5] (map :id elsewhere)))))

(deftest a-commit-reads-as-git-shows-it
  (is (= ["abc" "Ann, 2026-01-01" "" "Fix" "" " a.clj  |    3 ++-" " bb.clj |  100 ++++++++++++++++++++++++++++++++++++++++"]
         (str/split-lines
          (review/commit-text {:sha "abc" :commit {:message "Fix" :author {:name "Ann" :date "2026-01-01"}}
                               :files [{:filename "a.clj" :additions 2 :deletions 1}
                                       {:filename "bb.clj" :additions 100 :deletions 0}]})))))

(deftest squares
  (is (= [:added :added :added :added :removed] (diff/blocks 100 1)))
  (is (= [:added :same :same :same :same] (diff/blocks 1 0)))
  (is (= [:added :removed :removed :removed :removed] (diff/blocks 1 100)))
  (is (every? #(= 5 (count (diff/blocks (first %) (second %)))) [[0 0] [1 1] [3 9] [0 7]])))

(deftest highlighting-loses-no-text
  (doseq [[path text] {"a.cljs" "(defn f [x]\n  \"s\n t\" ; c\n\n  :k)" "a.ts" "const a: string = `b\n${1}`\n"
                       "Dockerfile" "FROM x\nRUN y" "a.unknown" "plain\n\ntext"}
          :let [lines (code/lines (code/language path) text)]]
    (is (= text (str/join "\n" (map #(str/join (map second %)) lines))) path))
  (is (some #(= "tok-keyword" (first %)) (first (code/lines (code/language "x/a.js") "const a = 1"))))
  (testing "in a diff too"
    (let [ls (:lines (first (diff/hunks patch)))]
      (is (= (map :text ls) (map #(str/join (map second (:pieces %))) (code/hunk-lines nil ls)))))))

(deftest large-patches-stay-behind
  (let [f (fn [n size] {:filename (str n) :additions 1 :deletions 0 :patch (.repeat "x" size)})]
    (is (= [[true false] [false true] [true false]]
           (map (juxt (comp some? :patch) :too-large?)
                (review/files-of [(f 1 10) (f 2 200000) (f 3 10)]))))
    (is (> 1000001 (reduce + (map (comp count :patch) (review/files-of (map #(f % 100000) (range 30)))))))))

(deftest conversation-order
  (is (= ["b" "a" "c"]
         (map :id (review/talk-of
                   {:comments {:nodes [{:id "a" :createdAt "2026-01-02T00:00:00Z" :bodyHTML "x"}]}
                    :reviews  {:nodes [{:id "b" :createdAt "2026-01-01T00:00:00Z" :state "APPROVED" :bodyHTML ""}
                                       {:id "empty" :createdAt "2026-01-01T00:00:00Z" :state "COMMENTED" :bodyHTML ""}
                                       {:id "c" :createdAt "2026-01-03T00:00:00Z" :state "COMMENTED" :bodyHTML "y"}]}})))))
