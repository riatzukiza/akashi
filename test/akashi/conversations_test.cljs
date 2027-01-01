(ns akashi.conversations-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.conversations :as conversations]
            [cljs.test :refer [async deftest is]]
            [clojure.string :as str]))

(defn- fake
  "GitHub with `issues`, an atom of {number updatedAt}, that has two comments on each, one to
  a page, and lists three issues to a page. Notes what was asked in `asked`."
  [issues asked fail?]
  (let [id #(str "I" %)]
    (fn [query vars]
      (let [vars (if (map? vars) vars {:ids (mapv second vars)})
            say  (fn [n c] {:id (str "C" n c)})]
        (js/Promise.
         (fn [resolve reject]
           (cond
             (str/includes? query "found:pullRequests")
             (resolve {:repository {:found {:totalCount 0 :pageInfo {:hasNextPage false} :nodes []}}})

             (str/includes? query "found:issues")
             (let [all  (reverse (sort-by val @issues))
                   from (js/parseInt (or (:after vars) "0"))]
               (swap! asked conj :list)
               (resolve {:repository {:found {:totalCount (count all)
                                              :pageInfo {:hasNextPage (< (+ from 3) (count all)) :endCursor (str (+ from 3))}
                                              :nodes (for [[n at] (take 3 (drop from all))] {:id (id n) :number n :updatedAt at})}}}))

             (:ids vars)
             (let [numbers (map #(js/parseInt (subs % 1)) (:ids vars))]
               (if (fail? numbers)
                 (reject (js/Error. "gh: HTTP 502"))
                 (do (swap! asked conj (vec numbers))
                     (resolve {:nodes (for [n numbers]
                                        {:id (id n) :number n :updatedAt (@issues n)
                                         :comments {:totalCount 2 :nodes [(say n "a")]
                                                    :pageInfo {:hasNextPage true :endCursor "a"}}})}))))

             :else
             (resolve {:node {:comments {:totalCount 2 :pageInfo {:hasNextPage false}
                                         :nodes [(say (subs (:id vars) 1) "b")]}}}))))))))

(deftest only-news-is-asked-for
  (async done
    (let [dir    (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
          issues (atom (into {} (for [n (range 1 9)] [n (str "2026-01-0" n)])))
          asked  (atom [])
          ask!   (fn [& [fail?]]
                   (reset! asked [])
                   (conversations/catch-up! (fake issues asked (or fail? (constantly false))) "o/n"))
          known  #(sort (keys (:issues (conversations/of-repo "o/n"))))]
      (conversations/open! dir)
      (-> (ask!)
          (.then (fn [left]
                   (is (= 0 left))
                   (is (= [:list :list :list [1 2 3 4 5 6 7 8]] @asked) "all pages, and the oldest first")
                   (is (= ["C1a" "C1b"] (map :id (get-in (conversations/of-repo "o/n") [:issues 1 :comments :nodes])))
                       "with what didn't fit on the first page")
                   (ask!)))
          (.then (fn [_]
                   (is (= [:list] @asked) "nothing new")
                   (swap! issues assoc 2 "2026-02-01" 9 "2026-02-02")
                   (conversations/open! nil) (conversations/open! dir) ; as after a restart
                   (ask!)))
          (.then (fn [_]
                   (is (= [:list [2 9]] @asked))
                   (is (= (range 1 10) (known)))
                   (swap! issues dissoc 3)
                   (ask!)))
          (.then (fn [_]
                   (is (= [1 2 4 5 6 7 8 9] (known)) "deleted there, so here too")
                   (swap! issues assoc 1 "2026-03-01" 4 "2026-03-02" 5 "2026-03-03")
                   ;; too much at once, and one that never works
                   (ask! #(or (next %) (= [4] %)))))
          (.then (fn [_] (is false "should tell that it failed"))
                 (fn [_]
                   (is (= [:list :list [1]] @asked) "the oldest was read before it failed")
                   (ask!)))
          (.then (fn [_]
                   (is (= [4 5] (last @asked)))
                   (is (= "2026-03-02" (get-in (conversations/of-repo "o/n") [:issues 4 :updatedAt])))
                   (swap! issues into {1 "2026-04-01" 2 "2026-04-02" 4 "2026-04-03" 5 "2026-04-04" 6 "2026-04-05"})
                   ;; the first is changed again while it is read, and then it fails
                   (ask! #(do (when (= [1] %) (swap! issues assoc 1 "2026-05-01")) (or (next %) (= [2] %))))))
          (.then (fn [_] (is false "should tell that it failed")) (fn [_] (ask!)))
          (.then (fn [_]
                   (is (= @issues (update-vals (:issues (conversations/of-repo "o/n")) :updatedAt)) "those listed below it are read too")
                   (ask!)))
          (.then (fn [_]
                   (is (= [:list] @asked))
                   (swap! issues #(-> % (dissoc 7) (assoc 10 "2026-05-02")))
                   (ask!)))
          (.then (fn [_]
                   (is (= (sort (keys @issues)) (known)) "one gone and one new is no change in how many there are")
                   (ask!)))
          (.then (fn [_] (is (= [:list] @asked))))
          (.catch #(is (nil? %)))
          (.finally (fn []
                      (conversations/open! nil)
                      (fs/rmSync dir #js {:recursive true})
                      (done)))))))

(deftest older-files-are-filled-in
  (async done
    (let [dir   (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
          file  (path/join dir "o+n.json")
          asked (atom [])
          base  (fn [n] (get-in (conversations/of-repo "o/n") [:pulls n :baseRefName]))
          ask!  (fn [fail?]
                  (reset! asked [])
                  (conversations/fill-in! (fn [_ ids]
                                            (swap! asked conj (count ids))
                                            (if (and fail? (next @asked))
                                              (js/Promise.reject (js/Error. "gh: HTTP 502"))
                                              (js/Promise.resolve {:nodes (for [[_ id] ids] {:number (js/parseInt (subs id 1)) :baseRefName "main"})})))
                                          "o/n"))]
      (fs/writeFileSync file (js/JSON.stringify (clj->js {:version 1 :issues []
                                                          :pulls (for [n (range 1 152)] (cond-> {:id (str "P" n) :number n :title "t"}
                                                                                          (= 151 n) (assoc :baseRefName "x")))})))
      (conversations/open! dir)
      (-> (ask! true)
          (.then (fn [_] (is false "should tell that it failed"))
                 (fn [_]
                   (is (= [100 50] @asked))
                   (conversations/open! nil) (conversations/open! dir)
                   (is (= 101 (count (keep base (range 1 152)))) "what came in is in the file")
                   (ask! false)))
          (.then (fn [_]
                   (is (= [50] @asked) "only what is missing")
                   (is (= ["main" "main" "x"] (map base [1 150 151])))
                   (is (= "t" (get-in (conversations/of-repo "o/n") [:pulls 1 :title])))
                   (ask! true)))
          (.then (fn [_] (is (= [] @asked) "never again")))
          (.catch #(is (nil? %)))
          (.finally (fn []
                      (conversations/open! nil)
                      (fs/rmSync dir #js {:recursive true})
                      (done)))))))
