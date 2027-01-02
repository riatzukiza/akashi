---
kind: story
title: A board of tickets
state: draft
slug: ticket-board
id: AK-039
tags: [tickets]
---

# A board of tickets

As a [maintainer](../user-journeys/akashi-personas.md#maintainer), I want a board with the tickets by state, beside the graph of what they wait for, so that I can choose what to do next and say so there.

## Requirements

- Columns for draft, open and closed, and within those by epic or tag.
- On each card what holds it up.
- Changing the state of one in a Markdown file changes the file. Closing asks for the reason: done, superseded, duplicate, stale or rejected.

## Acceptance criteria

- [ ] Moving a card from draft to open changes one line of the file, and git shows just that.
- [ ] A file that changed meanwhile isn't written over.
- [ ] Issues on GitHub can be seen on the board, and opened in the browser to be changed.

## Dependencies

- [Tickets are things on the graph](tickets-on-the-graph.md): what it shows.

## Blockers

Akashi promises never to change anything on GitHub. Moving the card of an issue would. Until the owner decides otherwise it doesn't.

## Related tickets

- [Tickets on a board and on the graph](tickets-in-akashi.md)

## Tasks

- [ ] The window, with the same graph controls as the others.
- [ ] A command that changes frontmatter and leaves the rest of the file as it is.
