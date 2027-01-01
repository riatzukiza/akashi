(ns akashi.remote-test
  (:require [akashi.main.github :as github]
            [akashi.main.remote :as remote]
            [akashi.main.util :as util]
            [cljs.test :refer [async deftest is]]
            [clojure.string :as str]))

(deftest addresses-on-github
  (doseq [[url id part]
          [["https://github.com/O/N" "github-file:o/n@:"]
           ["https://www.github.com/o/n.git" "github-file:o/n@:"]
           ["https://github.com/o/n#install" "github-file:o/n@:" "install"]
           ["https://github.com/o/n/issues/7#issuecomment-1" "issue:o/n#7"]
           ["https://github.com/o/n/pull/8/files" "pr:o/n#8"]
           ["https://github.com/o/n/blob/main/Docs/a%20b.md#x-y" "github-file:o/n@main:Docs/a b.md" "x-y"]
           ["https://github.com/o/n/tree/main/docs/" "github-file:o/n@main:docs"]
           ["https://github.com/o/n/blob/main/a.pdf#page=2" "github-file:o/n@main:a.pdf" "page=2"]
           ["https://github.com/o/n/raw/main/a.pdf" "github-file:o/n@main:a.pdf"]
           ["https://github.com/o/n/blob/main/p.png"] ["https://github.com/o/n/actions"] ["https://github.com/o/n/issues"]
           ["https://github.com/orgs/o"] ["https://github.com/o"]
           ["https://github.com/o/n/blob/main/../../../user"] ["https://github.com/o/n/blob/main/%2e%2e/x.md"]]]
    (is (= [id part] ((juxt :id :part) (remote/address url))) url))
  (is (= "web:https://github.com.evil.com/o/n" (:id (remote/address "https://github.com.evil.com/o/n"))) "somewhere else altogether")
  (is (= "https://github.com/o/n/blob/main/Docs/a%20b.md" (remote/url "github-file:o/n@main:Docs/a b.md")))
  (is (= "https://github.com/o/n/pull/8" (remote/url "pr:o/n#8")))
  (doseq [bad ["issue:o/n#x" "issue:../n/m#1" "github-file:o/n@main:a/../b" "file:/etc/passwd" "github-file:o@:" nil 7]]
    (is (nil? (remote/parse bad)) (str bad))))

(deftest links-in-files-on-github
  (let [{:keys [title to mentions]}
        (remote/learn "github-file:o/n@main:docs/a.md"
                      {:about {:kind :file :markdown? true :path "docs/a.md"}
                       :text  "# T\n[b](b.md#p) [up](../c.md) [top](/d.md) [here](#h) [out](../../x.md) [pic](p.png) [i](https://github.com/o/n/issues/1) [m](mailto:a@b.c) [w](https://e.org)"})]
    (is (= "T" title))
    (is (= 9 (count mentions)))
    (is (= {"b.md#p" ["github-file:o/n@main:docs/b.md" "p"] "../c.md" ["github-file:o/n@main:c.md" nil]
            "/d.md" ["github-file:o/n@main:d.md" nil] "#h" [nil "h"] "p.png" [nil nil]
            "https://github.com/o/n/issues/1" ["issue:o/n#1" nil] "https://e.org" ["web:https://e.org/" nil]}
           (update-vals to (juxt :id :part)))))
  (is (= "github-file:o/n@:docs/b.md"
         (:id (get (:to (remote/learn "github-file:o/n@:" {:about {:kind :file :markdown? true :path "README.md"} :text "[b](docs/b.md)"})) "docs/b.md")))
      "from a README"))

(deftest links-in-what-people-wrote
  (let [{:keys [mentions to title]}
        (remote/learn "issue:o/n#7"
                      {:about {:title "Broken"}
                       :look  {:talk    [{:body "<p><a class=\"user-mention\" href=\"https://github.com/bob\">@bob</a> <a class=\"x\" href=\"https://github.com/o/n/pull/8\">#8</a></p>"}]
                               :threads [{:comments [{:body "<a href=\"/o/n/blob/main/a.md\">a</a> <a href=\"https://e.org/?a=1&amp;b=2\">e</a>"}]}]}})]
    (is (= "Broken" title))
    (is (= [[:url "https://github.com/o/n/pull/8"] [:url "/o/n/blob/main/a.md"] [:url "https://e.org/?a=1&b=2"]] mentions))
    (is (= ["pr:o/n#8" "github-file:o/n@main:a.md" "web:https://e.org/?a=1&b=2"] (map #(:id (to (second %))) mentions)))))

(deftest pdfs-on-github
  (async done
    (let [exec  util/exec
          asked (atom [])
          b64   #(.toString (js/Buffer.from %) "base64")
          large (str "%PDF-1.7 " (str/join (repeat 50 "x")))
          said  {"small.pdf" {:encoding "base64" :content (b64 "%PDF-1.4 x") :size 10}
                 "large.pdf" {:encoding "none" :content "" :size 2000000 :sha "abc"}
                 "huge.pdf"  {:encoding "none" :content "" :size 50000000 :sha "def"}
                 "lfs.pdf"   {:encoding "base64" :content (b64 "version https://git-lfs.github.com/spec/v1\noid sha256:1") :size 50}
                 "large.md"  {:encoding "none" :content "" :size 2000000 :sha "ghi"}}
          id    #(str "github-file:o/n@main:" %)
          fails (fn [p re] (.then (remote/fetch (id p)) #(is false p) #(is (re-find re (ex-message %)) p)))]
      (set! util/exec (fn ([program args] (exec program args)) ; called by how many there are
                        ([_ [_ at] _]
                        (swap! asked conj at)
                        (if-let [p (second (re-find #"/contents/([^?]+)" at))]
                          (js/Promise.resolve (js/JSON.stringify (clj->js (assoc (said p) :type "file" :path p))))
                          ;; GitHub breaks it into lines
                          (js/Promise.resolve (str (str/replace (b64 large) #"(.{20})" "$1\n") "\n"))))))
      (-> (remote/fetch (id "small.pdf"))
          (.then (fn [found]
                   (is (true? (:pdf found)) "the bytes are kept apart")
                   (is (= "%PDF-1.4 x" (.toString (remote/pdf (id "small.pdf")))))
                   (is (= 1 (count @asked)))
                   (remote/fetch (id "large.pdf"))))
          (.then (fn [_]
                   (is (= large (.toString (remote/pdf (id "large.pdf")))))
                   (is (= "repos/o/n/git/blobs/abc" (last @asked)))
                   (reset! asked [])))
          (.then #(fails "huge.pdf" #"too large to show here"))
          (.then #(fails "lfs.pdf" #"Git LFS"))
          (.then #(fails "large.md" #"too large to show"))
          (.then #(is (= 3 (count @asked)) "what isn't shown isn't asked for"))
          (.catch #(is (nil? %)))
          (.finally (fn [] (set! util/exec exec) (done)))))))

(deftest folders-on-github-list-pdfs
  (is (= ["a.md" "b.pdf"]
         (map :label (get-in (@#'remote/file-of {:slug "o/n" :ref ""} (for [n ["a.md" "b.pdf" "c.png"]] {:type "file" :name n :path n})) [:about :files])))))
