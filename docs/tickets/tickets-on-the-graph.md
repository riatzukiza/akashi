---
kind: story
title: Tickets are things on the graph
state: draft
slug: tickets-on-the-graph
id: AK-038
tags: [tickets, markdown, github]
---

# Tickets are things on the graph

As a [maintainer](../user-journeys/akashi-personas.md#maintainer), I want tickets read from Markdown files and from GitHub, so that what depends on what is on the graph.

## Requirements

- A Markdown file with the frontmatter of a ticket is a ticket: kind, title, state, slug, id and tags.
- So is an issue on GitHub. What its labels say of kind and state can be set.
- A link under "Dependencies" means "depends on", and one under "Related tickets" means "related to".
- The same ticket in two places can be linked as the same.

## Acceptance criteria

- [ ] All files in `docs/tickets/` are on the graph as tickets, with the dependencies they name.
- [ ] A rule finds the open ones that nothing holds up.
- [ ] A file that isn't quite right is still there, and says what is wrong with it.

## Constraints

- Must: a ticket says where it is kept.
- Should: the file stays a file on the graph. Whether the ticket is a second thing or the same is to be worked out first.

## Related tickets

- [CI checks the tickets](ticket-check.md) has the same rules. They should be one piece of code.
- [Tickets on a board and on the graph](tickets-in-akashi.md)

## Tasks

- [ ] Read frontmatter and sections in `main/markdown.cljs`.
- [ ] Kind `:ticket`, relations, a rule `ready`, an example.
- [ ] A problem for dependencies that go in a circle.
