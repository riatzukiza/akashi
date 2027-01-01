(ns akashi.git-trial
  "Looking at clones, which goes on every few seconds."
  (:require [akashi.world :as world]
            [olympiad.dsl :refer [deftrial]]))

(deftrial nothing-new
  "Where nothing happened for a while nobody is asked, however long the history is."
  {:level :integration :tags #{:git :idle}}
  (given [dir   (world/folder)
          repos (world/clones dir {:repos 12 :commits 1500})]
    (world/counting-programs)
    (world/counting-events)
    (world/ask-git)
    (world/ask-git)
    (world/later 125000)
    (world/ask-git))
  (perform
    (sample :again {:times 15 :warmup 3} (world/ask-git)))
  (cleanup (world/clean-up dir))
  (expect (<= (median :again :cpu-ms) 5)
          (<= (median :again :blocked-ms) 5)
          (<= (median :again :programs) 0)
          (= (sum :again :events) 0)))

(deftrial one-commit
  "One commit is found by asking about that clone, and is all that is recorded."
  {:level :integration :tags #{:git}}
  (given [dir   (world/folder)
          repos (world/clones dir {:repos 12 :commits 1500})]
    (world/counting-programs)
    (world/counting-events)
    (world/ask-git)
    (world/ask-git)
    (world/later 125000)
    (world/ask-git))
  (perform
    (repeat 8
      (world/commit repos)
      (sample :commit (world/ask-git))))
  (cleanup (world/clean-up dir))
  (expect (<= (median :commit :cpu-ms) 200)
          (<= (median :commit :blocked-ms) 140)
          (<= (max :commit :programs) 20)
          (<= (max :commit :events) 12)))

(deftrial first-look
  "All of the history of some clones, when their folder is added."
  {:level :integration :tags #{:git :start}}
  (given [dir   (world/folder)
          repos (world/clones dir {:repos 6 :commits 2000})])
  (perform (sample :first (world/ask-git)))
  (cleanup (world/clean-up dir))
  (expect (<= (median :first :wall-ms) 3500)))

(deftrial what-history-holds
  "A hundred thousand commits are not unusual, and each is asked about again and again."
  {:level :integration :tags #{:git :memory}}
  (given [dir   (world/folder)
          repos (world/clones dir {:repos 4 :commits 4000})]
    (world/ask-git)
    (world/ask-git))
  (perform
    (sample :with (gc))
    (world/forget-git)
    (sample :without (gc)))
  (cleanup (world/clean-up dir))
  (expect (<= (- (median :with :heap-mb) (median :without :heap-mb)) 15)))
