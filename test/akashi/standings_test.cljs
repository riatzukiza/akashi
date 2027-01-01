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

(defn- one-case [& solutions] (-> (race/board (cons the-case solutions) {} []) :cases first))

(deftest records-follow-each-other
  (let [{:keys [steps record saved to-beat]}
        (one-case (solution "b" "merged" 31 2 "you") (solution "a" "merged" 35 1 "me")
                  (solution "late" "merged" 33 3 "me"))]
    (is (= [["a" 40] ["b" 35]] (map (juxt :id :from) steps)) "one that came too late took nothing")
    (is (= ["b" 31] ((juxt :id :cost) record)))
    (is (= 31 to-beat))
    (is (= (/ 9 40) saved)))
  (is (= 40 (:to-beat (one-case))) "the reference, without any"))

(deftest those-that-took-no-record
  (is (= ["late"] (:passed (one-case (solution "a" "merged" 31 1 "me") (solution "late" "merged" 33 3 "me") (solution "c" "open" 30 4 "me"))))))

(deftest who-can-be-shown
  (let [db   (projection/replay
              projection/empty-db
              (for [[id kind attrs edges] [["person:ann" :person {} []]
                                           ["s1" :solution {:race/race "O02" :race/by "Ann"} [["written by" "person:ann"]]]
                                           ["s2" :solution {:race/race "O02" :race/by "Ada Lovelace"} []]]]
                {:event/type :resource/observed :event/at 1 :event/source :race
                 :event/data {:resource/id id :resource/kind kind :resource/label id :attrs attrs :edges (set edges)}}))
        people (:people (views/race-facts db))]
    (is (= {"Ann" "person:ann"} people))
    (is (= {"Ann" "person:ann" "Ada Lovelace" nil}
           (into {} (map (juxt :login :id))
                 (:people (race/board [the-case (solution "a" "merged" 35 1 "Ann") (solution "b" "merged" 31 2 "Ada Lovelace")] {} [] people)))))))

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
                     (solution "opt" "merged" nil 4 "you" :race/case nil)] {} [])]
    (is (= [["me" 100 0 1] ["you" 100 1 0]] (sort (map (juxt :login :points :records :claims) people)))
        "claims earn nothing, nor does what has no case")
    (is (= "you" (:login (first people))) "records decide when points are equal")
    (is (= [2 1 1] ((juxt :proved :review :local) totals))))
  (is (nil? (race/board [] {} []))))

(deftest review-status
  (let [of (fn [pull] (-> (race/board [the-case (solution "c" "open" 30 3 "me" :race/pr 7)] {7 pull} []) :cases first :claims first :review))]
    (is (nil? (of nil)))
    (is (= "approved" (of {:github/decision "approved" :github/checks "success"})))
    (is (= "checks failed" (of {:github/decision "approved" :github/checks "failure"})))))

(deftest finding-cases
  (let [cases [(one-case (solution "a" "merged" 31 1 "me" :race/yours? true))
               (assoc (one-case (solution "a" "merged" 35 1 "me" :race/yours? true) (solution "b" "merged" 31 2 "Ann")) :label "X1")]]
    (is (= ["O02-1"] (map :label (race/pick cases :yours ""))))
    (is (= ["X1"] (map :label (race/pick cases :lost ""))))
    (is (= ["X1"] (map :label (race/pick cases :all " ann x1 "))))
    (is (empty? (race/pick cases :claims "")))
    (let [cases (map #(assoc %1 :kind %2) cases ["Row orders" "Tilings"])]
      (is (= ["X1"] (map :label (race/pick cases :all "" [:kind "Tilings"]))))
      (is (= ["O02-1"] (map :label (race/pick cases :all "row ord")))))))

(deftest how-classes-are-doing
  (let [a-case (fn [id kind & {:as more}] (merge the-case {:resource/id id :resource/label id :race/case id :race/kind kind} more))
        by     (fn [c id cost at step lowered methods] (solution id "merged" cost at "me" :race/case c :race/step step :race/lowered lowered :race/methods methods))
        cases  (:cases (race/board [(a-case "A-1" "Row orders") (a-case "A-2" "Row orders") (a-case "B-1" "Tilings" :race/state "proven optimal")
                                    (by "A-1" "a" 35 1 "first" 12.5 ["annealing"]) (by "A-1" "b" 31 2 "new plan" 11.4 ["annealing" "beam search"])
                                    (by "A-1" "c" 30 3 "reworked" 3.2 nil)] {} []))
        [rows tilings] (race/classes cases :kind)]
    (is (= ["Row orders" 2 1 3 2 3] ((juxt :class :open :fresh :steps :told :last) rows)))
    (is (= {"new plan" {:n 1 :by 11.4} "reworked" {:n 1 :by 3.2}} (:moves rows)) "the first says how good the reference was, no more")
    (is (= [{:method "annealing" :n 2 :fell 2} {:method "beam search" :n 1 :fell 1}] (:ways rows)))
    (is (= ["Tilings" 0 1] ((juxt :class :open :cases) tilings)))
    (is (empty? (race/classes cases :topic)))))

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

(defn- a-case [id unit & steps]
  (let [steps (vec (for [[sid cost at] steps] {:id sid :cost cost :at at :from 40}))]
    {:id id :label id :unit unit :baseline 42 :reference 40 :steps steps :record (peek steps)
     :to-beat (or (:cost (peek steps)) 40)}))

(deftest what-to-try-elsewhere
  (let [try-it (fn [cases links]
                 (map (juxt :to :from :why :gain)
                      (race/transfers cases links #(subs % 0 1))))
        a      (a-case "A" "ops" ["A1" 35 1] ["A2" 30 5])]
    (testing "one that improved after the other's record"
      (is (= [["B" "A" "resembles" nil]] (try-it [a (a-case "B" "ops" ["B1" 33 3])] [["B1" "resembles" "A1"]])))
      (is (empty? (try-it [a (a-case "B" "ops" ["B1" 33 6])] [["B1" "resembles" "A1"]])))
      (is (empty? (try-it [(a-case "A" "ops" ["A2" 30 5]) (a-case "B" "ops" ["B1" 33 3])] [["B1" "resembles" "A2"]]))
          "solved later isn't solved better"))
    (testing "not what is there already, nor where nothing can be gained"
      (is (empty? (try-it [a (a-case "B" "ops" ["B1" 33 3])] [["A2" "same plan as" "B1"]])))
      (is (empty? (try-it [a (a-case "B" "ops" ["B1" 33 3])] [["B1" "resembles" "A1"] ["A2" "resembles" "B1"]])))
      (is (empty? (try-it [a (assoc (a-case "B" "ops" ["B1" 33 3]) :optimal? true)] [["B1" "resembles" "A1"]]))))
    (testing "costs are compared only when they count the same"
      (is (= [["B" "A" "same problem as" 3]] (try-it [a (a-case "B" "ops" ["B1" 33 9])] [["B" "same problem as" "A"]])))
      (is (= [["B" "A" "same problem as" 10]] (try-it [a (a-case "B" "ops")] [["B" "same problem as" "A"]])))
      (is (empty? (try-it [a (a-case "B" "ops" ["B1" 30 3])] [["B" "same problem as" "A"]])))
      (is (empty? (try-it [a (a-case "B" "bytes" ["B1" 33 9])] [["B" "same problem as" "A"]]))))
    (testing "of one shape, the cheaper one is ahead whenever it was, if the terms are the same"
      (let [old  (assoc (a-case "A" "ops" ["A1" 30 1]) :terms 1)
            with (fn [terms cost] (map :ahead (race/transfers [old (assoc (a-case "B" "ops" ["B1" cost 9]) :terms terms)]
                                                              [["B" "same shape as" "A"]] #(subs % 0 1))))]
        (is (= [5] (with 1 35)))
        (is (empty? (with 1 30)))
        (is (empty? (with 2 35)))))
    (testing "a circuit may do what a bilinear plan may not"
      (let [b    (a-case "B" "ops" ["B1" 33 3])
            with (fn [from to] (map second (try-it [(assoc a :checker from) (assoc b :checker to)] [["B" "same shape as" "A"]])))]
        (is (= ["A"] (with "BilinearTensor" "ArithmeticCircuit")))
        (is (empty? (with "ArithmeticCircuit" "BilinearTensor")))))
    (testing "one that was never beaten can be behind one like it"
      (let [try-by (fn [rel terms] (map (juxt :to :here :cost :ahead)
                                        (race/transfers [(assoc (a-case "A" "ops" ["A1" 29 1]) :terms 1)
                                                         (assoc (a-case "B" "ops") :terms terms :to-beat 30)]
                                                        [["B" rel "A"]] #(subs % 0 1))))]
        (is (= [["B" 30 29 1]] (try-by "same tensor as" 2) (try-by "same shape as" 1)))
        (is (empty? (try-by "same shape as" 2)) "costs that can't be compared, and nothing newer")))
    (testing "an order of rows is for rows that read the same"
      (let [with (fn [terms] (count (try-it [(assoc a :checker "PermutationCache" :terms 1)
                                             (assoc (a-case "B" "ops" ["B1" 33 3]) :checker "PermutationCache" :terms terms)]
                                            [["B" "same shape as" "A"]])))]
        (is (= [1 0] [(with 1) (with 2)]))))
    (testing "alike through the first of their kind"
      (is (= #{["B" "A" "same problem as" 3] ["C" "A" "variant of" nil]}
             (set (try-it [a (a-case "B" "ops" ["B1" 33 3]) (a-case "C" "ops" ["C1" 33 3])]
                          [["A" "variant of" "C"] ["B" "same problem as" "A"]])))))))

(deftest where-to-look-next
  (let [a-case (fn [id chance & [more]] (merge {:id id :label id :chance chance} more))
        look   (fn [cases links] (map (juxt :id (comp (partial map :id) :others)) (race/prospects cases links)))]
    (is (= [["a" []] ["b" []] ["c" []]] (look [(a-case "c" "slight") (a-case "b" "fair") (a-case "a" "good")] [])))
    (testing "cases that are one problem are one line, by the most promising of them"
      (is (= [["b" ["a" "c"]]]
             (look [(a-case "a" "fair") (a-case "b" "good") (a-case "c" "slight")] [["b" "same shape as" "a"] ["c" "variant of" "a"]]))))
    (testing "what was searched in vain comes after what wasn't, but a better one somewhere else says nothing"
      (is (= ["b" "c" "a"] (map first (look [(a-case "a" "good" {:tried {:verdict "levelled off"}}) (a-case "b" "good" {:tried {:verdict "fell short"}})
                                            (a-case "c" "fair")] [])))))
    (testing "a search that didn't get to the record wasn't good enough to tell"
      (is (= ["b" "a"] (map first (look [(a-case "a" "fair") (a-case "b" "slight" {:tried {:verdict "fell short" :hits 3 :runs 4}})] [])))))
    (testing "a search that rarely ends at its best has more to find"
      (is (= ["b" "a"] (map first (look [(a-case "a" "fair") (a-case "b" "slight" {:tried {:verdict "rarely equalled" :hits 2 :runs 10}})] [])))))
    (testing "nor are cases of one race that promise the same"
      (let [of-race #(a-case %1 %2 {:race "R"})
            found   (race/prospects [(of-race "a" "good") (of-race "b" "good") (of-race "c" "slight") (a-case "d" "good")] [["d" "variant of" "b"]])]
        (is (= [["a" ["b"] ["d"]] ["c" [] []]] (map (juxt :id (comp (partial map :id) :sisters) (comp (partial map :id) :others)) found)))))
    (testing "what someone works on now comes after what nobody does, also under another name"
      (is (= [["c" false] ["a" true] ["d" true]]
             (map (juxt :id :busy?) (race/prospects [(a-case "a" "good" {:race "R"}) (a-case "b" "good" {:busy? true}) (a-case "c" "slight" {:race "R"}) (a-case "d" "fair" {:busy? true})]
                                                    [["b" "same tensor as" "a"]])))))
    (testing "what is on its way needs nobody else"
      (is (= ["b" "a"] (map first (look [(a-case "a" "good" {:claims [{:id "s" :standing :leads :by "x"}]}) (a-case "b" "slight")] [])))))
    (is (empty? (look [(a-case "a" nil {:optimal? true})] [])))))
