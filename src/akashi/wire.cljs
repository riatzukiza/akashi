(ns akashi.wire
  "What the main process sends to windows, as text. That can be the whole graph, tens of
  megabytes of it, and transit is read some ten times as fast as EDN."
  (:require [cognitect.transit :as transit]))

(def ^:private others
  "Transit knows most kinds of sequences by name, and not the likes of `(range 3)`."
  (transit/write-handler
   (constantly "list")
   (fn [x]
     (when-not (sequential? x) (throw (js/Error. (str "Not for windows: " (pr-str x)))))
     (into-array x))))

;; The links of a large graph don't fit in one text: the process ends at once when it tries to
;; make one of some hundred million characters. So a large map goes ahead in parts, as
;; [number entries], and what it was in has a Sent with that number in its place.

(deftype ^:private Sent [n])

(def ^:private most "How many entries of a map go in one text." 20000)

(def ^:private handlers
  {:default others
   Sent     (transit/write-handler (constantly "sent") (fn [^js x] (.-n x)))})

(defn- text
  "By a writer of its own: one keeps every key it ever wrote, and with it all that was ever sent."
  [x]
  (transit/write (transit/writer :json {:handlers handlers}) x))

(defn- without-large
  "`x` with each large map in it replaced by what `put-aside` gives for it. Looks inside small
  maps and vectors only, which is where views and patches have them."
  [x put-aside depth]
  (cond
    (and (map? x) (< most (count x)))                       (put-aside x)
    (or (zero? depth) (not (coll? x)) (< 50 (count x)))     x
    (map? x)    (persistent! (reduce-kv (fn [m k v] (assoc! m k (without-large v put-aside (dec depth)))) (transient {}) x))
    (vector? x) (mapv #(without-large % put-aside (dec depth)) x)
    :else       x))

(defonce ^:private numbers (atom 0))

(defn write!
  "Gives `send!` one text after the other, which a `receiver` makes the same message of, a map."
  [message send!]
  (send! (text (without-large message
                              (fn [m]
                                (let [n (swap! numbers inc)]
                                  (doseq [part (partition-all most m)]
                                    (send! (text [n (into {} part)])))
                                  (Sent. n)))
                              6))))

(defn receiver
  "A function that takes these texts, and returns the message once it is complete, else nil."
  []
  (let [parts  (js/Map.)
        whole  (fn [n]
                 (let [m (.get parts n)]
                   (when-not m (throw (js/Error. "Part of a message is missing")))
                   (.delete parts n)
                   (persistent! m)))
        reader (transit/reader :json {:handlers {"sent" whole}})]
    (fn [text]
      (let [x (transit/read reader text)]
        (if (vector? x)
          (let [[n entries] x]
            (.set parts n (reduce-kv assoc! (or (.get parts n) (transient {})) entries))
            nil)
          x)))))
