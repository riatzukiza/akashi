---
kind: chore
title: Saving never takes pages from an earlier graph
state: draft
slug: saved-tree-keeps-its-pages
id: AK-013
tags: [storage, bug]
---

# Saving never takes pages from an earlier graph

Two faults in the copy of DataScript in `vendor/`. Both were found by reading, not reproduced:

- `datascript/storage.cljs`: if packing a page fails, the pages before it are lost, but are already marked as saved. A next save then points to pages that aren't there.
- `me/tonsky/persistent_sorted_set.cljs`: saving a graph that was made from a checkpoint marks the parts they share. The checkpoint itself has no storage, so once memory is tidied up it can't be read any more.

## Requirements

- A save that fails can be done again, and is then whole.
- A graph that wasn't saved stays readable after another one was that shares parts with it.

## Acceptance criteria

- [ ] A test in which packing the third page fails once, and the save after that can be opened and read in full.
- [ ] A test that saves a graph made from a checkpoint, runs the garbage collector, and reads the checkpoint.

## Constraints

- Must: what changes is listed in `vendor/README.md`, as updates are taken over by hand.
- Should: a save writes no more pages than now.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)

## Tasks

- [ ] Reproduce each. If one can't happen, say why in its thread on #14 and close this for it.
- [ ] Fix, or keep graphs made from checkpoints away from the disk.
