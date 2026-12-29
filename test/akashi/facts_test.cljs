(ns akashi.facts-test
  (:require [akashi.main.views :as views]
            [akashi.renderer.facts :as facts]
            [cljs.test :refer [deftest is testing]]))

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
