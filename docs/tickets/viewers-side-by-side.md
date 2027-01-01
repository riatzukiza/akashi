---
kind: epic
title: Many viewers open, each in its place
state: draft
slug: viewers-side-by-side
id: AK-006
tags: [viewers, documents, git, github, i3]
---

# Many viewers open, each in its place

As a [maintainer](../user-journeys/akashi-personas.md#maintainer), I want several documents, clones and pull requests open beside each other, each with the part of the graph it is about, so that I can compare them and go from one to the other.

## Requirements

- There can be several of every viewer.
- Git and GitHub have a viewer that starts from a part of the graph.
- New windows land where you would have put them.

## Acceptance criteria

- [ ] Two documents, the history of a clone and a list of pull requests are open at once, each in a window of its own.
- [ ] A click in one can open what it points to in the right other one.

## Dependencies

It is done when these stories are:

- [Several documents open at once](many-documents.md): the first viewer that there can be several of, and how others are to do it.
- [A view of pull requests and what they wait for](github-view.md): pull requests, and what they wait for.
- [A view of a clone](git-view.md): local clones.
- [New windows open where they belong](new-windows-have-a-place.md): where all those windows go.

## Constraints

- Must: windows hold no data of their own, as now. The main process works out what they show.

## Related tickets

- [Akashi comes back as you left it](everything-comes-back.md) makes them come back.
- [Three small faults of the map of workspaces](map-of-workspaces-leftovers.md)
