---
kind: chore
title: CI checks the tickets
state: draft
slug: ticket-check
id: AK-040
tags: [tickets, docs]
---

# CI checks the tickets

Nothing sees to it that tickets have what they should, or that links in the documentation lead anywhere.

## Requirements

- A script that fails when a ticket lacks a part of its frontmatter, has an id or slug that is taken or a slug other than its file name, or is closed without a reason.
- It also fails when an epic depends on something other than an epic or story, when dependencies go in a circle, and when a relative link in `docs/` or the README leads nowhere.

## Acceptance criteria

- [ ] `npm run check:docs` passes now, and fails with the file and line for each of these.
- [ ] It runs in the Test job.

## Related tickets

- [Tickets are things on the graph](tickets-on-the-graph.md)

## Tasks

- [ ] The script, without new dependencies.
- [ ] A step in `.github/workflows/checks.yml`.
