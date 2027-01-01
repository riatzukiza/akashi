---
kind: story
title: Akashi is on its own graph
state: draft
slug: akashi-on-its-own-graph
id: AK-032
tags: [state, graph]
---

# Akashi is on its own graph

As an [agent](../user-journeys/akashi-personas.md#agent), I want the windows, views and filters of Akashi on the graph, so that I can find out what the user is looking at and point them to it.

## Requirements

- Graph views, inspectors and windows are things, linked to what they show and to the window in i3.
- Going back in time shows what was open then.

## Acceptance criteria

- [ ] A rule finds all that is shown in any view.
- [ ] An hour of ordinary use adds no more than some hundred events.

## Dependencies

- [Windows come back after a restart](what-you-had-open-comes-back.md): a list of what there is to keep.

## Blockers

The owner has to decide whether how you look at things belongs in the log. If so, also whether the log or the small files count when they differ.

## Constraints

- Must not: record every move of a camera or click. Only what stayed for a while, like windows after 10 seconds.
- Must not: have Akashi's own things in the way. They are hidden unless asked for.

## Related tickets

- [Akashi comes back as you left it](everything-comes-back.md)
- [One view of all that is open](global-view.md) needs the same, but only for now.

## Tasks

- [ ] Write down the choice, and why.
- [ ] Kinds and an adapter that reports the session.
