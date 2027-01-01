(ns akashi.discord-test
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [akashi.event :as event]
            [akashi.main.discord :as discord]
            [akashi.main.messages :as messages]
            [akashi.main.store :as store]
            [akashi.main.views :as views]
            [akashi.projection :as projection]
            [cljs.test :refer [async deftest is testing]]
            [clojure.string :as str]))

(def ^:private sha (str/join (repeat 40 "a")))
(defn- id-at "An id as Discord makes them, `n` minutes after some moment." [n] (str (+ 1000000000000000 (* n 60000 4194304))))

(defn- said [n & {:as more}]
  (merge {:id (id-at n) :type 0 :content (str "message " n) :timestamp "2026-01-01T00:00:00.000Z" :embeds [] :attachments [] :mentions []
          :author {:id "7" :username "ann"}}
         more))

(defn- fake
  "Discord with `channels`, an atom of {id [message ...]} in order, of which `shut` are closed to the bot."
  [channels asked shut]
  (fn [_ p]
    (let [[_ id query] (re-find #"^/channels/(\w+)/messages\?(.*)$" p)
          params (js/URLSearchParams. (or query ""))
          before (.get params "before") after (.get params "after")
          newer? (fn [a b] (pos? (compare (messages/pad a) (messages/pad b))))]
      (swap! asked conj p)
      (js/Promise.resolve
       (cond
         (shut id) {:refused 403}
         id        (let [all (cond->> (@channels id)
                               before (filter #(newer? before (:id %)))
                               after  (filter #(newer? (:id %) after)))]
                     {:found (vec (reverse (if after (take 100 all) (take-last 100 all))))})
         :else     {:found {:threads [] :has_more false}})))))

(defn- in-tmp [f]
  (let [dir (fs/mkdtempSync (path/join (os/tmpdir) "akashi-test-"))]
    (store/open! (path/join dir "journal"))
    (messages/close!)
    (messages/open! (path/join dir "discord" "messages.db"))
    (.finally (.then (js/Promise.resolve) #(f dir))
              #(do (messages/close!) (do (store/close!) (fs/rmSync dir #js {:recursive true :force true}))))))

(defn- list! [channels]
  (messages/keep-guild! {:id "1" :name "Home"})
  (messages/keep-channels! (for [[id all] @channels] {:id id :guild "1" :name (str "c" id) :type 0 :last (:id (last all))})))

(deftest links-lead-to-what-is-on-the-graph
  (is (= ["issue:a/b#1" "pr:a/b#1"] (discord/refs-of "https://github.com/A/b/issues/1")))
  (is (= ["pr:a/b#2"] (discord/refs-of "https://github.com/a/b/pull/2#issuecomment-9")))
  (is (= [(str "commit:a/b#" sha)] (discord/refs-of (str "https://github.com/a/b/commit/" sha))))
  (is (= ["web:https://github.com/a/b/actions/runs/5" "github:a/b"] (discord/refs-of "https://github.com/a/b/actions/runs/5")))
  (is (= ["discord:message:33"] (discord/refs-of "https://discord.com/channels/11/22/33")))
  (testing "what lets in whoever has it stays out of the log"
    (is (every? (comp empty? discord/refs-of)
                ["https://discord.com/api/webhooks/1/secret" "https://discord.gg/abc" "https://cdn.discordapp.com/attachments/1/2/a.txt?ex=1"
                 "https://hooks.slack.com/services/x" "https://example.com/?token=x"]))))

(deftest messages-are-read
  (let [m (discord/parse (said 1
                               :content "<@9> see (https://github.com/a/b/pull/2), and c/d#4. In <#22> <:ok:1>"
                               :mentions [{:id "9" :username "bob" :global_name "Bob"}]
                               :attachments [{:id "5" :filename "x.pdf" :size 10 :content_type "application/pdf"}]
                               :embeds [{:type "rich" :title "New issue" :url "https://github.com/e/f/issues/3"}])
                         {"22" "dev"})]
    (is (= "@Bob see (https://github.com/a/b/pull/2), and c/d#4. In #dev :ok:\nNew issue" (:text m)))
    (is (= [["pr:a/b#2"] ["issue:e/f#3" "pr:e/f#3"] ["issue:c/d#4" "pr:c/d#4"]] (map :ids (:links m))))
    (is (:github? m))
    (is (= [{:id "5" :name "x.pdf" :size 10 :type "application/pdf"}] (:files m)))))

(deftest the-whole-history-is-read-once
  (async done
    (let [channels (atom {"21" (mapv said (range 1 251)) "22" [] "23" [(said 5)]})
          asked    (atom [])
          ask      (fake channels asked #{"23"})
          texts    #(set (map :text (:all (messages/found {:channel "21" :limit 500}))))]
      (-> (in-tmp
           (fn [dir]
             (list! channels)
             (-> (discord/read-on! ask 5000)
                 (.then (fn [left?]
                          (is (false? left?))
                          (is (= (set (map :content (@channels "21"))) (texts)))
                          (is (= 1 (count (filter #(str/includes? % "/channels/23/messages") @asked))) "one that is closed is left alone")
                          (is (= {:messages 250 :channels 2 :done 2 :refused 1 :read 1}
                                 (select-keys (:totals (messages/overview)) [:messages :channels :done :refused :read])))
                          ;; stops, and meanwhile more is said than fits a page
                          (messages/close!)
                          (messages/open! (path/join dir "discord" "messages.db"))
                          (swap! channels update "21" into (map said (range 251 400)))
                          (list! channels)
                          (reset! asked [])
                          (discord/read-on! ask 5000)))
                 (.then (fn [_]
                          (is (= 399 (count (texts))))
                          (is (every? #(str/includes? % "after=") @asked) "only what is new is asked for")
                          (is (= 399 (:messages (:totals (messages/overview)))))
                          (is (= ["message 300"] (map :text (:all (messages/found {:text "mess 300"})))))
                          (let [{:keys [all later?]} (messages/found {:channel "21" :around (id-at 200) :limit 20})]
                            (is (some #(= (id-at 200) (:id %)) all))
                            (is later?))
                          (is (= [] (:all (messages/found {:text "\" ) OR *"}))) "nothing typed breaks the query")))
                 )))
          (.catch #(is (nil? %)))
          (.then done)))))

(deftest what-carries-something-is-on-the-graph
  (async done
    (let [channels (atom {"21" [(said 1)
                                (said 2 :content "secret plan https://github.com/a/b/issues/1 https://example.com/page")
                                (said 3 :attachments [{:id "5" :filename "x.pdf" :size 10}])]})]
      (-> (in-tmp
           (fn [_]
             (list! channels)
             (-> (discord/read-on! (fake channels (atom []) #{}) 5000)
                 (.then (fn []
                          (discord/record!)
                          (run! event/check (store/events))
                          (let [db     (projection/graph (store/events))
                                msg    (str "discord:message:" (id-at 2))
                                before (count (store/events))]
                            (is (nil? (store/resource (str "discord:message:" (id-at 1)))) "one that is only text is not")
                            (is (= #{["in" "discord:channel:21"] ["written by" "discord:member:7"] ["mentions" "issue:a/b#1"]
                                     ["mentions" "pr:a/b#1"] ["mentions" "web:https://example.com/page"]}
                                   (:edges (store/resource msg))))
                            (is (= :issue (:resource/kind (store/resource "issue:a/b#1"))))
                            (is (nil? (store/resource "pr:a/b#1")))
                            (is (= "x.pdf" (:resource/label (store/resource (str "discord:file:" (id-at 3) ":5")))))
                            (is (not (str/includes? (pr-str (store/events)) "secret plan")) "what people wrote is not in the log")
                            (is (contains? (views/discord-within db ["discord:server:1"]) "github:a/b"))
                            (discord/record!)
                            (is (= before (count (store/events))) "the same again is no news")
                            ;; GitHub knows that it is a pull request
                            (store/update! :github [(store/snapshot "pr:a/b#1" :pull-request "#1 x" {} nil)] nil)
                            (discord/mend! {})
                            (is (nil? (store/resource "issue:a/b#1")))
                            (is (= :github (:source (store/resource "pr:a/b#1"))))))))))
          (.catch #(is (nil? %)))
          (.then done)))))

(deftest discord-says-how-fast
  (async done
    (let [waits   (atom [])
          answer  (fn [status headers body] #js {:status status :headers (js/Map. (clj->js headers)) :json #(js/Promise.resolve (clj->js body))})
          answers (atom [(answer 200 [["x-ratelimit-remaining" "0"] ["x-ratelimit-reset-after" "2"]] {:n 1})
                         (answer 429 [] {:retry_after 3 :global true})
                         (answer 200 [] {:n 2})
                         (answer 403 [] {})
                         (answer 401 [] {})])
          ask     (discord/client "t" {:fetch (fn [_ _] (let [a (first @answers)] (swap! answers rest) (js/Promise.resolve a)))
                                       :wait  (fn [ms] (swap! waits conj (js/Math.round (/ (max 0 ms) 1000))) (js/Promise.resolve))})]
      (-> (ask :a "/x")
          (.then #(is (= {:found {:n 1}} %)))
          (.then #(ask :a "/x"))
          (.then (fn [found]
                   (is (= {:found {:n 2}} found))
                   (is (= [0 2 0 3] @waits) "a used up limit, then one for everything")))
          (.then #(ask :b "/x"))
          (.then #(is (= {:refused 403} %)))
          (.then #(ask :b "/x"))
          (.then #(is false "a token that isn't accepted has to stop everything")
                 #(is (:rejected? (ex-data %))))
          (.then done)))))

(deftest asks-the-web-by-itself
  (async done
    (let [before js/globalThis.fetch asked (atom nil)]
      (set! js/globalThis.fetch (fn [url ^js options]
                                  (reset! asked [url (unchecked-get (.-headers options) "Authorization")])
                                  (js/Promise.resolve #js {:status 200 :headers (js/Map.) :json #(js/Promise.resolve #js {:n 1})})))
      (-> (js/Promise.resolve)
          (.then #((discord/client "t") :a "/x"))
          (.then #(is (= {:found {:n 1}} %)) #(is (nil? %)))
          (.then (fn []
                   (is (= ["https://discord.com/api/v10/x" "Bot t"] @asked))
                   (set! js/globalThis.fetch before)
                   (done)))))))
