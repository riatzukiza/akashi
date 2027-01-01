---
kind: epic
title: The graph folds itself around what you look at
state: draft
slug: fold-around-the-focus
id: AK-004
tags: [graph, layout]
---

# The graph folds itself around what you look at

As a [systems architect](../user-journeys/akashi-personas.md#systems-architect), I want the graph to fold what is far from my focus until the rest fits, so that every layout works however much there is.

## Requirements

- Every layout can be used with any number of things. None is refused.
- What is selected, held in an inspector or lit up decides what stays open.
- One view is about all that is open anywhere in Akashi.

## Acceptance criteria

- [ ] The full graph of the stable Akashi can be shown by links.
- [ ] The trials at full size pass.

## Dependencies

It is done when these stories are:

- [By links works at any size](by-links-at-any-size.md): folding by focus.
- [One view of all that is open](global-view.md): the focus that all views have together.

## Constraints

- Must: a problem, a match or a selection inside a bundle still shows on it.
- Should: nothing that you opened yourself folds without being asked.

## Related tickets

- [Trials as large as a real graph](trials-at-full-size.md) says what "fits" is.
- [Bundles keep to their own graph and size](bundles-and-their-layout.md) fixes the faults that are in folding now.
