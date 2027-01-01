(ns olympiad.refused
  (:require [olympiad.dsl :as dsl]))

(defmacro refused
  "Why a trial with these parts can't be compiled, or nil."
  [& sections]
  (try (dsl/trial-of &env :a/b nil {} sections) nil (catch Exception e (ex-message e))))
