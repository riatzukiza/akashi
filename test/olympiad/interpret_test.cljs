(ns olympiad.interpret-test
  (:require [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]
            [olympiad.dsl :refer [defaction]]
            [olympiad.interpret :as interpret]
            [olympiad.measure :as measure]))

(defonce ^:private did (atom []))
(defaction note [x] (swap! did conj x) x)
(defaction later [x] (js/Promise. (fn [resolve] (js/setTimeout #(do (swap! did conj x) (resolve x)) 5))))
(defaction fail [] (throw (js/Error. "no")))
(defaction count-to [n] (<= n (count (swap! did conj :asked))))
(defaction work [ms] (let [end (+ ms (js/performance.now))] (while (< (js/performance.now) end))))
(defaction tally [n] (measure/tally! :things n))

(def ^:private clock "A subject that measures nothing." {:start (fn [] (js/Promise.resolve (fn [] (js/Promise.resolve {:n 1})))) :sessions {}})

(defn- doing
  "Resolves to [samples or what went wrong, what was done]."
  [trial & [context]]
  (reset! did [])
  (.then (.catch (interpret/run! trial (merge {:self clock :around {:begin (fn [_ _]) :end (fn [_ _])}} context)) ex-message)
         (fn [samples] [samples @did])))

(defn- all-of [done & promises] (-> (js/Promise.all (into-array promises)) (.catch #(is (nil? %))) (.finally done)))
(defn- one-by-one [done & fs] (-> (reduce (fn [p f] (.then p f)) (js/Promise.resolve) fs) (.catch #(is (nil? %))) (.finally done)))

(deftest what-the-steps-do
  (async done
    (one-by-one done
      #(.then (doing {:trial/given   [[:a [:do ::later 1]] [:_ [:do ::note 2]]]
                      :trial/perform [[:sample :s {:times 2 :warmup 1} [[:do ::later [:ref :a]] [:do ::note {:in [[:ref :a]]}]]]
                                      [:let [[:b [:do ::note 5]]] [[:repeat 2 [[:do ::note [:ref :b]]]]]]
                                      [:record :r :bytes [:do ::later 7]]]
                      :trial/cleanup [[:do ::note [:ref :a]]]})
              (fn [[samples did]]
                (is (= {:s {:n [1 1]} :r {:bytes [7]}} samples))
                (is (= [1 2, 1 {:in [1]}, 1 {:in [1]}, 1 {:in [1]}, 5 5 5, 7, 1] did) "in turn, and with what was given")))
      #(.then (doing {:trial/perform [[:sample :s {:times 9} []] [:sample :once {} []]]} {:passes 2})
              (fn [[samples]] (is (= {:s {:n [1 1]} :once {:n [1]}} samples))))
      #(.then (doing {:trial/perform [[:parallel [[:do ::later 1] [:do ::note 2]]]]}) (fn [[_ did]] (is (= [2 1] did))))
      #(.then (doing {:trial/perform [[:until {:every 1} [:do ::count-to 3]]]}) (fn [[_ did]] (is (= 3 (count did)))))
      #(.then (doing {:trial/perform [[:until {:every 1 :within 20} [:do ::count-to 1000]]]}) (fn [[why]] (is (str/includes? why "Not within 20 ms"))))
      #(.then (doing {:trial/perform [[:record :r :bytes [:do ::note "many"]]]}) (fn [[why]] (is (str/includes? why "takes a number"))))
      #(.then (doing {:trial/perform [[:repeat 20000 [[:do ::note 1]]]]}) (fn [[_ did]] (is (= 20000 (count did)) "the stack doesn't grow"))))))

(deftest it-is-cleaned-up-after-a-failure
  (async done
    (one-by-one done
      #(.then (doing {:trial/given [[:a [:do ::note 1]] [:b [:do ::fail]]] :trial/perform [[:do ::note 2]]
                      :trial/cleanup [[:do ::note [:ref :b]] [:do ::note [:ref :a]]]})
              (fn [[why did]]
                (is (= "no" why))
                (is (= [1 1] did) "what there was of it, though some can't be"))))))

(deftest measuring-this-process
  (async done
    (one-by-one done
      #(.then (doing {:trial/perform [[:sample :busy {} [[:do ::work 60] [:do ::tally 3]]] [:sample :waits {} [[:pause 60]]]]} {:self measure/self})
              (fn [[{:keys [busy waits]}]]
                (is (<= 59 (first (:wall-ms busy))))
                (is (<= 50 (first (:blocked-ms busy))) "also when it blocks right from the start")
                (is (<= 50 (first (:wall-ms waits))))
                (is (< (first (:cpu-ms waits)) 45))
                (is (< (first (:blocked-ms waits)) 45))
                (is (= [3] (:things busy)))
                (is (= [0] (:things waits))))))))

(deftest telling-and-looking
  (let [trial {:trial/id :a/b :trial/level :unit :trial/given [[:dir [:do ::note 1]]]
               :trial/perform [[:sample :s {:times 2} [[:do ::note [:ref :dir]]]] [:let [[:x [:do ::gone]]] [[:do ::note [:ref :x]] [:do ::note [:ref :y]]]]]
               :trial/expect [[:<= [:/ [:max :s :n] 2] 4]]}
        text  (str/join "\n" (interpret/explain trial))]
    (reset! did [])
    (is (str/includes? text "dir = olympiad.interpret-test/note 1"))
    (is (str/includes? text "measure :s, 2 times\n      olympiad.interpret-test/note dir"))
    (is (str/includes? text "max of :s :n / 2 <= 4"))
    (is (= ["there is no action :olympiad.interpret-test/gone" "nothing is given as y"] (interpret/unknown trial)))
    (is (= [] @did) "nothing was done")))
