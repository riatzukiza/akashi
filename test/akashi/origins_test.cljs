(ns akashi.origins-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.origins :as origins]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is]]
            [clojure.string :as str]))

(def ^:private first-commit (str/join (repeat 40 "a")))
(def ^:private nowhere (str/join (repeat 40 "b")))

(defn- repo [full & more] (merge {:nameWithOwner full :url (str "https://github.com/" full) :isPrivate false :isArchived false :isFork false} (apply hash-map more)))

(deftest the-likeliest-first
  (let [listed {"me/tool" (repo "me/Tool" :isFork true) "org/tool" (repo "org/Tool") "org/other" (repo "org/other")}]
    (is (= ["org/tool" "me/tool"] (origins/candidates listed #{"/gone/Tool"})) "the original before its fork")
    (is (= ["me/tool" "org/tool"] (origins/candidates listed #{"/gone/orgs/me/tool/src"})) "unless the folder says whose")
    (is (= [] (origins/candidates listed #{"/gone/tools"})))))

(deftest folders-that-projects-agree-on
  (is (= {"/a" "me/a"} (origins/by-folder {"1" #{"/a" "/both"} "2" #{"/both"} "3" #{"/c"}} {"1" "me/a" "2" "me/b"}))))

(deftest repositories-of-projects
  (async done
    (let [root     (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))
          exec     util/exec asked (atom [])
          page     (fn [nodes next] (js/JSON.stringify (clj->js {:data {:viewer {:repositories {:nodes nodes :pageInfo {:hasNextPage (some? next) :endCursor next}}}}})))
          answer   (fn [[_ what :as args]]
                     (swap! asked conj what)
                     (cond
                       (= "graphql" what) (js/Promise.resolve (if (some #(str/includes? % "after:") args)
                                                                (page [(repo "me/old")] nil)
                                                                (page [(repo "me/Fork" :isFork true :parent (repo "org/Fork")) nil] "next")))
                       (= (str "repos/me/old/commits/" first-commit) what) (js/Promise.resolve "0\n")
                       :else (js/Promise.reject (js/Error. "gh: No commit found (HTTP 422)"))))
          projects {(origins/sum "org/Fork") #{"/gone/x"} first-commit #{"/gone/old"} nowhere #{"/gone/old/part"}}]
      (set! util/exec (fn ([_ args] (answer args)) ([_ args _] (answer args))))
      (origins/open! root)
      (-> (origins/poll! projects)
          (.then (fn []
                   (is (= "org/fork" (origins/of (origins/sum "org/Fork") "/gone/x")) "by its remote, which was a fork's original")
                   (is (= "me/old" (origins/of first-commit "/gone/old")) "by its first commit")
                   (is (nil? (origins/of nowhere "/gone/old")) "not by its name")
                   (is (= "me/old" (origins/of nil "/gone/old")) "one without a project goes by its folder")
                   (is (nil? (origins/of nil "/gone")))
                   (is (= {"org/fork" nil "me/old" true} (update-vals (origins/used) :mine?)) "what yours was forked from isn't yours")
                   (let [n (count @asked)]
                     (is (nil? (origins/poll! projects)) "what can't be told isn't asked again and again")
                     (origins/open! root)
                     (is (nil? (origins/poll! projects)))
                     (is (= n (count @asked)))
                     (is (= "me/old" (origins/of nil "/gone/old")) "also after a restart"))))
          (.catch #(is (nil? %)))
          (.finally (fn [] (set! util/exec exec) (origins/open! (path/join root "none")) (fs/rmSync root #js {:recursive true :force true}) (done)))))))
