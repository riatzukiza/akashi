---
kind: epic
title: Tickets on a board and on the graph
state: draft
slug: tickets-in-akashi
id: AK-007
tags: [tickets]
---

# Tickets on a board and on the graph

As a [maintainer](../user-journeys/akashi-personas.md#maintainer), I want the tickets of a project on a board and on the graph, wherever they are kept, so that I see what can be started and what holds it up.

## Requirements

- Tickets look the same whether they are Markdown files or issues on GitHub. Where one comes from can be seen, but makes no difference.
- Dependencies between tickets are links on the graph.

## Acceptance criteria

- [ ] The tickets in `docs/tickets/` of Akashi itself show on the board, each with its state.
- [ ] Selecting one lights up what it waits for.

## Dependencies

It is done when these stories are:

- [Tickets are things on the graph](tickets-on-the-graph.md): reading them.
- [A board of tickets](ticket-board.md): seeing and changing them.

## Related tickets

- [CI checks the tickets](ticket-check.md) keeps the files in a form that can be read.
