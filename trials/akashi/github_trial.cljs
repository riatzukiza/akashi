(ns akashi.github-trial
  "Syncing with GitHub, with answers that are made up."
  (:require [akashi.world :as world]
            [olympiad.dsl :refer [deftrial]]))

(deftrial nothing-new
  "A sync that finds nothing new."
  {:level :integration :tags #{:github :idle}}
  (given [dir   (world/folder)
          there (world/on-github dir {:repos 8 :issues 200 :pulls 200})]
    (world/counting-events)
    (world/ask-github))
  (perform
    (sample :again {:times 6 :warmup 2} (world/ask-github)))
  (cleanup (world/clean-up dir))
  (expect (<= (median :again :cpu-ms) 1100)
          (<= (median :again :blocked-ms) 500)
          (= (sum :again :events) 0)
          ;; thirteen for each repository
          (<= (median :again :queries) 104)))

(deftrial some-news
  "A few pull requests that changed."
  {:level :integration :tags #{:github}}
  (given [dir   (world/folder)
          there (world/on-github dir {:repos 8 :issues 200 :pulls 200})]
    (world/counting-events)
    (world/ask-github)
    (world/ask-github))
  (perform
    (repeat 4
      (world/comes-in there 5)
      (sample :news (world/ask-github))))
  (cleanup (world/clean-up dir))
  (expect (<= (median :news :cpu-ms) 1200)
          (<= (median :news :blocked-ms) 550)
          (= (max :news :events) 5)))
