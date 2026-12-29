(ns akashi.posh-test
  "posh reaches into DataScript internals, so an upgrade of either can break it."
  (:require [akashi.projection :as projection]
            [cljs.test :refer [deftest is]]
            [datascript.core :as d]
            [posh.reagent :as posh]))

(defn- note [n text]
  {:event/seq n :event/at 1 :event/source :user :event/type :knowledge/note-added
   :event/data {:resource/id (str "note:" n) :text text}})

(defn- event [n type data]
  {:event/seq n :event/at 1 :event/source :user :event/type type :event/data data})

(deftest queries-follow-transactions-and-resets
  (let [conn   (d/create-conn projection/schema)
        _      (posh/posh! conn)
        labels (posh/q '[:find ?l :where [_ :resource/label ?l]] conn)]
    (is (= #{} (set @labels)))
    (posh/transact! conn (projection/tx [(note 1 "a") (note 2 "b")]))
    (is (= #{["a"] ["b"]} (set @labels)))
    (d/reset-conn! conn (projection/replay projection/empty-db [(note 3 "c")]))
    (is (= #{["c"]} (set @labels)))
    (posh/transact! conn (projection/tx [(note 4 "d")]))
    (is (= #{["c"] ["d"]} (set @labels)))))

(deftest a-watched-resource-may-vanish-and-return
  (let [conn   (d/create-conn projection/schema)
        _      (posh/posh! conn)
        facts  (posh/q projection/facts-query conn "note:1")
        entity #(projection/facts->entity @facts)
        transact   #(posh/transact! conn (projection/tx [%]))]
    (is (= {} (entity)))
    (transact (note 1 "a"))
    (is (= "a" (:resource/label (entity))))
    (transact (event 2 :knowledge/tagged {:resource/id "note:1" :tag "x"}))
    (transact (event 3 :knowledge/tagged {:resource/id "note:1" :tag "y"}))
    (is (= #{"x" "y"} (:resource/tags (entity))))
    (transact (event 4 :knowledge/note-removed {:resource/id "note:1"}))
    (is (= {} (entity)))
    (transact (note 1 "b"))
    (is (= "b" (:resource/label (entity))))))
