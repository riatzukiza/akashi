---
kind: story
title: Put a workspace back as it was at a moment
state: draft
slug: workspace-as-it-was
id: AK-033
tags: [i3, time]
---

# Put a workspace back as it was at a moment

As an [emacser](../user-journeys/akashi-personas.md#emacser), I want to go back in time and put my windows back as they were, so that I don't have to remember a workspace before I mess it up.

The graph has the layout of every workspace at any moment (`:desktop/layout`), with sizes in steps of five percent. What can be put back is only what you saved with the disk icon.

## Requirements

- "Put it back as it was" on a workspace, while you look at the past.

## Acceptance criteria

- [ ] Close a split, go back an hour, put it back: what is still open is where it was.
- [ ] It says which windows are gone.

## Constraints

- Must: ask first when it moves windows of other workspaces.
- Must not: start programs. That is another story.

## Related tickets

- [Akashi comes back as you left it](everything-comes-back.md)
- [Three small faults of the map of workspaces](map-of-workspaces-leftovers.md)

## Tasks

- [ ] Turn a layout from the graph into what `desktop/gather` takes, with a test.
- [ ] The button and the question.
