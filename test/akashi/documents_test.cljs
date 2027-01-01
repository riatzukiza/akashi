(ns akashi.documents-test
  "The view of documents, against real temporary directories and a real git."
  (:require ["child_process" :as cp]
            ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.main.commands :as commands]
            [akashi.main.documents :as documents]
            [akashi.main.files :as files]
            [akashi.main.session :as session]
            [akashi.main.store :as store]
            [cljs.test :refer [async deftest is testing]]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(defn- workspace
  "A folder that was added, with these files in it."
  [texts]
  (let [dir (fs/realpathSync (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))) root (path/join dir "work")]
    (doseq [[p text] texts :let [p (path/join root p)]]
      (fs/mkdirSync (path/dirname p) #js {:recursive true})
      (fs/writeFileSync p text))
    (store/open! (path/join dir "events.edn"))
    (store/emit! :user [[:workspace/root-added {:path root}]])
    (reset! documents/library nil)
    {:dir dir :root root :id #(files/file-id (path/join root %))}))

(defn- finish [{:keys [dir]} done]
  (reset! documents/library nil)
  (fs/rmSync dir #js {:recursive true :force true})
  (done))

(deftest documents-know-their-neighbours
  (async done
    (let [{:keys [root id] :as w}
          (workspace {"a.md"            "# The *first*\n[b](sub/b.md#part) [[c]] [gone](gone.md) [[new one]] [w](https://www.example.org/x) [here](#there) ![p](p.png) [out](../../etc/x.md)"
                      "sub/b.md"        "[back](../a.md)"
                      "c.md"            "nothing"
                      "p.png"           "png"
                      ".gitignore"      "secret.md\nhidden/\n"
                      "secret.md"       "[a](a.md)"
                      "hidden/x.md"     "[a](a.md)"
                      "node_modules/m.md" "[a](a.md)"})
          page  #(documents/page @documents/library (id %))]
      (cp/execFileSync "git" #js ["init" "-q" root])
      (-> (documents/scan!)
          (.then (fn [changed]
                   (is (= #{"a.md" "c.md" "sub/b.md"} (into #{} (map #(path/relative root %)) changed)) "not what git ignores")
                   (let [{:keys [out in title state]} (page "a.md")
                         by (into {} (map (juxt :mention identity)) out)]
                     (is (= ["The first" :file] [title state]))
                     (is (= [(id "sub/b.md")] (map :id in)))
                     (is (= {:id (id "sub/b.md") :part "part" :state :file}
                            (select-keys (by [:url "sub/b.md#part"]) [:id :part :state])))
                     (is (= (id "c.md") (:id (by [:name "c"]))))
                     (is (= :missing (:state (by [:url "gone.md"]))))
                     (is (= [:missing (id "new one.md")] ((juxt :state :id) (by [:name "new one"]))))
                     (is (= [:remote :page "example.org"] ((juxt :state :kind :label) (by [:url "https://www.example.org/x"]))))
                     (is (= [:here "there"] ((juxt :state :part) (by [:url "#there"]))))
                     (is (= :file (:state (by [:url "p.png"]))))
                     (is (= :missing (:state (by [:url "../../etc/x.md"]))) "nothing is said about what is elsewhere"))
                   (is (= "data:image/png;base64,cG5n" (documents/picture (id "p.png"))))
                   (is (nil? (documents/picture (id "a.md"))))
                   (is (= [(id "a.md")] (map :id (:all (documents/found @documents/library "FIRST")))))
                   (is (= 3 (:total (documents/found @documents/library ""))))
                   (documents/scan!)))
          (.then (fn [changed]
                   (is (empty? changed) "read once")
                   (fs/writeFileSync (path/join root "gone.md") "")
                   (fs/unlinkSync (path/join root "sub/b.md"))
                   (documents/scan!)))
          (.then (fn [_]
                   (is (= [:missing :file] (for [url ["sub/b.md#part" "gone.md"]]
                                             (some #(when (= [:url url] (:mention %)) (:state %)) (:out (page "a.md"))))))
                   (is (empty? (:in (page "a.md"))))))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))

(deftest documents-stay-within-what-you-added
  (let [{:keys [dir root id] :as w} (workspace {"a.md" "x" "docs/README.md" "y" "plain/z.md" ""})
        create! #(documents/create! %)]
    (fs/writeFileSync (path/join dir "outside.md") "secret")
    (fs/symlinkSync (path/join dir "outside.md") (path/join root "link.md"))
    (fs/symlinkSync dir (path/join root "up"))
    (is (= (id "docs/README.md") (documents/landing (id "docs"))) "what introduces a folder")
    (is (= (id "plain") (documents/landing (id "plain"))))
    (is (= "a.md" (:resource/label (documents/resource (id "a.md")))))
    (doseq [other [(files/file-id (path/join dir "outside.md")) (id "link.md") (id "../outside.md") (id ".git/config") "repo:x" nil]]
      (is (nil? (documents/resource other)) (str other)))
    (is (= :outside (:state (documents/page nil (files/file-id (path/join dir "outside.md"))))))
    (testing "creating"
      (create! (id "new/deep/note.md"))
      (is (= "# note\n\n" (fs/readFileSync (path/join root "new/deep/note.md") "utf8")))
      (is (thrown? js/Error (create! (id "a.md"))) "never replaces")
      (is (= "x" (fs/readFileSync (path/join root "a.md") "utf8")))
      (doseq [bad [(id "x.sh") (id "../n.md") (id "up/n.md") (id "up/new/n.md") (id "node_modules/n.md")]]
        (is (thrown? js/Error (create! bad)) bad)))
    (finish w (fn []))))

(deftest pdfs
  (let [{:keys [dir root id] :as w} (workspace {"a.pdf" "%PDF-1" "b.md" "x"})]
    (fs/writeFileSync (path/join dir "c.pdf") "secret")
    (fs/symlinkSync (path/join dir "c.pdf") (path/join root "d.pdf"))
    (is (= "%PDF-1" (.toString (js/Buffer.from (documents/pdf (id "a.pdf")) "base64"))))
    (is (:pdf? (documents/page nil (id "a.pdf"))))
    (doseq [other [(id "b.md") (id "d.pdf") (files/file-id (path/join dir "c.pdf")) "web:https://example.org/a.pdf" nil]]
      (is (nil? (documents/pdf other)) (str other)))
    (finish w (fn []))))

(deftest pdfs-are-found
  (async done
    (let [{:keys [root id] :as w} (workspace {"a.md"          "[[paper.pdf]] [[paper]] [x](sub/Other%20one.PDF)"
                                              "far/paper.md"  "# Notes"
                                              "paper.pdf"     "%PDF-1"
                                              "sub/Other one.PDF" "%PDF-1"
                                              "node_modules/x.pdf" "%PDF-1"})
          names #(mapv :label (:all (documents/found @documents/library %)))]
      (-> (documents/scan!)
          (.then (fn [changed]
                   (is (= 2 (count changed)) "only text is read")
                   (is (= ["Other one.PDF"] (names "other one")))
                   (is (= #{"paper.pdf" "paper.md"} (set (names "paper"))))
                   (is (pos? (:modified (first (:all (documents/found @documents/library "other"))))))
                   (let [page #(documents/page @documents/library (id %))]
                     (is (= [(id "paper.pdf") (id "far/paper.md") (id "sub/Other one.PDF")] (map :id (:out (page "a.md"))))
                         "a note goes before a PDF of the same name")
                     (is (= ["a.md"] (map :label (:in (page "paper.pdf")))))
                     (is (number? (:modified (page "paper.pdf"))))
                     (is (= ["Other one.PDF"] (map :label (:out (page "sub"))))))
                   (fs/writeFileSync (path/join root "a.md") "[[paper.pdf]] changed")
                   (documents/look! (path/join root "a.md"))
                   (is (= 2 (count (names ".pdf"))) "a look at one file loses none")
                   (fs/unlinkSync (path/join root "paper.pdf"))
                   (documents/scan!)))
          (.then (fn [_]
                   (is (= ["paper.md"] (names "paper")))
                   (is (= :missing (:state (first (:out (documents/page @documents/library (id "a.md")))))))))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))

(deftest where-addresses-on-the-web-lead
  (is (= ["web:https://example.org/a.pdf" "issue:o/n#3" nil nil]
         (map documents/landing ["web:https://example.org/a.pdf#page=2" "web:https://github.com/o/n/issues/3" "web:http://localhost/" "web:nonsense"]))))

(deftest documents-are-edited-though-not-on-the-graph
  (async done
    (let [{:keys [root id] :as w} (workspace {"a.md" "old"})]
      (-> (commands/inspect (id "a.md"))
          (.then (fn [{:keys [text version]}]
                   (is (= "old" text))
                   (commands/execute! {} {:command/type :file/write :resource/id (id "a.md") :version version :text "new"})))
          (.then (fn [result]
                   (is (:ok result))
                   (is (= "new" (fs/readFileSync (path/join root "a.md") "utf8")))
                   (commands/execute! {} {:command/type :file/trash :resource/id (id "a.md")})))
          (.then #(is (:error %) "but what can't be undone is only for what is on the graph"))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))

(deftest documents-leave-a-trail
  (let [before @db/app-db
        trail  #(let [{:keys [trail at]} (:documents @db/app-db)] [(mapv :id trail) at])]
    (rf/reg-fx :resource/look-up (fn [_]))
    (reset! db/app-db session/initial-db)
    (doseq [id ["a" "b" "c"]] (rf/dispatch-sync [:document/landed nil id]))
    (is (= [["a" "b" "c"] 2] (trail)))
    (rf/dispatch-sync [:document/step -1])
    (is (= "b" (session/document @db/app-db)))
    (rf/dispatch-sync [:document/edit true])
    (rf/dispatch-sync [:document/landed "part" "b"])
    (is (= [["a" "b"] 1] (trail)) "a heading of the same one is no step")
    (is (= [true "part"] [(get-in @db/app-db [:documents :editing?]) (get-in @db/app-db [:documents :trail 1 :part])]))
    (rf/dispatch-sync [:document/step 5])
    (is (= 1 (second (trail))))
    (rf/dispatch-sync [:document/landed nil "d"])
    (is (= [["a" "b" "d"] 2] (trail)))
    (is (false? (get-in @db/app-db [:documents :editing?])))
    (reset! db/app-db before)))

(deftest documents-elsewhere-are-kept-apart
  (let [before @db/app-db asked (atom []) id "issue:o/n#7"]
    (rf/reg-fx :document/fetch (fn [{:keys [id]}] (swap! asked conj id)))
    (reset! db/app-db session/initial-db)
    (rf/dispatch-sync [:document/landed nil id])
    (rf/dispatch-sync [:document/read id])
    (rf/dispatch-sync [:document/fetched id {:text "x"}])
    (rf/dispatch-sync [:document/fetched "issue:o/n#8" {:text "late"}])
    (is (= {:id id :text "x"} (get-in @db/app-db [:documents :remote])) "not one you have left")
    (is (= [id] @asked))
    (is (nil? (get-in @db/app-db [:inspections id])))
    (reset! db/app-db before)))

(deftest your-files-are-found-from-github
  (async done
    (let [{:keys [id] :as w} (workspace {"a.md" "# A\n[i](https://github.com/O/n/issues/7) https://github.com/o/n [w](https://github.com/o/n/actions)"})]
      (-> (documents/scan!)
          (.then (fn [_]
                   (let [library @documents/library
                         out     (:out (documents/page library (id "a.md")))]
                     (is (= [[:remote "issue:o/n#7" "#7"] [:remote "github-file:o/n@:" "n"] [:web nil "github.com"]]
                            (map (juxt :state :id :label) out)))
                     (doseq [there ["issue:o/n#7" "pr:o/n#7" "github-file:o/n@:"]]
                       (is (= ["a.md"] (map :label (:in (documents/page library there)))) there))
                     (is (= ["issue:o/n#7" "issue:o/n#7" "github-file:o/n@:" nil nil]
                            (map #(:id (:address (documents/found library %)))
                                 ["https://github.com/o/n/issues/7" "O/n#7" "o/n" "docs/a.md" "words"]))))))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))

(deftest your-own-copy-comes-first
  (async done
    (let [{:keys [root id] :as w} (workspace {"notes/a.md"        "[r](https://github.com/O/n/blob/main/ROADMAP.md#now) [old](https://github.com/o/n/blob/abc123/ROADMAP.md) [none](https://github.com/o/n/blob/main/gone.md) [repo](https://github.com/o/n)"
                                              "far/n/ROADMAP.md"   "far"
                                              "notes/n/ROADMAP.md" "near"
                                              "notes/n/README.md"  "readme"})]
      (store/reconcile! :git (for [dir ["far/n" "notes/n"] :let [dir (path/join root dir)]]
                               (store/snapshot (str "repo:" dir) :repo "n" {:git/repo dir} [["hosted at" "github:o/n"]])))
      (-> (documents/scan!)
          (.then (fn [_]
                   (let [library @documents/library
                         page    #(documents/page library %)]
                     (is (= [[:file (id "notes/n/ROADMAP.md") "now"] [:remote "github-file:o/n@abc123:ROADMAP.md" nil]
                             [:remote "github-file:o/n@main:gone.md" nil] [:file (id "notes/n/README.md") nil]]
                            (map (juxt :state :id :part) (:out (page (id "notes/a.md"))))))
                     (is (= [(id "notes/a.md")] (map :id (:in (page (id "notes/n/ROADMAP.md"))))) "and knows who links to it")
                     (is (= "github-file:o/n@:ROADMAP.md" (:github (page (id "far/n/ROADMAP.md")))))
                     (is (nil? (:github (page (id "notes/a.md")))))
                     (is (= (id "far/n/ROADMAP.md") (:own (page "github-file:o/n@:ROADMAP.md")))))))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))

(deftest links-among-the-documents-around-one
  (async done
    (let [{:keys [id] :as w} (workspace {"a.md" "[b](b.md) [c](c.md) [i](https://github.com/o/n/issues/7) [gone](gone.md)"
                                         "b.md" "[c](c.md) [a](a.md) [far](far.md) https://github.com/o/n/pull/7"
                                         "c.md" "[gone](gone.md)"
                                         "d.md" "[a](a.md) [b](b.md)"
                                         "far.md" "[b](b.md)"})]
      (-> (documents/scan!)
          (.then (fn [_]
                   (let [library @documents/library
                         around  (documents/among library (documents/page library (id "a.md")))]
                     (is (= #{[(id "b.md") (id "c.md")] [(id "b.md") "issue:o/n#7"] [(id "c.md") (id "gone.md")] [(id "d.md") (id "b.md")]}
                            (set around)) "but not those of a.md, nor to what isn't around it")
                     (is (= (count around) (count (distinct around)))))))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))

(deftest what-documents-link-to-is-on-the-graph
  (async done
    (let [{:keys [root id] :as w}
          (workspace {"sub/a.md"  (str "[b](b.md) [gone](gone.md) [w](https://www.example.org/x/a%20b?q=1#c) [p](https://example.org/p.pdf) "
                                       "[key](https://example.org/s?X-Amz-Signature=abc) ![badge](https://img.shields.io/x) [l](http://localhost:3000/) "
                                       "[i](https://github.com/o/n/issues/7) [known](https://github.com/o/n/issues/8) [f](https://github.com/o/n/blob/main/R.md)")
                      "sub/b.md"  "text"
                      "watched.md" "[w](https://example.org/)"
                      "alone.md"  "nothing"
                      "n/R.md"    "own"})
          of (fn [id] (store/resource id))]
      (store/reconcile! :files [(store/snapshot (id "watched.md") :file "watched.md" {:file/path (path/join root "watched.md")} [["links to" "web:https://example.org/"]])])
      (store/reconcile! :github [(store/snapshot "pr:o/n#8" :pull-request "#8 it" {:github/node "x"} nil)])
      (store/reconcile! :git (cons (store/snapshot "repo:n" :repo "n" {:git/repo (path/join root "n")} [["hosted at" "github:o/n"]])
                                   (files/lineage (path/join root "sub/a.md"))))
      (-> (documents/scan!)
          (.then (fn [_]
                   (store/reconcile! :documents (documents/snapshots @documents/library))
                   (is (= #{["in" (id "sub")] ["links to" (id "sub/b.md")] ["links to" (id "sub/gone.md")]
                            ["links to" "web:https://www.example.org/x/a%20b?q=1"] ["links to" "web:https://example.org/p.pdf"]
                            ["links to" "issue:o/n#7"] ["links to" "pr:o/n#7"] ["links to" "issue:o/n#8"] ["links to" "pr:o/n#8"]
                            ["links to" "github-file:o/n@main:R.md"]}
                          (:edges (of (id "sub/a.md")))) "without the key, the badge and what is on this machine")
                   (is (= [:page "a b" #{["in" "site:example.org"]}]
                          ((juxt :resource/kind :resource/label :edges) (of "web:https://www.example.org/x/a%20b?q=1"))))
                   (is (= [:site "example.org"] ((juxt :resource/kind :resource/label) (of "site:example.org"))))
                   (is (= #{["in" "github:o/n"] ["copied to" (id "n/R.md")]} (:edges (of "github-file:o/n@main:R.md"))))
                   (is (= [:issue :github-repo] (map (comp :resource/kind of) ["issue:o/n#7" "github:o/n"])))
                   (is (= [nil nil] (map of ["pr:o/n#7" "issue:o/n#8"])) "one of each, as it was written or is known to be")
                   (is (= [:files :github :documents nil nil] (map (comp :source of) [(id "watched.md") "pr:o/n#8" (id "sub/a.md") (id "sub/gone.md") (id "alone.md")])))
                   (let [n (count (store/events))]
                     (dotimes [_ 3]
                       (store/reconcile! :git (cons (store/snapshot "repo:n" :repo "n" {:git/repo (path/join root "n")} [["hosted at" "github:o/n"]])
                                                    (files/lineage (path/join root "sub/a.md"))))
                       (store/reconcile! :documents (documents/snapshots @documents/library)))
                     (is (= n (count (store/events))) "nobody takes it from another again and again"))
                   ;; the watcher finds one after all
                   (store/update! :files [(store/snapshot (id "sub/b.md") :file "b.md" {:file/path (path/join root "sub/b.md")} nil)] nil)
                   (store/reconcile! :documents (documents/snapshots @documents/library))
                   (is (= :files (:source (of (id "sub/b.md")))))
                   (fs/rmSync (path/join root "sub/a.md"))
                   (documents/scan!)))
          (.then (fn [_]
                   (store/reconcile! :documents (documents/snapshots @documents/library))
                   (is (= [nil nil :site] (map (comp :resource/kind of) [(id "sub/a.md") "issue:o/n#7" "site:example.org"])))))
          (.catch #(is (nil? %)))
          (.finally #(finish w done))))))
