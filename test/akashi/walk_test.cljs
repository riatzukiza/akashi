(ns akashi.walk-test
  (:require [akashi.desktop :as desktop]
            [akashi.main.session]
            [akashi.walk :as walk]
            [cljs.test :refer [deftest is testing]]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(deftest what-an-agent-may-send
  (is (nil? (walk/problem {:say "Look" :title "Tour" :choices ["Next" "Stop"] :layout "rows"
                           :views [{:file "/a.md" :part "Use" :note "first"} {:id "pr:o/n#1"} {:file "/b.clj" :line 3}]})))
  (doseq [bad [nil [] {} {:say " "} {:say 1} {:say "a" :title "two\nlines"} {:say "a" :choices "Next"} {:say "a" :choices [""]}
               {:say "a" :layout "heap"} {:say "a" :views [{}]} {:say "a" :views [{:file "/a" :id "b"}]} {:say "a" :views ["/a"]}
               {:say "a" :views [{:file "/a" :line 0}]} {:say "a" :views (repeat 7 {:file "/a"})}]]
    (is (string? (walk/problem bad)) (pr-str bad))))

(deftest steps-and-answers
  (let [one (walk/show nil {:title "Tour" :say "First" :views [{:id "a"} {:id "b"}]})
        two (walk/show (walk/answer one "Go on") {:say "Second"})]
    (is (= [:walk-1 :walk-2] (map :n (:views two))) "a step without views keeps them")
    (is (= [["First" ["Go on"]] ["Second" nil]] (map (juxt :say :answers) (:steps two))))
    (is (= [{:step 1 :text "Go on"}] (:answers two)) "kept until it is taken")
    (is (= [] (:views (walk/show two {:say "Third" :views []}))))))

(deftest where-the-windows-go
  (let [of    (fn [n & [layout]] (walk/workspace {:layout layout :views (map #(hash-map :n (walk/panel %)) (range 1 (inc n)))} "w"))
        shape (fn shape [{:keys [panel layout parts]}] (or panel (into [layout] (map shape) parts)))]
    (doseq [n (range 7) layout [nil "grid" "columns" "rows" "tabs"] :let [w (of n layout)]]
      (is (desktop/valid? [w]))
      (is (= n (count (disj (desktop/panels w) :walk)))))
    (is (= :walk (shape (:tiled (of 0)))))
    (is (= ["splith" :walk ["splith" ["splitv" :walk-1 :walk-2] :walk-3]] (shape (:tiled (of 3)))))
    (is (= "tabbed" (get-in (of 5) [:tiled :parts 1 :layout]))))
  (testing "never among your own windows"
    (is (= "walkthrough" (walk/free-name [{:name "1" :tiled {:id "x"}}])))
    (is (= "walkthrough" (walk/free-name [{:name "walkthrough" :tiled {:id "x" :panel :walk}}])))
    (is (= "walkthrough 2" (walk/free-name [{:name "walkthrough" :tiled {:id "x"} :floating []}])))))

(deftest windows-of-a-walkthrough
  (let [before @db/app-db done (atom [])
        on!    (fn [& event] (rf/dispatch-sync (vec event)))
        since! (fn [] (let [found @done] (reset! done []) found))]
    (doseq [k [:walk/open :window/close :desktop/gather :window/open]] (rf/reg-fx k (fn [x] (when (if (coll? x) (seq x) x) (swap! done conj [k x])))))
    (rf/reg-fx :resource/look-up (fn [_]))
    (rf/reg-fx :session/look-at (fn [_]))
    (reset! db/app-db (assoc akashi.main.session/initial-db :desktop [{:name "1" :focused? true :floating []}]))
    (on! :walk/show "w" {:say "a" :views [{:id "file:/a"} {:id "file:/b"}]})
    (let [[[_ opened] [_ gathered]] (since!)]
      (is (= [:walk :walk-1 :walk-2] opened))
      (is (= ["walkthrough" nil] [(get-in gathered [:workspace :name]) (:back gathered)]) "it takes you there"))
    (on! :walk/show "w" {:say "b" :views [{:id "file:/c"} {:id "file:/b"}]})
    (is (= [] (since!)) "the windows stay where you have them")
    (on! :walk/show "w" {:say "c" :views [{:id "file:/c"}]})
    (let [[closed [_ gathered]] (since!)]
      (is (= [:window/close [:walk-2]] closed))
      (is (= "1" (:back gathered)) "it doesn't take you away from where you went"))
    (on! :walk/closed :walk-1)
    (is (= [] (get-in @db/app-db [:walk :views])))
    (on! :walk/answer "  ")
    (on! :walk/answer "Good")
    (on! :walk/closed :walk)
    (is (= {:id "w" :ended? true :answers [{:step 3 :text "Good"}]} (:walk @db/app-db)) "what you said last isn't lost")
    (on! :walk/answer "More")
    (is (= 1 (count (get-in @db/app-db [:walk :answers]))))
    (on! :walk/taken "w")
    (is (nil? (:walk @db/app-db)))
    (reset! db/app-db before)))
