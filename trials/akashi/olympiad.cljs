(ns akashi.olympiad
  "`npm run olympiad`. The trials are in the namespaces here whose names end in -trial."
  (:require [olympiad.cli :as cli]))

(defn main [& _] (cli/main {:source "src" :home "out/olympiad"} (drop 2 (.-argv js/process))))
