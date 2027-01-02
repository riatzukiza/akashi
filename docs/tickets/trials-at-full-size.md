---
kind: chore
title: Trials as large as a real graph
state: draft
slug: trials-at-full-size
id: AK-030
tags: [olympiad, performance]
---

# Trials as large as a real graph

The trials go up to 6,000 events and a scene of 6,000 things. Real logs are hundreds of megabytes, and what hurts only shows at that size.

## Requirements

- A start with a log over 8 MB, without a saved graph, which goes through the other process.
- Folding and arranging 100,000 things, by place and by links.
- How long a frame takes while you move such a graph, on the screen that nobody sees.

## Acceptance criteria

- [ ] Each has bounds that come from measuring on two computers, and a line that says from where.
- [ ] The whole run stays within the ten minutes of its CI job, or the large ones have a tag and run on demand.

## Constraints

- Must: made-up data that is the same each time. Nothing from a real log.
- Should: compare two measurements where that is possible, and not with a number of seconds.

## Related tickets

- [By links works at any size](by-links-at-any-size.md)
- [A graph made in the background always ends up whole](graph-made-in-the-background.md)
- [Questions don't hold up the windows](api-stays-quick.md)

## Tasks

- [ ] Make a long log quickly in `trials/akashi/world.cljs`.
- [ ] The three trials.
- [ ] Save a baseline per computer, and describe how to compare.
