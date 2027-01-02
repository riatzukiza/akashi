(ns akashi.api-test
  (:require ["fs" :as fs]
            ["http" :as http]
            ["os" :as os]
            ["path" :as path]
            [akashi.graphs :as graphs]
            [akashi.log :as log]
            [akashi.main.api :as api]
            [akashi.main.index :as index]
            [akashi.main.store :as store]
            [akashi.projection :as projection]
            [cljs.test :refer [async deftest is testing]]
            [re-frame.core :as rf]
            [re-frame.db :as db]))

(def ^:private now 1000000000000)

(defn- seen [id kind attrs & edges]
  {:event/at now :event/type :resource/observed :event/source :files
   :event/data {:resource/id id :resource/kind kind :resource/label id :attrs attrs :edges (set edges)}})

(def ^:private events
  (vec (map-indexed
        (fn [i e] (assoc e :event/seq (inc i)))
        (concat
         [(seen "dir" :directory {})
          (seen "a.clj" :file {:file/size 10 :file/modified now} ["in" "dir"])
          (seen "b.clj" :file {:file/size 9000 :file/modified 0} ["in" "dir"])
          (seen "someone" :person {})
          (seen "issue" :issue {} ["written by" "someone"])
          (seen "pr" :pull-request {} ["written by" "someone"] ["changes" "a.clj"])
          (seen "box" :container {:docker/id "1" :docker/status "restarting" :docker/exit-code 1})
          {:event/at now :event/source :user :event/type :knowledge/tagged :event/data {:resource/id "b.clj" :tag "Keep"}}
          {:event/at now :event/source :user :event/type :command/succeeded
           :event/data {:command {:command/type :file/edit :resource/id "a.clj" :text "a secret"}}}]
         (for [i (range 600)] (seen (str "file " i) :file {} ["in" "many"]))))))

(def ^:private about
  (let [db (projection/replay projection/empty-db events)]
    {:db db :index (index/build db) :log (log/in-memory events) :position (count events) :now now
     :home "/home" :complete? true :live? true :sources {:git {:state :ok} [:root "x"] {:state :ok}}}))

(defn- ask [query & [variables more]]
  (js->clj (js/JSON.parse (js/JSON.stringify (api/answer (merge about more) query (clj->js variables)))) :keywordize-keys true))

(defn- data [query & [variables]]
  (let [{:keys [data errors]} (ask query variables)] (is (nil? errors)) data))

(defn- complaint [query & [variables]] (get-in (ask query variables) [:errors 0 :message]))

(deftest things-and-their-links
  (is (= {:kind "file" :label "a.clj" :tags [] :attributes [{:name "file/size" :value 10}]
          :links {:total 2 :nodes [{:relation "in" :direction "out" :origin "observed" :resource {:id "dir"}}
                                   {:relation "changes" :direction "in" :origin "observed" :resource {:id "pr"}}]}}
         (:resource (data "{resource(id: \"a.clj\") {kind label tags attributes(names: [\"file/size\"]) {name value}
                            links {total nodes {relation direction origin resource {id}}}}}"))))
  (is (= ["pr"] (map #(get-in % [:resource :id])
                     (get-in (data "{resource(id: \"a.clj\") {links(kinds: [\"pull-request\"]) {nodes {resource {id}}}}}")
                             [:resource :links :nodes]))))
  (is (nil? (:resource (data "{resource(id: \"never seen\") {id}}"))))
  (testing "what was only pointed to"
    (is (= {:kind nil :relations [{:relation "in" :direction "in" :count 600}]}
           (:resource (data "{resource(id: \"many\") {kind relations {relation direction count}}}"))))))

(deftest searching
  (is (= {:total 2 :nodes [{:id "a.clj"} {:id "b.clj"}]} (:search (data "{search(text: \".CLJ\", first: 2) {total nodes {id}}}"))
         ) "see below")
  (is (= ["b.clj"] (map :id (get-in (data "{search(text: \"keep\") {nodes {id}}}") [:search :nodes])))))

(deftest asking-with-rules
  (is (= {:totalNodes 1 :nodes [{:id "b.clj"}]}
         (:find (data "query($q: String!) {find(where: $q) {totalNodes nodes {id}}}" {:q "[?node :file/size ?s] [(> ?s 100)]"}))))
  (is (= {:totalEdges 1 :edges [{:from {:id "pr"} :to {:id "a.clj"}}]}
         (:find (data "query($q: String!) {find(where: $q) {totalEdges edges {from {id} to {id}}}}" {:q "(link ?edge ?a \"changes\" ?b)"}))))
  (is (= ["a.clj" "b.clj"]
         (map :id (get-in (data "{find(where: \"(inside ?node ?selected)\", selected: \"dir\") {nodes {id}}}") [:find :nodes]))))
  (testing "mistakes are explained"
    (is (re-find #"\?node" (complaint "{find(where: \"[?x :file/size]\") {totalNodes}}")))
    (is (re-find #"selected" (complaint "{find(where: \"(near ?selected ?node)\") {totalNodes}}")))
    (is (re-find #"has the id" (complaint "{find(where: \"(near ?selected ?node)\", selected: \"no\") {totalNodes}}")))))

(deftest problems
  (is (= [{:cause "Keeps crashing (exit 1)" :failing 1 :total 1 :resources [{:id "box" :problem {:severity "failing"}}]}]
         (:problems (data "{problems {cause failing total resources {id problem {severity}}}}"))))
  (is (= [] (:problems (data "{problems(severity: stopped) {cause}}")))))

(deftest paths
  (is (= [nil "changes" "in"] (map :relation (:path (data "{path(from: \"pr\", to: \"dir\") {relation resource {id}}}")))))
  (is (= ["out" "out"] (keep :direction (:path (data "{path(from: \"pr\", to: \"dir\") {direction}}")))))
  (testing "not by way of what everything is linked to"
    (is (nil? (:path (data "{path(from: \"pr\", to: \"issue\") {relation}}"))))
    (is (= 3 (count (:path (data "{path(from: \"pr\", to: \"issue\", throughHubs: true) {relation}}")))))
    (is (= 2 (count (:path (data "{path(from: \"pr\", to: \"someone\") {relation}}"))))))
  (is (nil? (:path (data "{path(from: \"pr\", to: \"b.clj\", most: 2) {relation}}")))))

(deftest reaching
  (let [reach (fn [args] (:reach (data (str "{reach(" args ") {total nodes {distance resource {id}}}}"))))
        ids   (fn [args] (map #(get-in % [:resource :id]) (:nodes (reach args))))]
    (is (= {:total 2 :nodes [{:distance 1 :resource {:id "a.clj"}} {:distance 1 :resource {:id "b.clj"}}]}
           (reach "from: \"dir\"")))
    (is (= #{"a.clj" "b.clj" "pr"} (set (ids "from: \"dir\", most: 2"))))
    (is (= ["pr"] (ids "from: \"dir\", most: 2, kinds: [\"pull-request\"]")))
    (is (= [] (ids "from: \"dir\", direction: out")))
    (is (= #{"a.clj" "dir"} (set (ids "from: \"pr\", relations: [\"changes\", \"in\"], direction: out, most: 5"))))
    (testing "not on from what everything is linked to"
      (is (= #{"someone"} (set (ids "from: \"issue\", most: 3"))))
      (is (= #{"someone" "pr" "a.clj"} (set (ids "from: \"issue\", most: 3, throughHubs: true")))))
    (is (re-find #"has the id" (complaint "{reach(from: \"no\") {total}}")))))

(deftest what-happened
  (is (= [{:seq 9 :type "command/succeeded" :source "user" :about "a.clj" :command "file/edit"} {:seq 2 :type "resource/observed" :source "files" :about "a.clj" :command nil}]
         (:events (data "{events(about: \"a.clj\") {seq type source about command}}"))))
  (is (= [3 2] (map :seq (:events (data "{events(before: 4, first: 2) {seq}}")))))
  (testing "not what was written"
    (is (not (re-find #"a secret" (js/JSON.stringify (api/answer about "{events(about: \"a.clj\") {seq at type source about command}}" nil)))))))

(deftest status-and-vocabulary
  (is (= {:home "/home" :event 609 :complete true :live true :sources [{:name "git" :state "ok"}]}
         (:status (data "{status {home event complete live sources {name state}}}"))))
  (is (= {:progress {:what "Making your graph" :done 5 :total 9}}
         (get-in (ask "{status {progress {what done total}}}" nil {:growing {:what "Making your graph" :done 5 :of 9}}) [:data :status])))
  (let [{:keys [kinds rules attributes examples]}
        (:vocabulary (data "{vocabulary {kinds {name count attributes relations {relation direction}} rules attributes {name example kinds} examples {where}}}"))]
    (is (= ["file" 602] ((juxt :name :count) (first kinds))))
    (is (= {:name "pull-request" :count 1 :attributes []
            :relations [{:relation "changes" :direction "out"} {:relation "written by" :direction "out"}]}
           (some #(when (= "pull-request" (:name %)) %) kinds)))
    (is (= {:name "docker/exit-code" :example "1" :kinds ["container"]} (some #(when (= "docker/exit-code" (:name %)) %) attributes)))
    (is (some #{"(close ?a ?b)"} rules))
    (is (= (count graphs/examples) (count examples)))))

(deftest limits
  (is (re-find #"up to 500" (complaint "{resource(id: \"many\") {links(first: 501) {nodes {relation}}}}")))
  (is (re-find #"more than 5000"
               (complaint "{resource(id: \"many\") {links(first: 100) {nodes {resource {links {nodes {resource {links(first: 100) {nodes {relation}}}}}}}}}}")))
  (is (some? (complaint "mutation {forget}")) "only to read")
  (testing "what goes on for too long is stopped"
    (is (re-find #"too long" (complaint "query($q: String!) {find(where: $q) {totalNodes}}"
                                        {:q "[?node :resource/id] [?b :resource/id] [?c :resource/id] [(< ?node ?b ?c)]"})))))

(deftest hubs-are-those-of-the-rule
  (let [rule (some #(when (= 'plain (ffirst %)) %) graphs/vocabulary)]
    (is (= graphs/hubs (some #(when (and (set? %) (every? keyword? %)) %) (tree-seq coll? seq rule))))))

(defn- request [file method url body]
  (js/Promise.
   (fn [resolve reject]
     (doto (http/request #js {:socketPath file :method method :path url}
                         (fn [^js res]
                           (let [text (volatile! "")]
                             (.on res "data" #(vswap! text str %))
                             (.on res "end" #(resolve [(.-statusCode res) @text])))))
       (.on "error" reject)
       (.end body)))))

(deftest the-socket
  (async done
    (let [home (fs/mkdtempSync (path/join (os/tmpdir) "akashi-api-"))
          file (api/socket home)]
      (fs/writeFileSync file "left from before")
      (-> (api/start! home)
          (.then (fn []
                   (is (= 0600 (bit-and 0777 (.-mode (fs/statSync file)))) "nobody else may open it")
                   (js/Promise.all #js [(request file "GET" "/schema" nil)
                                        (request file "POST" "/graphql" "{}")
                                        (request file "POST" "/graphql" (str "{\"query\":\"" (apply str (repeat 100001 "a")) "\"}"))
                                        (request file "GET" "/graphql" nil)])))
          (.then (fn [[[code text] [bare] [long] [unknown]]]
                   (is (= [200 api/sdl] [code text]))
                   (is (= [400 413 404] [bare long unknown]))
                   (let [told (atom [])]
                     (api/listen-to-hooks! #(swap! told conj [%1 %2 %3]))
                     (-> (js/Promise.all (into-array (for [body ["{\"session\":\"a-1\",\"event\":\"Stop\"}" "{\"session\":\"../a\",\"event\":\"Stop\"}"
                                                                 "{\"session\":\"a\",\"event\":{}}" "junk"
                                                                 "{\"program\":\"opencode\",\"session\":\"ses_1\",\"event\":\"form.created\"}" "{\"program\":\"x\",\"session\":\"a\",\"event\":\"b\"}"]]
                                                       (request file "POST" "/hook" body))))
                         (.then (fn [answers]
                                  (is (= [200 400 400 400 200 400] (map first answers)))
                                  (is (= #{["claude" "a-1" "Stop"] ["opencode" "ses_1" "form.created"]} (set @told)))
                                  (api/listen-to-hooks! nil)))))))
          (.then (fn [] (api/stop!)))
          (.catch #(is (nil? %)))
          (.then (fn [] (fs/rmSync home #js {:recursive true}) (done)))))))

(deftest a-walkthrough-over-the-socket
  (async done
    (let [home   (fs/mkdtempSync (path/join (os/tmpdir) "akashi-walk-"))
          file   (api/socket home)
          before @db/app-db
          post   (fn [body] (.then (request file "POST" "/walk" (js/JSON.stringify (clj->js body)))
                                   (fn [[code text]] [code (js->clj (js/JSON.parse text) :keywordize-keys true)])))
          ;; what `body` gets, when `f` is done while it waits
          while! (fn [body f]
                   (let [answer (post body)]
                     (.then (js/Promise. (fn [resolve] (js/setTimeout #(resolve (f)) 60))) (fn [] answer))))
          walk   (atom nil)]
      (doseq [k [:walk/open :window/close :desktop/gather]] (rf/reg-fx k (fn [_])))
      (store/open! (path/join home "journal"))
      (reset! db/app-db {:log {:latest 0}})
      (-> (api/start! home)
          (.then #(js/Promise.all (into-array (map post [{:say ""} {:say "a" :views [{:file "/nowhere"}]} {:say "a" :views [{:id "pr:o/n#1"}]} {:walk "x"}]))))
          (.then (fn [found]
                   (is (= [400 400 400 410] (map first found)))
                   (is (re-find #"none of the folders" (get-in (second found) [1 :errors 0 :message])))
                   (post {:say "Look" :wait false})))
          (.then (fn [[code found]]
                   (is (= 200 code))
                   (reset! walk (:walk found))
                   (post {:say "Mine"})))
          (.then (fn [[code]]
                   (is (= 409 code) "one at a time")
                   (while! {:walk @walk :say "And this"}
                           #(do (is (true? (get-in @db/app-db [:walk :listens?])))
                                (rf/dispatch [:walk/answer "Fine"])))))
          (.then (fn [found]
                   (is (= [200 {:walk @walk :ended false :answers [{:step 2 :text "Fine"}]}] found))
                   (is (not (get-in @db/app-db [:walk :listens?])))
                   (rf/dispatch-sync [:walk/answer "One more thing"])
                   (post {:walk @walk})))
          (.then (fn [[_ {:keys [answers]}]]
                   (is (= ["One more thing"] (map :text answers)) "also what you said while nobody waited")
                   (while! {:walk @walk} #(rf/dispatch [:walk/end]))))
          (.then (fn [[_ found]]
                   (is (= {:walk @walk :ended true :answers []} found))
                   (post {:walk @walk :say "Still there?"})))
          (.then (fn [[code]] (is (= 410 code))))
          (.catch #(is (nil? %)))
          (.then (fn []
                   (api/stop!)
                   (store/close!)
                   (reset! db/app-db before)
                   (fs/rmSync home #js {:recursive true})
                   (done)))))))
