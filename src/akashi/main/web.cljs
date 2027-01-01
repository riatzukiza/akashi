(ns akashi.main.web
  "Web pages as something to read. One is only fetched when you go to it: without cookies,
  without running its scripts or loading its pictures, and never from this machine or the
  network it is in, as whoever wrote a link could otherwise have us talk to those."
  (:require ["@mozilla/readability" :refer [Readability]]
            ["dns" :as dns]
            ["http" :as http]
            ["https" :as https]
            ["linkedom" :refer [parseHTML]]
            ["net" :as net]
            ["stream" :as stream]
            ["zlib" :as zlib]
            [clojure.string :as str]))

(def ^:private inward
  (let [list (net/BlockList.)]
    (doseq [[ip bits] [["0.0.0.0" 8] ["10.0.0.0" 8] ["100.64.0.0" 10] ["127.0.0.0" 8] ["169.254.0.0" 16] ["172.16.0.0" 12]
                       ["192.0.0.0" 24] ["192.168.0.0" 16] ["198.18.0.0" 15] ["224.0.0.0" 3]]]
      (.addSubnet list ip bits "ipv4"))
    (doseq [[ip bits] [["::" 127] ["fc00::" 7] ["fe80::" 10] ["ff00::" 8]]]
      (.addSubnet list ip bits "ipv6"))
    list))

(defn- inward-ip? [ip]
  (let [v4 (second (re-matches #"(?i)::ffff:(\d+\.\d+\.\d+\.\d+)" ip))
        ip (or v4 ip)]
    (case (net/isIP ip)
      4 (.check inward ip "ipv4")
      ;; an address of the old kind written as a new one, in hexadecimal
      6 (or (.check inward ip "ipv6") (str/starts-with? (str/lower-case ip) "::ffff:") (str/starts-with? ip "64:ff9b:"))
      false)))

(defn- inward-name? [host]
  (let [host (str/replace host #"^\[|\]$|\.$" "")]
    (if (zero? (net/isIP host))
      (boolean (or (not (str/includes? host ".")) (re-find #"(?i)\.(localhost|local|internal|lan|home|intranet|test|arpa)$" host)))
      (inward-ip? host))))

(defn- public
  "A web address without what is after its #, if it is one out on the internet, or nil."
  ^js [text]
  (when-let [^js u (when (and (string? text) (<= (count text) 2000)) (try (js/URL. text) (catch :default _ nil)))]
    (when (and (#{"http:" "https:"} (.-protocol u))
               (= "" (.-username u) (.-password u))
               (not (inward-name? (.-hostname u))))
      (set! (.-hash u) "")
      u)))

(def ^:private secret
  "Parameters of addresses that let in whoever has them, which are not to end up in the log."
  #"(?i)(token|signature|secret|password|passwd|credential|session|api_?key|access_?key|^sig$|^key$|^auth|^code$|^x-amz-)")

(defn node
  "The id on the graph of the page at a web address, or nil if it doesn't belong there: pictures
  such as badges, what is on this machine or its network, and addresses with a key in them."
  [text]
  (when-let [u (public text)]
    (when-not (or (re-find #"(?i)\.(png|jpe?g|gif|webp|svg|avif|ico)$" (.-pathname u))
                  (= "img.shields.io" (.-hostname u))
                  (some #(re-find secret %) (es6-iterator-seq (.keys (.-searchParams u)))))
      (str "web:" (.-href u)))))

(defn site "The name of the website that an address is on." [url]
  (str/replace (.-hostname (js/URL. url)) #"^www\." ""))

(defn address
  "The web address of a page that may be read here, as it is to be asked for, or nil."
  [text]
  (when-let [u (public text)]
    (when (and (not (re-find #"(?i)\.(png|jpe?g|gif|webp|svg|avif|ico|mp[34]|mov|webm|zip|gz|tgz|xz|dmg|exe|deb|jar|whl|docx?|xlsx?|pptx?)$" (.-pathname u))))
      (.-href u))))

;; --- what there is to read ---------------------------------------------------

(defn- absolute! [^js document url]
  (let [base (try (.-href (js/URL. (or (some-> (.querySelector document "base[href]") (.getAttribute "href")) "") url))
                  (catch :default _ url))]
    (doseq [[selector attr] [["a[href]" "href"] ["img[src]" "src"]]
            ^js el (array-seq (.querySelectorAll document selector))
            :let [to (.getAttribute el attr)]
            :when (not (str/starts-with? to "#"))]
      (if-let [whole (try (.-href (js/URL. to base)) (catch :default _ nil))]
        (.setAttribute el attr whole)
        (.removeAttribute el attr)))
    document))

(defn- complete
  "With the <html> and <body> that a page may leave out, but that the parser goes by."
  [html]
  (if (re-find #"(?i)<body[\s>]" html)
    html
    (let [inner       (str/replace html #"(?i)<!doctype[^>]*>|</?html[^>]*>|</body>" "")
          [_ head more] (or (re-find #"(?i)^([\s\S]*?</head>)([\s\S]*)$" inner) [nil "" inner])]
      (str "<html>" head "<body>" more "</body></html>"))))

(defn- document ^js [html url] (absolute! (.-document (parseHTML (complete html))) url))

(def ^:private too-little "Characters. Less than this is a notice that the page needs scripts." 40)

(defn extract
  "{:title :html} of the part of a page that is there to be read."
  [html url]
  (let [title  (some-> (.querySelector (document html url) "title") .-textContent str/trim not-empty)
        ^js article (try (.parse (Readability. (document html url) #js {:maxElemsToParse 60000})) (catch :default _ nil))
        whole  (fn []
                 (let [^js d (document html url)]
                   (doseq [^js el (array-seq (.querySelectorAll d "script,style,noscript,template,nav,header,footer,form,iframe"))] (.remove el))
                   (or (.-body d) (.-documentElement d))))
        enough? #(< too-little (count (str/trim (or % ""))))]
    (if (and article (enough? (.-textContent article)))
      {:title (or (not-empty (.-title article)) title) :html (.-content article)}
      (let [^js body (whole)]
        (when-not (enough? (some-> body .-textContent))
          (throw (js/Error. "There is nothing to read on this page without running its scripts. It may work in your browser.")))
        {:title title :html (.-innerHTML body)}))))

;; --- fetching ----------------------------------------------------------------

(def ^:private most-bytes (* 5 1024 1024))
(def most-pdf "In bytes." (* 40 1024 1024))
(def ^:private patience-ms 20000)
(def ^:private pdf-patience-ms "For all of it, once it is known to be one." 90000)

(defn outward
  "Throws if `host` by its name isn't out on the internet. Where the name leads is for `guarded`."
  [host]
  (when (inward-name? host)
    (throw (js/Error. (str host " is on this machine or its network. Such pages only open in your browser.")))))

(defn guarded
  "Looks up names for a connection, like dns.lookup, which is `look-up` but for tests. The answer
  is what gets connected to. Asked any earlier, a name could lead elsewhere by then."
  [look-up]
  (fn [host options done]
    (look-up host options
             (fn [e found family]
               (let [ips (if (array? found) (map #(.-address ^js %) found) [found])]
                 (cond
                   e                     (done (js/Error. (str host " can't be found. Is there a connection?")))
                   (some inward-ip? ips) (done (js/Error. (str host " leads to this machine or its network. Such pages only open in your browser.")))
                   :else                 (done nil found family)))))))

(defn- unpacked
  "The body of an answer, which may be compressed."
  ^js [^js response]
  (let [lenient #js {:flush (.. zlib -constants -Z_SYNC_FLUSH) :finishFlush (.. zlib -constants -Z_SYNC_FLUSH)}
        unpack  (case (str/lower-case (or (aget (.-headers response) "content-encoding") ""))
                  ("gzip" "x-gzip" "deflate") (zlib/createUnzip lenient)
                  "br"                        (zlib/createBrotliDecompress)
                  nil)]
    ;; what goes wrong with the one ends the other, whose reader is told
    (if unpack (stream/pipeline response unpack (fn [_])) response)))

(defn- bytes-of
  "Resolves to the body, unless there is more of it than `most`."
  [response most]
  (js/Promise.
   (fn [resolve reject]
     (let [body (unpacked response) parts #js [] size (volatile! 0)]
       (doto body
         (.on "data" (fn [part]
                       (.push parts part)
                       (when (< most (vswap! size + (.-length part)))
                         (reject (js/Error. "This is too large to show here. Your browser can open it."))
                         (.destroy response)
                         (.destroy body))))
         (.on "end" #(resolve (js/Buffer.concat parts)))
         (.on "error" reject))))))

(defn- request
  "Resolves to the answer as soon as its headers are in. Not `js/fetch`, which doesn't let us say
  what may be connected to. Certificates are checked as always."
  [url look-up signal]
  (js/Promise.
   (fn [resolve reject]
     (doto (.get (if (str/starts-with? url "https:") https http)
                 url
                 #js {:agent false :lookup (guarded look-up) :signal signal
                      ;; says nothing about you or this program
                      :headers #js {"User-Agent" "Mozilla/5.0 (compatible; reader)" "Accept" "text/html,application/pdf,text/*;q=0.9,*/*;q=0.5"
                                    "Accept-Language" "en,*;q=0.5" "Accept-Encoding" "gzip, deflate, br"}}
                 resolve)
       (.on "error" reject)))))

(defn- text-in [^js bytes type]
  (let [charset (or (second (re-find #"(?i)charset=\"?([\w-]+)" type))
                    (second (re-find #"(?i)<meta[^>]+charset=[\"']?([\w-]+)" (.toString (.subarray bytes 0 2048) "latin1")))
                    "utf-8")]
    (.decode (try (js/TextDecoder. charset) (catch :default _ (js/TextDecoder. "utf-8"))) bytes)))

(defn- described [^js bytes type url]
  (let [text (text-in bytes type)
        kind (str/lower-case (first (str/split type #";")))]
    (cond
      ;; some say of every download that it is just bytes
      (= "%PDF-" (.toString (.subarray bytes 0 5) "latin1"))
      {:pdf bytes :about {:kind :page :url url}}

      (re-find #"html" kind)
      (let [{:keys [title html]} (extract text url)]
        {:look {:page html} :about {:kind :page :title title :url url}})

      (or (str/starts-with? kind "text/") (re-find #"json|xml|yaml|javascript" kind))
      {:text (str/replace text "\r\n" "\n") :read-only "as it is on the web"
       :about {:kind :page :url url :markdown? (boolean (or (re-find #"markdown" kind) (re-find #"(?i)\.(md|markdown)$" (.-pathname (js/URL. url)))))}}

      :else (throw (js/Error. (str "This is not a page but " (if (= "" kind) "something unknown" kind) ". Your browser may know what to do with it."))))))

(defn fetch
  "Resolves to {:look} or {:text}, with what it is :about. `allowed` throws for hosts that are
  not, also of each place it is sent on to."
  ([url] (fetch url outward dns/lookup))
  ([url allowed look-up]
   (let [ask (fn ask [url hops]
               (let [host    (.-hostname (js/URL. url))
                     control (js/AbortController.)
                     late?   (volatile! false)
                     wait    (fn [ms] (js/setTimeout #(do (vreset! late? true) (.abort control)) ms))
                     timer   (volatile! nil)]
                 (-> (js/Promise.resolve)
                     (.then (fn []
                              (allowed host)
                              (vreset! timer (wait patience-ms))
                              (request url look-up (.-signal control))))
                     (.then (fn [^js response]
                              (let [status (.-statusCode response) headers (.-headers response) to (aget headers "location")]
                                (cond
                                  (and to (<= 300 status 399))
                                  (let [next (js/URL. to url)]
                                    (.destroy response)
                                    (when (or (zero? hops) (not (#{"http:" "https:"} (.-protocol next))))
                                      (throw (js/Error. (str host " keeps sending us elsewhere."))))
                                    (js/clearTimeout @timer)
                                    (ask (.-href next) (dec hops)))

                                  (not (<= 200 status 299))
                                  (do (.destroy response)
                                      (throw (js/Error. (str host (case status
                                                                    (401 402 403 429) " doesn't let programs like this read the page"
                                                                    (404 410)         " has no such page"
                                                                    " couldn't answer") " (" status "). Try your browser."))))

                                  :else
                                  (let [type (or (aget headers "content-type") "")
                                        pdf? (or (re-find #"(?i)pdf|octet-stream" type) (re-find #"(?i)\.pdf$" (.-pathname (js/URL. url))))]
                                    (when pdf?
                                      (js/clearTimeout @timer)
                                      (vreset! timer (wait pdf-patience-ms)))
                                    (.then (bytes-of response (if pdf? most-pdf most-bytes)) #(described % type url)))))))
                     (.catch (fn [e]
                               (throw (cond @late?     (js/Error. (str host " takes too long to answer."))
                                            (.-code e) (js/Error. (str host " can't be reached."))
                                            :else      e))))
                     (.finally #(js/clearTimeout @timer)))))]
     (ask url 5))))
