(ns akashi.main.address
  "What is where on the web, and by which id: those of documents that are elsewhere, see
  remote.cljs, and those that the same things have on the graph."
  (:require [akashi.main.web :as web]
            [clojure.string :as str]))

(def ^:private slug-pattern "([\\w-]+/[\\w.-]+)")

(defn file-id [slug ref p] (str "github-file:" (str/lower-case slug) "@" ref ":" p))

(defn parse
  "What an id is about: {:kind :slug} with a :number, or a :ref and a :path, or {:kind :page :url}.
  nil for anything else."
  [id]
  (cond
    (not (string? id)) nil

    (str/starts-with? id "web:")
    (let [url (subs id 4)] (when (= url (web/address url)) {:kind :page :url url}))

    :else
    (if-let [[_ kind slug n] (re-matches (re-pattern (str "(issue|pr):" slug-pattern "#(\\d{1,9})")) id)]
      {:kind (if (= "pr" kind) :pull-request :issue) :slug slug :number (parse-long n)}
      (when-let [[_ slug ref p] (re-matches (re-pattern (str "github-file:" slug-pattern "@([^:\\s]*):([^\\n]*)")) id)]
        ;; the path goes into the address of what is asked for
        (when-not (some #{".." "."} (str/split p #"/"))
          {:kind :file :slug slug :ref ref :path p})))))

(defn picture? [p] (boolean (re-find #"(?i)\.(png|jpe?g|gif|webp|svg|avif|ico|mp4|mov|zip)$" p)))
(defn pdf? [p] (boolean (re-find #"(?i)\.pdf$" (str p))))
(defn decoded [s] (try (js/decodeURIComponent s) (catch :default _ s)))

(defn- github-address
  "{:id :part} of what is at an address on GitHub, or nil if that isn't something we can show."
  [url]
  (when-let [[_ slug more part] (re-matches (re-pattern (str "(?i)https?://(?:www\\.)?github\\.com/" slug-pattern "(/[^?#]*)?(?:\\?[^#]*)?(?:#(.*))?")) url)]
    (let [slug (str/lower-case (str/replace slug #"(?i)\.git$" ""))
          [_ what a & deeper] (str/split (str/replace (or more "") #"/+$" "") #"/")
          part (some-> part decoded not-empty)
          id   (cond
                 (contains? #{"features" "orgs" "users" "settings" "marketplace" "topics" "sponsors" "apps" "search" "login"}
                            (first (str/split slug #"/")))        nil
                 (nil? what)                                      (file-id slug "" "")
                 (and (= "issues" what) a (re-matches #"\d+" a))  (str "issue:" slug "#" a)
                 (and (= "pull" what) a (re-matches #"\d+" a))    (str "pr:" slug "#" a)
                 (and (#{"blob" "tree" "raw"} what) a)
                 (let [p (decoded (str/join "/" deeper))]
                   (when-not (picture? p) (file-id slug (decoded a) p))))]
      (when (parse id)
        (cond-> {:id id} (and part (str/starts-with? id "github-file:")) (assoc :part part))))))

(defn address
  "{:id :part} of the document at a web address, or nil if it is one for the browser."
  [url]
  (if (re-find #"(?i)^https?://([\w-]+\.)*github\.com([/:?#]|$)" url)
    (github-address url) ; the rest of it hardly says anything to who isn't logged in
    (when-let [url (web/address url)] {:id (str "web:" url)})))

(defn encoded [p] (str/join "/" (map js/encodeURIComponent (str/split p #"/"))))

(defn url
  "Where a document is on the web."
  [id]
  (let [{:keys [kind slug number ref url] p :path} (parse id)
        base (str "https://github.com/" slug)]
    (case kind
      :issue        (str base "/issues/" number)
      :pull-request (str base "/pull/" number)
      :file         (if (and (= "" ref) (= "" p)) base (str base "/blob/" (encoded (if (= "" ref) "HEAD" ref)) "/" (encoded p)))
      :page         url
      nil)))

(defn same
  "The two ids that an issue or pull request may be mentioned by, as one."
  [id]
  (str/replace id #"^pr:" "issue:"))

(defn graph-ids
  "What a web address is on the graph. What GitHub has there under a number may be of either
  kind when it is written as an issue, so that gives both; what isn't on the graph isn't drawn."
  [web]
  (let [{:keys [id]} (address web)
        {:keys [kind slug] p :path} (parse id)]
    (case kind
      :issue        [id (str/replace id #"^issue:" "pr:")]
      :pull-request [id]
      :file         [(if (= "" p) (str "github:" slug) id)]
      (some-> (web/node web) vector))))
