(ns akashi.facts-test
  (:require [akashi.main.views :as views]
            [akashi.renderer.facts :as facts]
            [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]))

(defn- states [entity] (map (juxt :tone :text) (:states (facts/facts entity 0))))

(deftest states-have-a-tone
  (is (= [[:ok "running"] [:bad "unhealthy"]]
         (states {:docker/status "running" :docker/unhealthy? true})))
  (is (= [[:off "exited 143"]] (states {:docker/status "exited" :docker/exit-code 143}))
      "told to stop")
  (is (= [[:warn "exited 1"]] (states {:docker/status "exited" :docker/exit-code 1})))
  (is (= [[:ok "open"] [:bad "checks"] [:warn "changes requested"]]
         (states {:github/decision "changes requested" :github/checks "failure" :github/state "open"})))
  (is (= [[:ok "success"]] (states {:github/status "completed" :github/conclusion "success"})))
  (is (= [[:busy "in progress"]] (states {:github/status "in_progress"})))
  (is (= [[:ok "clean"]] (states {:git/changes 0}))))

(deftest what-a-pull-request-waits-for
  (is (= [[:ok "can be merged"]] (states {:github/waits-for "nobody"})))
  (is (= [[:off "waits for another pull request"]] (states {:github/waits-for "another pull request" :github/yours? true})))
  (is (= [[:warn "waits for you: a new base"]] (states {:github/waits-for "a new base" :github/yours? true})))
  (is (= [[:warn "waits for a new base"]] (states {:github/waits-for "a new base"})))
  (is (= [[:warn "waits for you to finish it"]] (states {:github/waits-for "its author to finish it" :github/yours? true})))
  (is (= [[:off "not known if it can be merged"]] (states {:github/waits-for "unknown"})))
  (let [found (facts/facts {:github/waits-for "a new base" :github/waits-also ["conflicts to be resolved"] :github/merge-state "dirty"
                            :github/failing-checks ["Lint" "Test"] :github/failing-required ["Test"]} 0)]
    (is (= ["Worked out from what GitHub says, the branches and the rules of the repository."
            "After that: conflicts to be resolved" "GitHub itself says: dirty"]
           (str/split-lines (:title (first (:states found))))))
    (is (= #{[:bad ["Test"]] [:off ["Lint"]]} (set (map (juxt :tone #(map :text (:items %))) (:lists found)))) "each once"))
  (is (= ["main: Test · threads resolved · 1 approval" "all branches but main: code scanning"]
         (map :text (:items (first (:lists (facts/facts {:github/rules [{:branches ["main"] :checks ["Test"] :threads? true :approvals 1}
                                                                        {:branches ["**"] :except ["main"] :others ["code scanning"]}
                                                                        {:branches ["**"] :hidden? true}]} 0))))))))

(deftest what-is-checked-out-and-how-far-behind
  (let [said (fn [entity] (let [{:keys [states details lists]} (facts/facts entity 0)] (mapv :text (concat states details (mapcat :items lists)))))
        main {:git/default-branch "origin/main" :git/upstream "origin/main"}]
    (is (= ["main" "3 behind origin/main, as last fetched" "1 ahead of origin/main"]
           (said (merge main {:git/head "main" :git/behind-default 3 :git/behind 3 :git/ahead 1}))) "once, as it is its upstream too")
    (is (= ["main" "0 behind origin/main"]
           (said (merge main {:git/head "main" :git/behind-default 0 :git/behind 0 :git/ahead 0 :git/out-of-date? false}))) "GitHub has nothing newer")
    (is (= ["out of date" "main" "0 behind origin/main, as last fetched"]
           (said (merge main {:git/head "main" :git/behind-default 0 :git/behind 0 :git/ahead 0 :git/out-of-date? true}))))
    (is (= ["topic" "5 behind origin/main" "0 behind origin/topic, as last fetched"]
           (said (merge main {:git/head "topic" :git/upstream "origin/topic" :git/behind-default 5 :git/behind 0 :git/ahead 0 :git/out-of-date? false})))
        "GitHub is only asked about the default branch")
    (is (= ["at abbbc8b, on no branch" "404 behind origin/main, as last fetched"]
           (said {:git/head "abbbc8b" :git/detached? true :git/default-branch "origin/main" :git/behind-default 404})))
    (testing "what is unknown says so"
      (is (= ["shallow" "main" "unknown how far behind origin/main"] (said (merge main {:git/head "main" :git/shallow? true}))))
      (is (= ["topic" "2 behind origin/main, as last fetched" "unknown how far behind origin/gone"]
             (said (merge main {:git/head "topic" :git/upstream "origin/gone" :git/behind-default 2})))))
    (is (= ["proxx pinned 404 behind" "sol pinned 0 behind" "opencode pinned, unknown how far behind"]
           (said {:git/pins {"sol" 0 "opencode" nil "proxx" 404}})))
    (is (= ["404 behind the default branch, as last fetched"] (said {:git/behind-default 404})) "a commit that is pinned")))

(deftest nothing-is-hidden-by-accident
  (is (= ["new thing 3"] (map :text (:details (facts/facts {:docker/new-thing 3} 0)))))
  (testing "but what the title says is not repeated"
    (is (empty? (facts/facts {:resource/label "a/b" :github/repo "a/b" :process/name "x"} 0)))))

(deftest one-reason-is-given-once
  (let [no "your account may not see them"
        items (fn [v] (:items (first (:lists (facts/facts {:github/not-shown v} 0)))))]
    (is (= ["No access: Runners, Code scanning" "Off: Dependabot"]
           (map :text (items [(str "Runners: " no) "Dependabot alerts: turned off"
                              (str "Code scanning alerts: " no)]))))
    (is (= (str "Runners: " no) (:title (first (items [(str "Runners: " no)])))))
    (is (= ["Everything: it is gone"] (map :text (items ["Everything: it is gone"]))))))

(deftest short-numbers
  (is (= ["now" "5m" "3h" "2d" "1y"]
         (map #(facts/ago 0 (* 1000 %)) [59 300 10800 172800 31536000])))
  (is (= ["0 B" "999 B" "1.5 KB" "17 KB" "2.0 MB"]
         (map facts/size [0 999 1500 16902 2000000]))))

(deftest git-status-lines
  (is (= [:head :off :bad :bad :ok :warn]
         (map facts/line-tone ["## main" "?? a" " D a" "UU a" "A  a" " M a"]))))

(deftest a-large-group-of-links-leaves-room-for-others
  (let [links (concat (for [n (range 100)] {:out? true :rel "changed" :other {:id n}})
                      [{:out? false :rel "changed" :other {:id "x"}}])]
    (is (= [[true "changed" 100 60] [false "changed" 1 1]]
           (map (juxt :out? :rel :total (comp count :top)) (views/link-groups links))))))
