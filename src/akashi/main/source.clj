(ns akashi.main.source
  (:require [clojure.java.io :as io])
  (:import [java.security MessageDigest]))

(defmacro fingerprint
  "Of these files on the classpath, as text that is different once one of them is. Worked out
  when what uses it is compiled, which happens again when a namespace it requires changes."
  [& files]
  (let [digest (MessageDigest/getInstance "SHA-256")]
    (doseq [file files] (.update digest (.getBytes ^String (slurp (io/resource file)) "UTF-8")))
    (subs (apply str (map #(format "%02x" %) (.digest digest))) 0 16)))
