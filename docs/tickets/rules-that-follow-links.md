---
kind: chore
title: Rules that follow links answer on a large graph
state: draft
slug: rules-that-follow-links
id: AK-051
tags: [rules, performance]
---

# Rules that follow links answer on a large graph

`near`, `close`, `inside`, `needs`, `needed-by` and `link` are among the first rules that a graph view offers. On a graph with 1.75 million links
they don't finish within 3 seconds, and a graph view stops them after one. Of the first 30 examples in `graphs/examples`, 15 were stopped
(tried on 2027-01-01 through the API). Each has DataScript go through all links.

## Requirements

- Rules that start from something known, such as `?selected`, go by the index.

## Acceptance criteria

- [ ] "Around the selection", "All that needs the selection" and "All inside the selection" answer within a second on a graph of that size.
- [ ] They find the same as now on a small one.

## Priorities and preferences

`close` already goes by the index with `$from` and `$to`, after a first step that doesn't. The field `reach` of the API walks the index alone,
and answers at once. A rule could call the same function.

## Related tickets

- [Ask the graph with GraphQL](graph-api.md)
- [Questions don't hold up the windows](api-stays-quick.md)
- [Trials as large as a real graph](trials-at-full-size.md)

## Tasks

- [ ] Walk the index in `near`, `inside`, `needs` and `needed-by` once an end is known.
- [ ] Say beside a rule when it has no known end, and what to do instead.
