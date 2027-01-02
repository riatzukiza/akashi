---
kind: chore
title: Bundles keep to their own graph and size
state: draft
slug: bundles-and-their-layout
id: AK-014
tags: [graph, layout, bug]
---

# Bundles keep to their own graph and size

Three faults in `renderer/graph.cljs`, found by reading:

- A bundle that grows while the layout by links is at work gets its old size back at the end (`settle!`).
- Graphs share the last folding, and `bundles/gather` changes that in place. A thing selected in one graph can then not light up its bundle (`folded-for`).
- The Layout window brings a layout of its own, but its scene is folded all the same. A bundle then has no place (`as-drawn`).

## Requirements

- What one graph does never changes another.
- Each thing that is drawn has a place and its present size.

## Acceptance criteria

- [ ] Tests for `force` and `bundles` that show the first two, as far as that goes without a window.
- [ ] With 500 pages of one site, the Layout window draws everything where its layout says.

## Constraints

- Must not: fold everything again on each change. That is why it is done in place.

## Related tickets

- [By links works at any size](by-links-at-any-size.md) builds on this.
- [The log and the graph can be trusted](sound-foundation.md)

## Tasks

- [ ] Use `force/resized` when a run is done.
- [ ] Give each canvas maps of its own, or make new ones when they are shared.
- [ ] Leave a scene alone that comes with a layout.
- [ ] Answer the three threads on #14.
