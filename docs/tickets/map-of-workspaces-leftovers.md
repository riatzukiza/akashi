---
kind: chore
title: Three small faults of the map of workspaces
state: draft
slug: map-of-workspaces-leftovers
id: AK-016
tags: [i3, bug]
---

# Three small faults of the map of workspaces

From the review of pull request #6, and still there:

- In the past, containers go by the name of their workspace and where they are in it. Workspaces "a" and "a/0" can give the same id (`desktop.cljc`, `tree`; reproduced).
- A plain click counts as moving the graph, so it no longer follows the window it is about (`renderer/graph.cljs`, `:on-pointer-down`).
- Frames about which nothing is known count for the eight graphs there may be, though they show none (`renderer/zoom.cljs`, `arrange`).

## Requirements

- Each container in the past has an id of its own.
- A graph goes on following its window until you move it.
- Only frames that show a graph count for the eight.

## Acceptance criteria

- [ ] `desktop_test` has the two workspaces, with different ids.
- [ ] After a click on a thing, going to another window still moves the graph there.
- [ ] `zoom_test` has a live workspace among eight large remembered ones, and the live one gets a graph.

## Related tickets

- [Many viewers open, each in its place](viewers-side-by-side.md)
- [The log and the graph can be trusted](sound-foundation.md)

## Tasks

- [ ] Ids that can't be the same.
- [ ] Tell a click from a drag.
- [ ] Tell `arrange` which frames can have a graph.
