(ns akashi.util-test
  (:require ["child_process" :as cp]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(defn- pause!
  "Keeps this process from doing anything, as loading new code or a big scene does."
  [seconds]
  (cp/spawnSync "sleep" #js [(str seconds)]))

(deftest an-answer-that-came-during-a-pause-is-read
  (async done
    (let [small (util/exec "echo" ["hello"] {:timeout 300})
          ;; more than fits in a pipe, so the program has to wait for us to read on
          large (util/exec "seq" ["200000"] {:timeout 300})
          given (util/exec "cat" [] {:timeout 300 :input "a\u0000b"})]
      (pause! 1.6)
      (-> (js/Promise.all #js [small large given])
          (.then (fn [[small large given]]
                   (is (= "hello\n" small))
                   (is (= 200000 (count (str/split-lines large))))
                   (is (= "a\u0000b" given))))
          (.catch #(is (nil? %)))
          (.then done)))))

(deftest a-program-that-takes-too-long-is-stopped
  (async done
    (let [start (js/Date.now)
          ended (fn [args options]
                  (.then (util/exec "sh" args options) (constantly :answered) (juxt ex-message ex-data)))]
      (-> (js/Promise.all
           #js [(ended ["-c" "echo early; exec sleep 5"] {:timeout 200})
                (ended ["-c" "sleep 5 & wait"] {:timeout 200})
                (ended ["-c" "trap '' TERM; sleep 2; sleep 2"] {:timeout 200})
                (ended ["-c" "echo no >&2; exit 3"] {:timeout 5000})])
          (.then (fn [[slow with-child stubborn failed]]
                   (testing "also when it, or what it started, goes on regardless"
                     (is (= ["sh timed out after 0.2 s" {:timed-out? true}] slow with-child stubborn)))
                   (is (= ["no" {:timed-out? false}] failed))
                   (is (< (- (js/Date.now) start) 3000))))
          (.then done)))))
