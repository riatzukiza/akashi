---
kind: epic
title: The log and the graph can be trusted
state: draft
slug: sound-foundation
id: AK-001
tags: [log, storage]
---

# The log and the graph can be trusted

As a [senior developer](../user-journeys/akashi-personas.md#senior-developer), I want what Akashi has recorded to still be there and right after any failure, so that I can rely on what it shows me.

## Requirements

- No failure of a disk, a cache or a process loses an event, or leaves the graph different from what the log says.
- What a review of pull requests #13 and #14 found is fixed, or turned down with a reason.

## Acceptance criteria

- [ ] All tickets below are closed.
- [ ] No review thread of #13 and #14 is open.
- [ ] Each fault that could be reproduced has a test that failed before its fix.

## Dependencies

It is done when these stories are:

- [Akashi starts on macOS and Windows, or says that it won't](journal-beyond-linux.md): whether and how a log can be made on other systems.
- [PDFs on GitHub open in Documents](pdfs-on-github.md): what is left of pull request #13.

## Constraints

- Must: an existing journal stays readable, and is never rewritten for a fix.
- Should: start no slower than the trial `app-trial/a-day-with-it` allows.

## Related tickets

The chores that belong to this epic:

- [Nothing is lost after a write that failed halfway](log-after-a-failed-write.md)
- [A graph made in the background always ends up whole](graph-made-in-the-background.md)
- [Saving never takes pages from an earlier graph](saved-tree-keeps-its-pages.md)
- [Bundles keep to their own graph and size](bundles-and-their-layout.md)
- [The small findings on pull request 14](small-review-findings.md)
- [Three small faults of the map of workspaces](map-of-workspaces-leftovers.md)
- [Review what nobody else has looked at](late-reviews.md)
- [The graph of a long log can be made again](graph-of-a-long-log.md)
