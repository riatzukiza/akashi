(ns olympiad.remote-test
  (:require ["node:child_process" :as cp]
            [cljs.test :refer [async deftest is]]
            [olympiad.remote :as remote]))

(def ^:private program
  "globalThis.busy = (ms) => { setTimeout(() => { const end = Date.now() + ms; while (Date.now() < end); }, 30); }; setInterval(() => {}, 1000);")

(deftest measuring-another-process
  (async done
    (let [child (.spawn cp (.-execPath js/process) #js ["--inspect=0" "-e" program])
          said  (atom "") found (atom nil)
          node! (js/Promise. (fn [resolve] (.on (.-stderr child) "data" #(when-let [a (:node (remote/addresses (swap! said str %)))] (resolve a)))))
          measured (fn [code ms]
                     (.then ((:start (remote/subject :node (:post! @found))))
                            (fn [stop]
                              (-> (remote/evaluate! (:post! @found) code)
                                  (.then (fn [_] (js/Promise. #(js/setTimeout % ms))))
                                  (.then (fn [_] (stop)))))))]
      (-> node!
          (.then remote/connect!)
          (.then (fn [it] (reset! found it) (remote/evaluate! (:post! it) "({a: [1, 2]})")))
          (.then (fn [answer] (is (= {"a" [1 2]} (js->clj answer))) (measured "busy(300)" 400)))
          (.then (fn [{:keys [blocked-ms cpu-ms wall-ms]}]
                   (is (<= 200 blocked-ms 1000) "how long it gave nobody a turn")
                   (is (<= 200 cpu-ms))
                   (is (<= 399 wall-ms))
                   (measured "0" 200)))
          (.then (fn [{:keys [blocked-ms cpu-ms]}] (is (< blocked-ms 150)) (is (< cpu-ms 150))))
          (.then (fn [_] (.then (remote/evaluate! (:post! @found) "nope.nothing") (fn [_] (is false)) #(is (re-find #"nope is not defined" (.-message %))))))
          (.then (fn [_] (.kill child) (js/Promise. #(.on child "exit" %))))
          (.then (fn [_] (.then ((:post! @found) "Runtime.enable") (fn [_] (is false)) #(is (re-find #"gone|closed" (.-message %)) "it says so, and doesn't wait for ever"))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (.kill child) (done)))))))
