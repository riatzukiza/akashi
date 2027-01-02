(ns olympiad.coverage-test
  (:require ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]
            [cljs.test :refer [async deftest is]]
            [olympiad.coverage :as coverage]
            [olympiad.measure :as measure]
            [olympiad.profile :as profile]
            [olympiad.source :as source]))

(defn- reached [x] (if (pos? x) (inc x) (dec x)))
(defn- not-reached [x] (* 2 x))
(defn- only-before [x] (+ 3 x))

(deftest where-functions-are
  (is (= [{:name "a" :from 1 :to 3} {:name "b" :from 4 :to 4} {:name "area :circle" :from 7 :to 8} {:name "c" :from 9 :to 9}]
         (source/functions "(ns x)\n(defn a\n  [x]\n  (inc x))\n(defn- ^js b [] 1)\n(def d 3)\n(defmulti area :kind)\n(defmethod area :circle [x]\n x)\n(defn ^{:doc \"x y\"} c [] 2)")))
  (is (= "akashi.main.old-log" (source/namespace-of "akashi/main/old_log.cljs"))))

(deftest source-maps
  (is (= [[[0 0 0] [4 0 1]] [] [[2 1 0]]] (js->clj (source/mapped "AAAA,IACA;;ECDA")))
      "columns start again on each line, the rest goes on")
  (let [part {:mappings "AAAA" :sources ["a.cljs"] :sourcesContent ["(defn f [] 1)"]}
        {:keys [lines sources functions]} (source/read-map (clj->js {:sections [{:offset {:line 1 :column 0} :map part} {:offset {:line 1 :column 9} :map (assoc part :sources ["b.cljs"])}]}))]
    (is (= [[] [[0 0 0] [9 1 0]]] (js->clj lines)))
    (is (= ["a.cljs" "b.cljs"] sources))
    (is (= 2 (count functions)))))

(deftest what-was-reached
  (async done
    (let [post! (get-in measure/self [:sessions :node]) here "olympiad/coverage_test.cljs"]
      (only-before 1)
      (-> (coverage/start! post!)
          (.then (fn [_] (reached 1) (coverage/take! post! #(= here %))))
          (.then (fn [found]
                   (let [dir (fs/mkdtempSync (path/join (os/tmpdir) "olympiad-test-"))]
                     (fs/mkdirSync (path/join dir "olympiad"))
                     (fs/copyFileSync (path/join "test" here) (path/join dir here))
                     (fs/writeFileSync (path/join dir "never_loaded.cljs") "(ns never-loaded)\n(defn f [] 1)")
                     (let [rows (coverage/report dir found) {:keys [missing]} (second rows)]
                       (is (= ["never-loaded" "olympiad.coverage-test"] (map :ns rows)))
                       (is (= ["f"] (:missing (first rows))) "also what no trial knows of")
                       (is (not-any? #{"reached"} missing))
                       (is (= ["not-reached" "only-before"] (filter #{"not-reached" "only-before"} missing)) "nor what ran before"))
                     (fs/rmSync dir #js {:recursive true}))))
          (.then (fn [_] (not-reached 1) (js/Promise.all #js [(post! "Profiler.stopPreciseCoverage") (post! "Debugger.disable")])))
          (.catch #(is (nil? %)))
          (.finally done)))))

(defn- slow [ms] (let [end (+ ms (js/performance.now))] (while (< (js/performance.now) end))))

(deftest where-the-time-went
  (async done
    (let [post! (get-in measure/self [:sessions :node])]
      (-> (profile/start! post!)
          (.then (fn [_] (slow 80) (profile/stop! post!)))
          (.then (fn [found]
                   (let [{:keys [busy-ms total]} (profile/hottest found 30)]
                     (is (< 60 busy-ms))
                     (is (< 60 (get (into {} total) "olympiad.coverage-test/slow" 0))))))
          (.catch #(is (nil? %)))
          (.finally done)))))
