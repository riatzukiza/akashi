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

(def ^:private writer (transit/writer :json {:handlers {:default others}}))
(def ^:private reader (transit/reader :json))

(defn write [x] (transit/write writer x))
(defn read-text [text] (transit/read reader text))
