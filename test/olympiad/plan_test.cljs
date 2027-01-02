(ns olympiad.plan-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]
            [olympiad.dsl :refer [defaction deftrial]]
            [olympiad.interpret :as interpret]
            [olympiad.plan :as plan])
  (:require-macros [olympiad.refused :refer [refused]]))

(defaction folder "Makes one." [] "/tmp/x")
(defaction fill [dir options] [dir options])
(defn- no-action [] nil)

(deftrial written-in-code
  "All there is."
  {:level :integration :tags #{:a} :timeout-ms 5000}
  (given [dir (folder)] (fill dir {:n 3}))
  (perform
    (sample :once (fill dir {}))
    (repeat 2 (sample :more {:times 3 :warmup 1 :of dir} (folder)))
    (let [other (folder)] (parallel (fill other [dir]) (pause 5)))
    (until {:within 10} (folder))
    (record :size :bytes (folder))
    (gc))
  (cleanup (fill dir nil))
  (expect (<= (/ (median :more :wall-ms) 2) (max :once :wall-ms))
          (= (sum :size :bytes) 4)))

(deftest the-macros-make-data
  (is (= {:trial/id :olympiad.plan-test/written-in-code :trial/doc "All there is." :trial/level :integration :trial/tags #{:a} :trial/timeout-ms 5000
          :trial/given   [[:dir [:do ::folder]] [:_ [:do ::fill [:ref :dir] {:n 3}]]]
          :trial/perform [[:sample :once {} [[:do ::fill [:ref :dir] {}]]]
                          [:repeat 2 [[:sample :more {:times 3 :warmup 1 :of [:ref :dir]} [[:do ::folder]]]]]
                          [:let [[:other [:do ::folder]]] [[:parallel [[:do ::fill [:ref :other] [[:ref :dir]]] [:pause 5]]]]]
                          [:until {:within 10} [:do ::folder]]
                          [:record :size :bytes [:do ::folder]]
                          [:gc]]
          :trial/cleanup [[:do ::fill [:ref :dir] nil]]
          :trial/expect  [[:<= [:/ [:median :more :wall-ms] 2] [:max :once :wall-ms]] [:= [:sum :size :bytes] 4]]}
         written-in-code))
  (is (= [] (plan/problems (plan/plan [written-in-code]))))
  (is (= [] (interpret/unknown written-in-code))))

(deftest mistakes-are-found-when-it-is-compiled
  (is (str/includes? (refused (perform (no-action))) "nor an action"))
  (is (str/includes? (refused (perform (folder nowhere))) "Not the name of anything"))
  (is (str/includes? (refused (perform (folder (inc 1)))) "An argument is data"))
  (is (str/includes? (refused (perform (folder)) (expect (<= (median :what :wall-ms) 1))) "doesn't measure"))
  (is (str/includes? (refused (perform (folder)) (expect (about 1 2))) "Not a bound"))
  (is (str/includes? (refused (perform (folder)) (later (folder))) "Not parts"))
  (is (str/includes? (refused (perform (sample :x {:tiems 3} (folder)))) "disallowed key")))

(deftest a-plan-is-a-file
  (let [all (plan/plan [written-in-code (assoc written-in-code :trial/id :a/b)] {:plan/name "Both" :plan/options {:slack 2}})]
    (is (= all (plan/read-text (plan/write all))))
    (is (= [:a/b ::written-in-code] (map :trial/id (:plan/trials all)))))
  (is (= (plan/plan []) (plan/read-text (plan/write (plan/plan [])))))
  (testing "that can be wrong"
    (let [wrong (fn [f] (try (plan/read-text (plan/write (plan/plan [(f written-in-code)]))) nil (catch :default e (ex-message e))))]
      (is (nil? (wrong identity)))
      (is (str/includes? (wrong #(assoc % :trial/level :huge)) "written-in-code"))
      (is (some? (wrong #(assoc % :trial/perform [[:run "rm"]]))))
      (is (some? (wrong #(assoc % :trial/perform [[:sample :x {} [[:repeat "2" []]]]]))) "however deep")
      (is (some? (wrong #(assoc % :trial/expect [[:<= [:median :once] 3]]))))
      (is (str/includes? (wrong #(assoc % :trial/expect [[:<= [:median :size :lines] 3]])) "doesn't measure")))
    (is (thrown? js/Error (plan/read-text "{:olympiad/format 2 :plan/trials []}")))
    (is (thrown? js/Error (plan/read-text "#js {}")))
    (is (= [":a/b is there 2 times"] (plan/problems (plan/plan (repeat 2 (assoc written-in-code :trial/id :a/b))))))))

(deftest choosing
  (let [trial  (fn [id level & tags] {:trial/id id :trial/level level :trial/tags (set tags)})
        trials [(trial :app.git-trial/quiet :unit :git :idle) (trial :app.git-trial/busy :integration :git) (trial :app.github-trial/quiet :integration :hub) (trial :app.all-trial/day :e2e)]
        ids    (fn [by] (map (comp name :trial/id) (plan/choose trials by)))]
    (is (= ["quiet" "busy" "quiet" "day"] (ids {})))
    (is (= ["busy" "quiet"] (ids {:levels [:integration]})))
    (is (= ["quiet" "busy"] (ids {:suites ["app.git-trial"]})))
    (is (= ["quiet" "busy" "quiet"] (ids {:suites ["app.git*"]})))
    (is (= ["quiet"] (ids {:tags [:hub :idle] :like ["quiet"] :levels [:unit]})) "all of these at once")
    (is (= ["quiet" "quiet"] (ids {:like ["quiet"]})))
    (is (= ["day"] (ids {:like ["*/day"]})))
    (is (= [] (ids {:like ["da*"]})) "a star is for all of the name")
    (is (= ["busy" "day"] (ids {:not-tags [:idle] :not-like ["github"]})))
    (is (= ["day"] (ids {:ids #{:app.all-trial/day}})))
    (is (= [] (ids {:ids #{}})))))
