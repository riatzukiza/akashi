(ns olympiad.remote
  "Measuring another process, through its debugger: one of Node, or a page of a browser.")

(defn connect!
  "Resolves to {:post! :close!}, where `post!` asks something and resolves to the answer."
  [address]
  (js/Promise.
   (fn [resolve reject]
     (let [socket  (js/WebSocket. address) waiting (js/Map.) last-id (atom 0)
           fail!   (fn [why] (doseq [^js w (es6-iterator-seq (.values waiting))] ((aget w 1) (js/Error. why))) (.clear waiting))
           post!   (fn post!
                     ([method] (post! method nil))
                     ([method params]
                      (js/Promise. (fn [resolve reject]
                                     (if (not= 1 (.-readyState socket))
                                       (reject (js/Error. (str method ": the connection is closed")))
                                       (let [id (swap! last-id inc)]
                                         (.set waiting id #js [resolve reject])
                                         (.send socket (js/JSON.stringify #js {:id id :method method :params (clj->js (or params {}))}))))))))]
       (set! (.-onopen socket) #(resolve {:post! post! :close! (fn [] (.close socket))}))
       (set! (.-onerror socket) #(reject (js/Error. (str "No debugger at " address))))
       (set! (.-onclose socket) #(fail! "the process is gone"))
       (set! (.-onmessage socket)
             (fn [^js message]
               (let [^js answer (js/JSON.parse (.-data message))]
                 (when-let [^js w (.get waiting (.-id answer))]
                   (.delete waiting (.-id answer))
                   (if-let [^js e (.-error answer)] ((aget w 1) (js/Error. (.-message e))) ((aget w 0) (.-result answer)))))))))))

(defn evaluate!
  "Resolves to what JavaScript gives there, which has to be data."
  [post! code]
  (.then (post! "Runtime.evaluate" {:expression code :returnByValue true :awaitPromise true})
         (fn [^js answer]
           (if-let [^js e (.-exceptionDetails answer)]
             (throw (js/Error. (str "There: " (or (some-> e .-exception .-description) (.-text e)))))
             (.. answer -result -value)))))

(defn- cpu-ms [post! kind]
  (case kind
    :node (evaluate! post! "(u => (u.user + u.system) / 1000)(process.cpuUsage())")
    :page (.then (post! "Performance.getMetrics")
                 (fn [^js answer] (* 1000 (.-value (.find (.-metrics answer) #(= "TaskDuration" (.-name ^js %)))))))))

(defn turn!
  "Resolves once the process got to it, after all that it is busy with. A debugger answers other
  questions in the middle of that."
  [post!]
  (evaluate! post! "new Promise((done) => setTimeout(() => done(true), 0))"))

(defn- pings!
  "Waits for a turn there all the time. Returns what stops that and resolves to the longest it took."
  [post!]
  (let [longest (atom 0) on? (atom true)
        ping    (fn ping []
                  (let [t (js/performance.now)]
                    (.then (turn! post!)
                           (fn [_]
                             (swap! longest max (- (js/performance.now) t))
                             (when @on? (.then (js/Promise. #(js/setTimeout % 10)) ping))))))
        done    (.catch (ping) (constantly nil))]
    (fn [] (reset! on? false) (.then done (fn [_] @longest)))))

(defn subject
  "What can be measured of a `kind`, :node or :page. See olympiad.measure for the metrics; here
  :cpu-ms is without other threads for a page, and there is no :gc-ms."
  [kind post!]
  {:sessions {kind post!}
   :start
   (fn []
     (-> (if (= :page kind) (post! "Performance.enable") (js/Promise.resolve))
         (.then #(cpu-ms post! kind))
         (.then (fn [cpu]
                  (let [wall (js/performance.now) quiet! (pings! post!)]
                    (fn []
                      (let [wall (- (js/performance.now) wall)]
                        (-> (js/Promise.all #js [(quiet!) (cpu-ms post! kind) (post! "Runtime.getHeapUsage")])
                            (.then (fn [[blocked now ^js heap]]
                                     {:wall-ms wall :cpu-ms (- now cpu) :blocked-ms blocked
                                      :heap-mb (/ (.-usedSize heap) 1048576)})))))))))) })

(defn page!
  "Resolves to {:post! :close!} of the first page of the browser whose debugger is at this
  address, once there is one."
  [address]
  (let [host (second (re-find #"^ws://([^/]+)" address))]
    (letfn [(look [left]
              (-> (js/fetch (str "http://" host "/json"))
                  (.then #(.json %))
                  (.then (fn [^js all] (.find all #(= "page" (.-type ^js %)))))
                  (.catch (constantly nil))
                  (.then (fn [^js page]
                           (cond page       (connect! (.-webSocketDebuggerUrl page))
                                 (pos? left) (.then (js/Promise. #(js/setTimeout % 100)) #(look (dec left)))
                                 :else      (throw (js/Error. "It has no page")))))))]
      (look 300))))

(defn addresses
  "Of the debuggers that a program says it has."
  [text]
  {:node (second (re-find #"Debugger listening on (ws://\S+)" text))
   :browser (second (re-find #"DevTools listening on (ws://\S+)" text))})
