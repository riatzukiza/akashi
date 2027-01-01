---
kind: story
title: A stable Akashi runs from the moment i3 starts
state: draft
slug: stable-beside-dev
id: AK-020
tags: [service, i3]
---

# A stable Akashi runs from the moment i3 starts

As an [orchestrator](../user-journeys/akashi-personas.md#orchestrator), I want a built version of Akashi to start with i3 and keep running, so that the graph is there while I change Akashi itself.

Built on the branch `stable-daemon`, and not yet reviewed. What is ticked was seen to work on 2027-01-01.

## Requirements

- It is a release build of a commit that was chosen, in a folder apart from the checkout.
- It has a data folder of its own, and so a log of its own.
- It runs at the same time as the development app under pm2.
- It comes back after a crash, and saves the graph when it is stopped.
- Going back to the version before is one command.

## Acceptance criteria

- [ ] After logging in to i3 it runs, without a window in the way.
- [ ] `pm2 restart akashi-dev` and a change in the checkout leave it alone, and the other way around.
- [ ] Installing a new version and going back both keep the log. Seen for installing.

## Constraints

- Must: never share a data folder with another Akashi. Two writers would mix up the log.
- Must: wait for the graph to be saved before it is ended.
- Should: not ask GitHub twice as much. Both ask with the same login, and share its limits.
- Should: only one of the two records keys, if any.

## Related tickets

- [A stable Akashi that people and agents can ask](stable-service.md)
- [Ask the graph with GraphQL](graph-api.md)

## Tasks

- [x] Build and install a commit.
- [x] A service that starts with the desktop session and has its display.
- [ ] Run both for a day, and look at memory, processor use and the limits of GitHub.
- [x] Describe it in the README.
