---
kind: chore
title: Questions don't hold up the windows
state: draft
slug: api-stays-quick
id: AK-023
tags: [api, performance]
---

# Questions don't hold up the windows

The API answers in the main process, in which all windows wait meanwhile. So there have to be limits, and a trial that holds it to them.

## Requirements

- A trial asks the usual questions of a graph of 150,000 things, as `graph-trial/what-the-index-holds` has.
- It measures how long nothing else gets a turn.

## Acceptance criteria

- [ ] The trial runs in CI at the level `integration`, with a bound on `:blocked-ms`.
- [ ] A query that goes through everything is stopped at the limit that the API names, and the trial shows how far past it that can be.

## Dependencies

- [Ask the graph with GraphQL](graph-api.md): what is measured.

## Related tickets

- [Trials as large as a real graph](trials-at-full-size.md)

## Tasks

- [ ] The trial.
- [ ] Bounds, from what is measured and not from a wish.
