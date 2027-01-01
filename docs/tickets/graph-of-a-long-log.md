---
kind: chore
title: The graph of a long log can be made again
state: draft
slug: graph-of-a-long-log
id: AK-050
tags: [log, start, memory, bug]
---

# The graph of a long log can be made again

When the code that makes the graph changed, or `graph.db` is gone, the whole log is gone through in a process with at most 4 GB of
memory for its objects (`main/background.cljs`). A log of 800,000 events, which made a graph of 704,000 things and 1.75 million links, no longer fits.
Seen on 2027-01-01 with the stable Akashi: after 4 minutes the process did nothing but look for memory to free, with nothing written. It was stopped then, so how it would have ended is not known.
Until it is done there is only a part of the graph, of 60,000 things, and no timeline.

## Requirements

- A log of a million events can be made into a graph, on a computer with 16 GB.
- If it can't be done, the app says so and keeps the part that it has. It doesn't try the same in the main process, as `complete-graph!` does now.

## Acceptance criteria

- [ ] Deleting `graph.db` beside a log of that size ends with the whole graph.
- [ ] A trial holds the memory for each 100,000 events to a bound.

## Constraints

- Must: give what `projection/replay` gives.
- Not checked: whether a higher limit helps. Electron may not allow more than 4 GB for one process.

## Priorities and preferences

Before the next change to `projection.cljc`, `disk.cljs` or `vendor/`, as each of those makes everyone's graph anew.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)
- [A graph made in the background always ends up whole](graph-made-in-the-background.md)
- [Trials as large as a real graph](trials-at-full-size.md)

## Tasks

- [ ] Find out what takes the memory: the plain maps, the datoms, or the trees made of them.
- [ ] Make and write it in parts.
