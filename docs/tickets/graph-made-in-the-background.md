---
kind: chore
title: A graph made in the background always ends up whole
state: draft
slug: graph-made-in-the-background
id: AK-012
tags: [log, start, bug]
---

# A graph made in the background always ends up whole

When a long log is gone through in another process, six things can go wrong. They are in `main/core.cljs`, `disk.cljs`, `known.cljs`, `rebuild.cljs` and `session.cljs`:

- On a full disk the fallback has to write too. It fails as well, and you keep a part of the graph. (Read.)
- An empty graph isn't saved, so it never counts as done. (Reproduced.)
- `known/usable?` throws for a file that can't be opened, instead of saying no. (Reproduced.)
- "catch up" tells of its file before it made it, and reading a file that isn't there throws. (Reproduced, but not the race itself.)
- `complete!` puts in place a graph with events that are still waiting in line, which are then applied again. After see, remove, note, the result differs from a replay. (Reproduced with the projection.)
- Progress that comes in late turns "growing" on again. The timeline and saving then stay off until a restart. (Reproduced.)

## Requirements

- However it ends, the whole graph is shown, or it says why not and what to do.
- The graph is the same as one replay of the log.

## Acceptance criteria

- [ ] A test for each of the six that fails now.
- [ ] With a `graph.db` that can't be written, the app shows all of the graph and the timeline works.

## Constraints

- Must: windows go on responding meanwhile.
- Should: skip what the graph has by its position, and not by comparing.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)
- [Trials as large as a real graph](trials-at-full-size.md) has a log that is long enough.

## Tasks

- [ ] Give `complete!` the whole graph from memory when it can't be saved.
- [ ] Save an empty graph, without giving `projection/empty-db` a storage.
- [ ] Open the database within the `try`, and close it only if it opened.
- [ ] Tell of the file once it is there.
- [ ] Keep the position of the graph that is shown, and skip what is at or before it.
- [ ] Ignore progress after the end.
- [ ] Answer the six threads on #14.
