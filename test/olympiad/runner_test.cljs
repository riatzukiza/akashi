(ns olympiad.runner-test
  "With a worker that does as it is told by the name of the trial."
  (:require ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]
            [cljs.test :refer [async deftest is testing]]
            [olympiad.cli :as cli]
            [olympiad.runner :as runner]))

(def ^:private worker
  "const fs = require('fs');
   process.once('message', (job) => {
     const name = /:trial\\/id :t\\/([a-z-]+)/.exec(job)[1];
     const took = (ms) => process.send(`{:speed 1 :samples {:s {:wall-ms [${ms}]}}}`, () => process.exit(0));
     if (name === 'quick') took(5);
     if (name === 'slow') took(50);
     if (name === 'better') { const f = __filename + '.seen'; const again = fs.existsSync(f); fs.writeFileSync(f, ''); took(again ? 5 : 50); }
     if (name === 'crashes') { console.log('so long'); process.exit(3); }
     if (name === 'hangs') { const c = require('child_process').spawn('sleep', ['60']); fs.writeFileSync(__filename + '.child', String(c.pid)); }
   });")

(defn- trial [id] {:trial/id (keyword "t" id) :trial/level :unit :trial/perform [] :trial/expect [[:<= [:median :s :wall-ms] 10]]})
(defn- alive? [pid] (try (.kill js/process pid 0) (not (re-find #"\) Z " (fs/readFileSync (str "/proc/" pid "/stat") "utf8"))) (catch :default _ false)))

(deftest each-in-a-process
  (async done
    (let [dir  (fs/mkdtempSync (path/join (os/tmpdir) "olympiad-test-")) script (path/join dir "worker.js")
          run  (fn [options & ids] (runner/run! (map trial ids) (merge {:mode :measure :script script :tolerance 0.25} options) (fn [_])))
          of   (fn [results] (mapv (juxt (comp name :id) :status) results))]
      (fs/writeFileSync script worker)
      (-> (run {} "quick" "slow" "crashes")
          (.then (fn [results]
                   (is (= [["quick" :passed] ["slow" :failed] ["crashes" :error]] (of results)))
                   (is (= ["Its process ended by 3" "so long\n"] ((juxt :error :output) (peek results))))
                   (run {:fail-fast true} "quick" "slow" "quick")))
          (.then (fn [results] (is (= 2 (count results))) (run {:retry 2} "better" "slow")))
          (.then (fn [results] (is (= [[:passed 2] [:failed 3]] (map (juxt :status :tries) results))) (run {:jobs 3} "slow" "quick" "quick")))
          (.then (fn [results] (is (= ["slow" "quick" "quick"] (map first (of results))) "in the order they were given in") (run {:mode :profile} "slow")))
          (.then (fn [results] (is (= [["slow" :done]] (of results))) (run {:baseline {:trials {:t/quick {:s {:wall-ms {:median 1}}}}}} "quick")))
          (.then (fn [[{:keys [status slower]}]] (is (= [:failed [:wall-ms]] [status (map :metric slower)])) (run {:timeout 1500} "hangs")))
          (.then (fn [[{:keys [status error]}]]
                   (is (= [:error "Not done within 1500 ms"] [status error]))
                   (js/Promise. #(js/setTimeout % 50))))
          (.then (fn [_] (is (not (alive? (js/parseInt (fs/readFileSync (str script ".child") "utf8")))) "nor is what it started still there")))
          (.catch #(is (nil? %)))
          (.finally (fn [] (fs/rmSync dir #js {:recursive true}) (done)))))))

(deftest the-command-line
  (is (= {:levels [:unit :e2e] :tags [:a :b] :like ["git" "x/y"] :retry 2 :compare true :save-baseline "b.edn" :verbose true}
         (cli/parse ["git" "--level" "unit,e2e" "--tag=a" "--tag" "b" "x/y" "--retry" "2" "--compare" "--save-baseline=b.edn" "-v"])))
  (is (= {:compare true :like ["git"]} (cli/parse ["--compare" "git"])) "what follows is a name")
  (is (= {:export "-"} (cli/parse ["--export" "-"])))
  (doseq [wrong [["--wat"] ["--level" "huge"] ["--retry" "x"] ["--retry" "1.5"] ["--slack" "0"] ["--plan"] ["--plan" "--list"] ["--list=3"]]]
    (is (thrown? js/Error (cli/parse wrong)) (pr-str wrong)))
  (testing "an order for each seed"
    (is (= (cli/shuffled 7 (range 20)) (cli/shuffled 7 (range 20))))
    (is (not= (cli/shuffled 7 (range 20)) (cli/shuffled 8 (range 20))))
    (is (= (range 20) (sort (cli/shuffled 7 (range 20)))))))
