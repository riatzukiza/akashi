(ns akashi.main.remote
  "Documents that are elsewhere: issues, pull requests and files on GitHub, through gh, and web
  pages, see web.cljs. Fetched when you go to one, only read, kept for as long as Akashi runs
  and never recorded.
  Issues and pull requests go by the id they have on the graph. A file is
  github-file:owner/name@ref:path, where no ref is the default branch and no path the README.
  A page is web:address."
  (:require ["path" :as path]
            [akashi.main.address :as address]
            [akashi.main.github :as github]
            [akashi.main.markdown :as markdown]
            [akashi.main.review :as review]
            [akashi.main.store :as store]
            [akashi.main.web :as web]
            [akashi.markdown :as reading]
            [clojure.string :as str]
            [reagent.core :as r]))

(defonce ^{:doc "{id {:title :url :status :kind :mentions :to :files}} of those that were fetched."}
  known (r/atom {}))

;; --- addresses, see address.cljs ---------------------------------------------

(def file-id address/file-id)
(def parse address/parse)
(def address address/address)
(def url address/url)
(def same address/same)
(def ^:private picture? address/picture?)
(def ^:private decoded address/decoded)
(def ^:private encoded address/encoded)

(defn- destination
  "Like markdown/destination, for an address in the file `p` of a repository, or a page."
  [{:keys [slug ref] p :path base :url} written]
  (cond
    (re-find #"(?i)^https?:" written)                         (merge {:web written} (address written))
    (re-find #"(?i)^([a-z][a-z0-9+.-]*:|//|www\.)" written)  nil
    (and base (not (str/starts-with? written "#")))           (when-let [to (try (.-href (js/URL. written base)) (catch :default _ nil))]
                                                                (merge {:web to} (address to)))
    (str/starts-with? written "#")                            {:here? true :part (decoded (subs written 1))}
    :else
    (let [[to part] (str/split written #"#" 2)
          to        (decoded (first (str/split to #"\?")))
          to        (path/posix.normalize (if (str/starts-with? to "/") (subs to 1) (path/posix.join (path/posix.dirname (or p "")) to)))
          to        (str/replace to #"^\.(/|$)|/+$" "")
          id        (file-id slug ref to)]
      (when-not (str/starts-with? to "..")
        (if (picture? to) {:web (url id)} (cond-> {:web (url id) :id id} part (assoc :part (decoded part))))))))

;; --- fetching ----------------------------------------------------------------

(defn- plainly
  "Says what a refusal means."
  [e]
  (throw (if (re-find #"HTTP (404|410|451)|Could not resolve" (ex-message e))
           (js/Error. "GitHub has nothing here, or doesn't let your account see it.")
           e)))

(defn- find-out
  "Resolves to {:kind :node :title :url :status} of an issue or pull request, whichever it is."
  [{:keys [slug number]}]
  (let [[owner name] (str/split slug #"/")
        fields       "id title url state"]
    (.then (github/graphql (str "query($owner:String!,$name:String!){repository(owner:$owner,name:$name){"
                                "issueOrPullRequest(number:" number "){__typename ... on Issue{" fields "} ... on PullRequest{" fields " isDraft}}}}")
                           {:owner owner :name name})
           (fn [found]
             (let [{:keys [__typename id title url state isDraft]} (get-in found [:repository :issueOrPullRequest])]
               (when-not id (throw (js/Error. "HTTP 404")))
               {:kind   (if (= "PullRequest" __typename) :pull-request :issue)
                :node   id :title title :url url
                :status (if isDraft "draft" (str/lower-case state))})))))

(defn- talk [{:keys [slug number] :as about}]
  (.then (find-out about)
         (fn [{:keys [kind node] :as found}]
           (.then (review/inspect {:resource/kind kind :attrs {:github/repo slug :github/number number :github/node node}})
                  #(assoc % :about (-> found (dissoc :node) (assoc :number number)))))))

(defn- file-of
  "What the contents of a repository are, as GitHub's API tells it."
  [{:keys [slug ref] :as asked} found]
  (if (sequential? found)
    {:text "" :read-only "a folder on GitHub"
     :about {:kind  :folder
             :files (vec (for [{:keys [type name] p :path} (sort-by (juxt :type :name) found)
                               :when (and (#{"dir" "file"} type) (not (picture? name)))]
                           {:id (file-id slug ref p) :label name :folder? (= "dir" type)}))}}
    (let [{:keys [content encoding type] p :path} found
          bytes (when (and (= "file" type) (= "base64" encoding)) (js/Buffer.from content "base64"))]
      (cond
        (nil? bytes)          (throw (js/Error. "This is too large to show, or not a file."))
        (str/starts-with? (.toString (.subarray bytes 0 5) "latin1") "%PDF-") {:pdf bytes :about {:kind :file :path p}}
        (and (address/pdf? p) (str/starts-with? (.toString (.subarray bytes 0 30) "latin1") "version https://git-lfs"))
        (throw (js/Error. "This PDF is kept apart from the repository, in Git LFS. Your browser can open it."))
        (.includes bytes 0)   {:text "(binary file)" :read-only "binary"}
        :else                 {:text      (str/replace (.toString bytes "utf8") "\r\n" "\n")
                               :read-only "as it is on GitHub"
                               :about     {:kind :file :path p :markdown? (or (= "" (:path asked)) (markdown/markdown? p))}}))))

(defn- with-content
  "GitHub leaves out the contents of a file over 1 MB. Those of a PDF are asked for once more."
  [{:keys [slug]} {:keys [type encoding size sha] p :path :as found}]
  (cond
    (not (and (= "file" type) (address/pdf? p) (= "none" encoding))) (js/Promise.resolve found)
    (< web/most-pdf size) (js/Promise.reject (js/Error. "This PDF is too large to show here. Your browser can open it."))
    :else (.then (github/gh-large "api" (str "repos/" slug "/git/blobs/" sha) "--jq" ".content")
                 #(assoc found :encoding "base64" :content %))))

(defn- file [{:keys [slug ref] p :path :as asked}]
  (let [at   (str "repos/" slug)
        from (when (seq ref) (str "?ref=" (js/encodeURIComponent ref)))]
    (-> (github/gh "api" (if (and (= "" p) (= "" ref)) (str at "/readme") (str at "/contents/" (encoded p) from)))
        (.then #(with-content asked (github/parse %)))
        (.then #(file-of asked %)))))

(def ^:private fresh-ms "Going back to one within this time doesn't ask again." 120000)
(def ^:private most "Of what is kept, the last." 100)
(defonce ^:private answers (atom {})) ; {id {:at :found}}
(defonce ^:private pdfs (atom []))    ; [id bytes] of the last few, which are large

(defn pdf "The bytes of one that was fetched, while they are kept." [id]
  (some (fn [[of bytes]] (when (= of id) bytes)) @pdfs))

(defn- keep-pdf!
  "Puts the bytes aside, as what was found goes to windows each time any of it changes."
  [id {bytes :pdf :as found}]
  (if bytes
    (do (swap! pdfs #(vec (take-last 3 (conj (vec (remove (comp #{id} first) %)) [id bytes]))))
        (assoc found :pdf true))
    found))

(defn- unescaped [s] (-> s (str/replace "&quot;" "\"") (str/replace "&#39;" "'") (str/replace "&lt;" "<") (str/replace "&gt;" ">") (str/replace "&amp;" "&")))

(defn- addresses
  "What the HTML that GitHub made of someone's words links to, as it is written there. Not the
  people, nor where GitHub keeps pictures."
  [html]
  (into []
        (comp (map (comp unescaped second))
              (remove #(re-find #"(?i)^(#|mailto:)|^(https?://github\.com)?/[\w-]+/?$|githubusercontent\.com|github\.com/user-attachments" %)))
        (re-seq #"<a\s[^>]*?href=\"([^\"]*)\"" (or html ""))))

(defn learn
  "What there is to say about a document once this was `found`, without its text."
  [id {:keys [text look about]}]
  (let [asked (parse id)]
    (if look
      (let [bodies   (cons (:page look) (map :body (concat (:talk look) (mapcat :comments (:threads look)))))
            mentions (into [] (comp (mapcat addresses) (distinct) (map #(vector :url %))) bodies)]
        (assoc about :mentions mentions
               :to (into {} (for [[_ written] mentions
                                  :let [whole (if (str/starts-with? written "/") (str "https://github.com" written) written)]
                                  :when (re-find #"(?i)^https?:" whole)]
                              [written (merge {:web whole} (address whole))]))))
      (let [{:keys [title mentions]} (when (:markdown? about) (reading/about text))
            asked (merge asked (select-keys about [:path]))]
        (assoc about :title title :url (url id)
               :mentions (filterv #(= :url (first %)) mentions)
               :to (into {} (keep (fn [[how written]]
                                    (when (= :url how) (when-let [d (destination asked written)] [written d]))))
                         mentions))))))

(defn fetch
  "Resolves to what the inspector would show, {:text :read-only} or {:look}, with what it is :about."
  [id]
  (let [{:keys [at found]} (@answers id) now (js/Date.now)]
    (if (and found (< (- now at) fresh-ms) (or (not (:pdf found)) (pdf id)))
      (js/Promise.resolve found)
      (let [asked (parse id)]
        (-> (case (:kind asked)
              :file (.catch (file asked) plainly)
              :page (web/fetch (:url asked))
              (.catch (talk asked) plainly))
            (.then #(keep-pdf! id %))
            (.then (fn [found]
                     (swap! answers #(into {} (take-last most (sort-by (comp :at val) (assoc % id {:at now :found found})))))
                     (swap! known assoc id (learn id found))
                     found)))))))

;; --- one of them -------------------------------------------------------------

(defn on-graph
  "The id it has on the graph, if it is there."
  [id]
  (let [{:keys [kind slug] p :path} (parse id)]
    (some #(when (store/resource %) %)
          (case kind
            :page [id]
            :file (if (= "" p) [(github/repo-id slug)] [id])
            [(same id) (str/replace id #"^issue:" "pr:")]))))

(defn brief [known id]
  (let [{:keys [kind slug number ref] p :path} (parse id)
        {:keys [title status]} (get known id)
        there (some-> (on-graph id) store/resource)]
    (case kind
      :page
      (let [u (js/URL. (url id))]
        {:id id :state :remote :kind :page :title title :label (str/replace (.-hostname u) #"^www\." "")
         :folder (str (decoded (.-pathname u)) (.-search u))})
      :file
      {:id     id :state :remote :kind :file :title title
       :label  (if (= "" p) (path/posix.basename slug) (path/posix.basename p))
       :folder (if (= "" p) (path/posix.dirname slug)
                   (str slug (when (seq ref) (str "@" ref)) (let [dir (path/posix.dirname p)] (when (not= "." dir) (str "/" dir)))))}
      {:id     id :state :remote :kind (or (:kind (get known id)) (:resource/kind there) kind)
       :title  (or title (some-> (:resource/label there) (str/replace #"^#\d+ " "")))
       :status (or status (get-in there [:attrs :github/state]))
       :label  (str "#" number) :folder slug})))

(defn resource
  "As if it were on the graph, for opening it in a browser."
  [id]
  (when-let [{:keys [kind]} (parse id)]
    (store/snapshot id kind id {:github/url (url id)} [])))
