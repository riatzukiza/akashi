---
kind: chore
title: Nothing is lost after a write that failed halfway
state: draft
slug: log-after-a-failed-write
id: AK-011
tags: [log, bug]
---

# Nothing is lost after a write that failed halfway

After a failure on the way to the disk, events can be in the journal and never in what Akashi knows. Two faults, both reproduced at 7f060f3, in `src/akashi/main/store.cljs`:

- `emit!` appends to the journal and then tracks. If tracking fails, the next event moves the position on. The one before is skipped, also after a restart.
- `append!` opens the journal again after a failed write. The session goes on reading the old one, which is closed: "Journal is closed".

## Requirements

- What is known never has a position beyond an event that it doesn't have.
- Listeners hear of each event once.
- A log that was handed out goes on working after the journal was opened again.

## Acceptance criteria

- [ ] A test lets tracking fail once after an append, writes another batch and restarts. Both are known, and the live graph is the same as a replay.
- [ ] A test lets a write fail and then goes back in time.

## Constraints

- Must: the journal stays what counts.
- Must not: cost more per event. See the trial `log-trial/recording`.

## Priorities and preferences

First of all. This is the only known fault that loses something without saying so.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)
- [A graph made in the background always ends up whole](graph-made-in-the-background.md)

## Tasks

- [ ] Catch up from the journal before tracking, when the last time failed.
- [ ] Have the log look up the open journal at each call.
- [ ] Write both tests.
- [ ] Answer the two threads on #14 (`store.cljs`).
