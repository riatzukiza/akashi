(ns akashi.standings-test
  (:require [akashi.main.views :as views]
            [akashi.projection :as projection]
            [akashi.race :as race]
            [cljs.test :refer [deftest is testing]]))

(def ^:private the-case
  {:resource/id "case:O02-1/v1" :resource/kind :case :resource/label "O02-1" :resource/state :present
   :race/race "O02" :race/version 1 :race/case "O02-1" :race/state "open" :race/reference 40 :race/baseline 42})

(defn- solution [id state cost at by & {:as more}]
  (merge {:resource/id id :resource/kind :solution :resource/label id :race/race "O02" :race/version 1
          :race/case "O02-1" :race/state state :race/cost cost :race/at at :race/by by} more))

(defn- one-case [& solutions] (-> (race/board (cons the-case solutions) {}) :cases first))

(deftest records-follow-each-other
  (let [{:keys [steps record saved to-beat]}
        (one-case (solution "b" "merged" 31 2 "you") (solution "a" "merged" 35 1 "me")
                  (solution "late" "merged" 33 3 "me"))]
    (is (= [["a" 40] ["b" 35]] (map (juxt :id :from) steps)) "one that came too late took nothing")
    (is (= ["b" 31] ((juxt :id :cost) record)))
    (is (= 31 to-beat))
    (is (= (/ 9 40) saved)))
  (is (= 40 (:to-beat (one-case))) "the reference, without any"))

(deftest claims-are-judged-not-believed
  (let [{:keys [claims record]}
        (one-case (solution "a" "merged" 31 1 "you")
                  (solution "mine" "not merged" 29 2 "me") (solution "sent" "open" 29 3 "you" :race/pr 7)
                  (solution "worse" "staged" 30 1 "me") (solution "old" "open" 31 1 "me") (solution "odd" "open" nil 1 "x"))]
    (is (= "a" (:id record)) "a claim never is the record")
    (is (= [["sent" :leads] ["mine" :second] ["worse" :second] ["odd" :unknown] ["old" :behind]]
           (map (juxt :id :standing) claims)))))

(deftest the-scoreboard
  (let [{:keys [people totals]}
        (race/board [the-case (solution "a" "merged" 35 1 "me" :race/yours? true) (solution "b" "merged" 31 2 "you")
                     (solution "c" "open" 30 3 "me") (solution "d" "staged" 28 3 "me")
                     (solution "opt" "merged" nil 4 "you" :race/case nil)] {})]
    (is (= [["me" 100 0 1] ["you" 100 1 0]] (sort (map (juxt :login :points :records :claims) people)))
        "claims earn nothing, nor does what has no case")
    (is (= "you" (:login (first people))) "records decide when points are equal")
    (is (= [2 1 1] ((juxt :proved :review :local) totals))))
  (is (nil? (race/board [] {}))))

(deftest review-status
  (let [of (fn [pull] (-> (race/board [the-case (solution "c" "open" 30 3 "me" :race/pr 7)] {7 pull}) :cases first :claims first :review))]
    (is (nil? (of nil)))
    (is (= "approved" (of {:github/decision "approved" :github/checks "success"})))
    (is (= "checks failed" (of {:github/decision "approved" :github/checks "failure"})))))

(deftest finding-cases
  (let [cases [(one-case (solution "a" "merged" 31 1 "me" :race/yours? true))
               (assoc (one-case (solution "a" "merged" 35 1 "me" :race/yours? true) (solution "b" "merged" 31 2 "Ann")) :label "X1")]]
    (is (= ["O02-1"] (map :label (race/pick cases :yours ""))))
    (is (= ["X1"] (map :label (race/pick cases :lost ""))))
    (is (= ["X1"] (map :label (race/pick cases :all " ann x1 "))))
    (is (empty? (race/pick cases :claims "")))))

(deftest claims-on-the-graph
  (let [seen (fn [n id attrs] {:event/seq n :event/at n :event/type :resource/observed
                               :event/data {:resource/id id :resource/kind (:kind attrs :solution) :resource/label id
                                            :attrs (dissoc attrs :kind) :edges #{}}})
        db   (projection/replay projection/empty-db
                                [(seen 1 "a" {:race/race "O02" :race/state "merged" :race/pr 1})
                                 (seen 2 "b" {:race/race "O02" :race/state "open" :race/pr 2})
                                 (seen 3 "c" {:race/race "O02" :race/state "staged"})
                                 (seen 4 "r" {:kind :race :race/race "O02" :race/state "open"})
                                 (seen 5 (race/pr-id 2) {:github/checks "success"})])]
    (is (= #{"b" "c" (race/pr-id 2)} (views/claims db)) "an open race claims nothing")
    (testing "only what is needed of a pull request"
      (is (= {2 "success"} (update-vals (:pulls (views/race-facts db)) :github/checks))))
    (is (= 4 (count (:entities (views/race-facts db)))))))
