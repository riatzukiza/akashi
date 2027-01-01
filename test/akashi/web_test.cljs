(ns akashi.web-test
  "Web pages, from a server of our own."
  (:require ["http" :as http]
            ["zlib" :as zlib]
            [akashi.main.remote :as remote]
            [akashi.main.web :as web]
            [cljs.test :refer [async deftest is]]
            [clojure.string :as str]))

(deftest only-pages-out-there-are-read-here
  (is (= "https://example.org/a?b=1" (web/address "https://Example.org/a?b=1#c")))
  (doseq [url ["http://localhost:8280/" "http://127.0.0.1/" "http://2130706433/" "http://0x7f.1/" "http://192.168.1.1/a" "http://[::1]/"
               "http://[::ffff:10.0.0.1]/" "http://169.254.169.254/latest" "http://router/" "http://printer.local/" "https://a:b@example.org/"
               "file:///etc/passwd" "javascript:alert(1)" "https://example.org/a.zip" "nonsense" nil]]
    (is (nil? (web/address url)) (str url)))
  (is (= "web:https://example.org/a" (:id (remote/address "https://example.org/a#b"))))
  (is (= {:kind :page :url "https://example.org/a"} (remote/parse "web:https://example.org/a")))
  (is (nil? (remote/parse "web:http://localhost/")))
  (is (nil? (remote/address "https://github.com/o/n/actions"))))

(def ^:private words (str/join " " (repeat 60 "Some words that make up a paragraph, with commas, to be read.")))

(deftest a-page-is-what-there-is-to-read
  (let [{:keys [title html]}
        (web/extract (str "<html><head><title>The page</title><script>evil()</script></head><body><nav><a href='/menu'>Menu</a></nav>"
                          "<article><h1>The page</h1><p>" words " <a href='../b?x=1&amp;y=2'>next</a></p><p>" words "</p></article><footer>Legal</footer></body></html>")
                     "https://example.org/docs/a")]
    (is (= "The page" title))
    (is (str/includes? html "href=\"https://example.org/b?x=1&y=2\""))
    (is (not (re-find #"evil|Menu|Legal" html)))
    (is (= {"https://example.org/b?x=1&y=2" "web:https://example.org/b?x=1&y=2"}
           (update-vals (:to (remote/learn "web:https://example.org/docs/a" {:look {:page html} :about {:title title}})) :id))))
  (doseq [page ["<title>T</title><article><p>%</p></article>" "<!doctype html><html lang=en><head><title>T</title></head><main><p>%</p></main></html>"]]
    (let [{:keys [title html]} (web/extract (str/replace page "%" words) "https://e.org/")]
      (is (= ["T" true] [title (str/includes? html "Some words")]) "parts of a page may be left out")))
  (is (thrown-with-msg? js/Error #"without running its scripts" (web/extract "<html><body><div id=app></div><script>x</script></body></html>" "https://e.org/")))
  (is (= "web:https://e.org/docs/b.md"
         (-> (remote/learn "web:https://e.org/docs/a.md" {:text "[b](b.md)" :about {:kind :page :markdown? true}}) :to (get "b.md") :id))))

(deftest fetching-pages
  (async done
    (let [seen   (atom [])
          server (http/createServer
                  (fn [^js req ^js res]
                    (swap! seen conj (js->clj (.-headers req)))
                    (let [answer (fn [status headers body] (.writeHead res status (clj->js headers)) (.end res body))]
                      (case (.-url req)
                        "/page"  (answer 200 {"content-type" "text/html; charset=iso-8859-1" "set-cookie" "a=1"}
                                         (js/Buffer.from (str "<title>Caf\u00e9</title><article><p>" words "</p></article>") "latin1"))
                        "/hop"   (answer 302 {"location" "/page"} "")
                        "/loop"  (answer 302 {"location" "/loop"} "")
                        "/in"    (answer 302 {"location" "http://localhost/secret"} "")
                        "/file"  (answer 302 {"location" "file:///etc/passwd"} "")
                        "/gzip"  (answer 200 {"content-type" "text/plain" "content-encoding" "gzip"} (zlib/gzipSync "packed"))
                        "/br"    (answer 200 {"content-type" "text/plain" "content-encoding" "br"} (zlib/brotliCompressSync "packed"))
                        "/bomb"  (answer 200 {"content-type" "text/plain" "content-encoding" "gzip"} (zlib/gzipSync (js/Buffer.alloc (* 6 1024 1024))))
                        "/bad"   (answer 200 {"content-type" "text/plain" "content-encoding" "gzip"} "not that")
                        "/cut"   (do (.writeHead res 200 #js {"content-length" "100"}) (.write res "x") (js/setTimeout #(.destroy (.-socket res)) 20))
                        "/turn"  (answer 302 {"location" (str "http://turncoat.example.org:" (.-localPort (.-socket req)) "/page")} "")
                        "/a.md"  (answer 200 {"content-type" "text/plain"} "# A\r\nb")
                        "/pdf"   (answer 200 {"content-type" "application/octet-stream"} "%PDF-1.7 x")
                        "/long.pdf" (answer 200 {"content-type" "application/pdf"} (js/Buffer.concat #js [(js/Buffer.from "%PDF-") (js/Buffer.alloc (* 6 1024 1024))]))
                        "/huge.pdf" (answer 200 {"content-type" "application/pdf"} (js/Buffer.alloc (* 41 1024 1024)))
                        "/not.pdf"  (answer 200 {"content-type" "application/pdf"} "x")
                        "/large" (answer 200 {"content-type" "text/plain"} (js/Buffer.alloc (* 6 1024 1024) "a"))
                        (answer 404 {} "")))))]
      (.listen server 0 "127.0.0.1"
               (fn []
                 (let [base  (str "http://127.0.0.1:" (.-port (.address server)))
                       asked (atom [])
                       ;; a name that leads to this machine, whatever it did before
                       look-up (fn [host ^js options done]
                                 (swap! asked conj host)
                                 (if (.-all options) (done nil #js [#js {:address "93.184.216.34" :family 4} #js {:address "127.0.0.1" :family 4}]) (done nil "127.0.0.1" 4)))
                       ask   #(web/fetch (str base %) (fn [host] (when-not (= "127.0.0.1" host) (web/outward host))) look-up)
                       fails (fn [p re] (.then (ask p) #(is false (str p " should fail")) #(is (re-find re (ex-message %)) p)))]
                   (-> (ask "/hop")
                       (.then (fn [{:keys [look about]}]
                                (is (= ["Café" :page (str base "/page")] ((juxt :title :kind :url) about)))
                                (is (str/includes? (:page look) "Some words"))
                                (is (not-any? #(or (get % "cookie") (get % "referer") (re-find #"(?i)akashi|electron" (get % "user-agent"))) @seen))
                                (ask "/a.md")))
                       (.then (fn [{:keys [text about]}] (is (= ["# A\nb" true] [text (:markdown? about)]))))
                       (.then #(fails "/loop" #"elsewhere"))
                       (.then #(fails "/in" #"on this machine"))
                       (.then #(fails "/file" #"elsewhere"))
                       (.then #(ask "/pdf"))
                       (.then (fn [{:keys [^js pdf about]}] (is (= ["%PDF-1.7 x" (str base "/pdf")] [(.toString pdf) (:url about)]))))
                       (.then #(ask "/long.pdf"))
                       (.then (fn [{:keys [^js pdf]}] (is (< (* 6 1024 1024) (.-length pdf)) "may be larger than a page")))
                       (.then #(fails "/huge.pdf" #"too large"))
                       (.then #(fails "/not.pdf" #"application/pdf"))
                       (.then #(fails "/large" #"too large"))
                       (.then #(fails "/none" #"no such page"))
                       (.then #(ask "/gzip")) (.then #(is (= "packed" (:text %))))
                       (.then #(ask "/br")) (.then #(is (= "packed" (:text %))))
                       (.then #(fails "/bomb" #"too large"))
                       (.then #(fails "/bad" #"can't be reached"))
                       (.then #(fails "/cut" #"can't be reached"))
                       (.then (fn [] (reset! seen []) (fails "/turn" #"leads to this machine")))
                       (.then (fn [] (is (= [1 ["turncoat.example.org"]] [(count @seen) @asked]) "it was never connected to")))
                       (.then (fn [_] (.then (web/fetch (str base "/page")) #(is false) #(is (re-find #"on this machine" (ex-message %))))))
                       (.catch #(is (nil? %)))
                       (.finally (fn [] (.closeAllConnections server) (.close server) (done))))))))))

(deftest names-lead-where-they-may
  (let [ask (fn [e & found] (let [told (atom nil)]
                              ((web/guarded (fn [_ _ done] (apply done e found))) "x.org" #js {} (fn [& answer] (reset! told answer)))
                              (if-let [e (first @told)] (ex-message e) (vec (rest @told)))))]
    (is (= ["93.184.216.34" 4] (ask nil "93.184.216.34" 4)))
    (is (= 1 (count (first (ask nil #js [#js {:address "93.184.216.34" :family 4}])))))
    (is (re-find #"leads to this machine" (ask nil "::ffff:10.0.0.1" 6)))
    (is (re-find #"can't be found" (ask (js/Error. "ENOTFOUND"))))))
