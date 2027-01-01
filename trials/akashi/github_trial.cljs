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
  (expect (<= (median :again :cpu-ms) 50)
          (<= (median :again :blocked-ms) 20)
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
  (expect (<= (median :news :cpu-ms) 320)
          (<= (median :news :blocked-ms) 200)
          (= (max :news :events) 5)))

(deftrial what-stays-in-memory
  "What people said is on disk. For thousands of conversations it would be hundreds of megabytes."
  {:level :integration :tags #{:github :memory}}
  (given [dir   (world/folder)
          there (world/on-github dir {:repos 8 :issues 200 :pulls 200})]
    (world/ask-github)
    (world/ask-github))
  (perform
    (sample :with (gc))
    (repeat 10 (world/ask-github))
    (sample :later (gc))
    (world/forget-conversations dir)
    (sample :without (gc)))
  (cleanup (world/clean-up dir))
  (expect (<= (- (median :with :heap-mb) (median :without :heap-mb)) 5)
          ;; and there is no more of it with each sync
          (<= (- (median :later :heap-mb) (median :with :heap-mb)) 5)))
