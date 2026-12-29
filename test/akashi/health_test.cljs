(ns akashi.health-test
  (:require [akashi.health :as health]
            [cljs.test :refer [deftest is]]))

(defn- problem [status code & {:as more}]
  (health/problem (merge {:docker/status status :docker/exit-code code} more)))

(deftest problems
  (is (= {:severity :failing :cause "Keeps crashing: command not found (exit 127)"}
         (problem "restarting" 127)))
  (is (= {:severity :failing :cause "Keeps crashing"} (problem "restarting" nil))
      "logs written before exit codes were recorded")
  (is (= {:severity :stopped :cause "Stopped (exit 1)"} (problem "exited" 1)))
  (is (= :failing (:severity (problem "running" nil :docker/unhealthy? true))))
  (is (= "Ran out of memory" (:cause (problem "exited" 137 :docker/oom? true))))
  (doseq [code [0 130 137 143 nil]] (is (nil? (problem "exited" code))))
  (is (nil? (problem "running" nil)))
  (is (= "Stopped (exit 1)" (:cause (problem "exited" 1 :docker/lost-folders ["/a"]))))
  (is (= "Stopped, and a mounted folder is gone"
         (:cause (problem "exited" 0 :docker/lost-folders ["/a"]))))
  (is (nil? (problem "created" 0)))
  (is (= :failing (:severity (health/problem {:git/repo "/r" :git/conflicts ["a"]}))))
  (is (= :stopped (:severity (health/problem {:process/pid 1 :process/zombie? true}))))
  (is (nil? (health/problem {:git/repo "/r" :git/changes 3})))
  (is (nil? (health/problem {:file/path "/a"}))))

(deftest patterns
  (let [ps [{:id 1 :cause "a" :severity :stopped :project "p"}
            {:id 2 :cause "a" :severity :stopped :project "p"}
            {:id 3 :cause "b" :severity :failing :project "q"}
            {:id 4 :cause "c" :severity :stopped}
            {:id 5 :cause "c" :severity :stopped}]]
    (is (= [["b" 1 #{3}] ["a" 0 #{1 2}] ["c" 0 #{4 5}]]
           (map (juxt :title :failing :ids) (health/by-cause ps))))
    (is (= [["/x" #{1 2}] ["/y" #{2}]]
           (map (juxt :title :ids)
                (health/by-folder [{:id 1 :severity :stopped :folders ["/x"]}
                                   {:id 2 :severity :stopped :folders ["/x" "/y"]}
                                   {:id 3 :severity :stopped}]))))
    (is (= ["p"] (map :title (health/by-project ps))))))

(deftest circles-are-found
  (is (= {} (health/circles [[:a :b] [:b :c] [:a :c]])))
  (is (= {:a #{:a :b} :b #{:a :b} :d #{:d :e :f} :e #{:d :e :f} :f #{:d :e :f}}
         (health/circles [[:x :a] [:a :b] [:b :a] [:b :between] [:between :d]
                          [:d :e] [:e :f] [:f :d] [:f :y]]))
      "a node between two circles is on neither"))
