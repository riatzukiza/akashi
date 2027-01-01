---
kind: story
title: The graph as a list
state: draft
slug: graph-as-a-list
id: AK-048
tags: [accessibility, graph]
---

# The graph as a list

As someone who uses a [screen reader](../user-journeys/akashi-personas.md#screen-reader), I want the same graph as a list that I can go through, so that I can follow links without seeing them.

The graph is drawn on a canvas. Keys and screen readers don't get into it. Search results, problems and the links in the inspector are lists already.

## Requirements

- Beside each graph view there can be a list of what it shows, by kind or place, with the same filters and bundles.
- From a thing you can go to what it is linked to, by relation, and back.
- Everything a click on the graph does can be done there.
- Changes are told in few words.

## Acceptance criteria

- [ ] With the keyboard alone: find a pull request, go to a file it changes, and to what requires that.
- [ ] The same with Orca.
- [ ] With 100,000 things the list opens as quickly as the graph.

## Constraints

- Must: come from the same view as the drawing, so that they can't differ.

## Related tickets

- [By links works at any size](by-links-at-any-size.md) decides what is folded in both.
- [Usable without a mouse, and without seeing colors](usable-without-the-picture.md)

## Tasks

- [ ] The list, drawn only as far as it can be seen.
- [ ] Keys, and a line that says them.
- [ ] Try it with someone who uses a screen reader, if there is anyone who will.
