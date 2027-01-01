---
kind: story
title: By links works at any size
state: draft
slug: by-links-at-any-size
id: AK-028
tags: [graph, layout]
---

# By links works at any size

As a [systems architect](../user-journeys/akashi-personas.md#systems-architect), I want to arrange a graph of any size by its links, so that I don't have to filter first to see how things hang together.

Above 10,000 things, a bundle counting as one, `force/too-much?` has it arranged by place, with a line that says so.

## Requirements

- Far from what you look at, more is folded, until the rest is few enough.
- Far is counted in links from what is selected, held or lit up. Without any of these, by how much hangs from something.
- How many is few enough follows from how fast this computer is.
- It says how much is folded. What you open stays open.

## Acceptance criteria

- [ ] 100,000 made-up things can be arranged by links, and the trial for it is within its bounds.
- [ ] Selecting something in a fold opens the way to it, and the rest stays about where it was.
- [ ] The same graph and focus give the same folds.

## Dependencies

- [Trials as large as a real graph](trials-at-full-size.md): what to hold it to.
- [Bundles keep to their own graph and size](bundles-and-their-layout.md): faults in what this builds on.

## Constraints

- Must: a window gets a turn at least every 12 ms or so while it works, as now.
- Must: problems and matches in a fold show on it.
- Should: use the folding that is there, and not add a second kind.

## Related tickets

- [The graph folds itself around what you look at](fold-around-the-focus.md)
- [One view of all that is open](global-view.md)

## Tasks

- [ ] Work out distance to the focus in `bundles.cljs`, with tests.
- [ ] Fold until it fits, in place of giving up.
- [ ] Measure a step, and choose the number from that.
- [ ] Say in the graph how much is folded.
