(ns akashi.main.old-log
  "The log as it was before it was a journal: one file, with an EDN map per line. It is only
  read, to take its events over, and stays as it was."
  (:require ["fs" :as fs]
            ["path" :as path]
            [akashi.main.known :as known]
            [akashi.main.store :as store]
            [clio.extern.js.lines :as lines]
            [clio.infra.journal :as journal]
            [clojure.string :as str]))

(def ^:private at-once "Bytes" 4194304)

(defn- later [] (js/Promise. (fn [resolve] (js/setTimeout resolve 0))))

(defn- corrupt [file n e] (js/Error. (str "Corrupt event log " file ", line " n ": " (ex-message e))))

(defn read!
  "Calls `f` with a vector of events again and again, in order, and how many bytes that makes
  so far, and leaves the app room to respond in between. Stops when it gives something
  `reduced`. Resolves to how many events there were. A last line without an end is a write that
  was cut short by a crash, and never counted."
  [file f]
  (let [fd        (fs/openSync file "r")
        read-line (lines/reader)
        ;; a line longer than this is read with more
        part      (fn part [offset size]
                    (let [buffer (js/Buffer.allocUnsafe size)
                          n      (fs/readSync fd buffer 0 size offset)
                          end    (inc (.lastIndexOf (.subarray buffer 0 n) 10))]
                      (cond (pos? end) (.subarray buffer 0 end)
                            (< n size) nil
                            :else      (part offset (* 2 size)))))
        step      (fn step [offset line total]
                    (if-let [^js bytes (part offset at-once)]
                      (let [texts  (.split (.toString bytes "utf8" 0 (dec (.-length bytes))) "\n")
                            events (into [] (comp (map-indexed
                                                   (fn [i text]
                                                     (when (seq (.trim text))
                                                       (try (read-line text)
                                                            (catch :default e (throw (corrupt file (+ line i 1) e)))))))
                                                  (remove nil?))
                                         texts)]
                        (let [offset (+ offset (.-length bytes)) total (+ total (count events))]
                          (if (reduced? (f events offset))
                            total
                            (.then (later) #(step offset (+ line (.-length texts)) total)))))
                      total))]
    (-> (js/Promise.resolve)
        (.then #(step 0 0 0))
        (.finally #(fs/closeSync fd)))))

(defn- marker-number
  "If the old log was trimmed its first event says up to which one, by its old number. Resolves
  to a function that gives an event with the new one."
  [file]
  (let [through (atom nil) n (atom 0)]
    (.then (read! file (fn [events _]
                         (when (and (nil? @through) (seq events))
                           (let [{:event/keys [type data]} (first events)]
                             (reset! through (if (= :log/trimmed type) (:through data) -1))))
                         (swap! n + (count (filter #(<= (:event/seq %) @through) events)))
                         ;; numbers only go up
                         (when (and @through (< @through (:event/seq (peek events) 0))) (reduced nil))))
           (fn [_]
             (fn [event]
               (cond-> event
                 (= :log/trimmed (:event/type event)) (assoc-in [:event/data :through] (max 1 @n))))))))

(defn to-do?
  "Whether there is an old log to take over."
  [file dir]
  (and (not (fs/existsSync dir)) (fs/existsSync file)))

(defn- leftovers
  "Of starts that were cut short."
  [dir]
  (for [file (if (fs/existsSync (path/dirname dir)) (fs/readdirSync (path/dirname dir)) [])
        :when (and (str/starts-with? file (str (path/basename dir) ".")) (str/includes? file ".partial"))]
    (path/join (path/dirname dir) file)))

(defn clean-up! [dir] (doseq [left (leftovers dir)] (fs/rmSync left #js {:recursive true :force true})))

(defn take-over!
  "Writes the events of the old log `file` to a new journal `dir`, unless there is one, and what
  is known to the file beside it. They are numbered anew, as the old log could have gaps. Both
  get their names once all is in them, so that after a crash this starts over. Resolves to how
  many events were taken over, or nil.
  Calls `told` first with the file that what is known is in meanwhile, and then with how many
  bytes are done, and of how many."
  [file dir & [told]]
  (if-not (to-do? file dir)
    (js/Promise.resolve nil)
    (let [_       (clean-up! dir)
          ;; one that outlived its app, and doesn't know yet, has another name
          partial (str dir "." (.-pid js/process) ".partial")
          known   (str partial "-known.db")
          told    (or told (fn [& _]))
          size    (.-size (fs/statSync file))
          j       (store/open-journal! partial)]
      (-> (js/Promise.resolve)
          (.then (fn [] (known/open! known) (told known)))
          (.then #(marker-number file))
          (.then (fn [renumbered]
                   (read! file (fn [events done]
                                 (when (seq events)
                                   (store/take-over! j (mapv #(store/->entry (update (renumbered %) :event/data known/clean))
                                                             events)))
                                 (told done size)))))
          (.then (fn [n]
                   (when-not (= n (:seq (journal/position j))) (throw (js/Error. "Not all events were taken over")))
                   (when-not (= size (.-size (fs/statSync file))) (throw (js/Error. "The old log changed meanwhile")))
                   (known/all-in-one-file!)
                   n))
          (.finally (fn [] (known/close!) (journal/close! j)))
          (.then (fn [n]
                   (known/move! known (str dir "-known.db"))
                   (fs/renameSync partial dir) ; last: with this there is nothing more to do
                   n))))))
