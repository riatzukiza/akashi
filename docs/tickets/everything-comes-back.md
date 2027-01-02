---
kind: epic
title: Akashi comes back as you left it
state: draft
slug: everything-comes-back
id: AK-005
tags: [state, restart]
---

# Akashi comes back as you left it

As a [senior developer](../user-journeys/akashi-personas.md#senior-developer), I want all windows, views and filters to come back after a restart, so that I go on where I was.

## Requirements

- After a restart everything that was open is open, and shows the same.
- The state of Akashi itself can be seen on the graph, as the vision note asks.

## Acceptance criteria

- [ ] Close Akashi with four panels in windows of their own, two graphs with rules and a document open. Start it. All of it is there.

## Dependencies

It is done when these stories are:

- [Windows come back after a restart](what-you-had-open-comes-back.md): windows, cameras and the document you read.
- [Akashi is on its own graph](akashi-on-its-own-graph.md): the same as facts.
- [Put a workspace back as it was at a moment](workspace-as-it-was.md): other programs too, as far as i3 can.

## Blockers

The vision note wants "everything" of the state in the graph. The code leaves it out of the log on purpose: it is "how you look at things, not
something that happened". The owner decided on 2027-01-01: small files first, the graph later. Only [Akashi is on its own graph](akashi-on-its-own-graph.md) waits for that.
