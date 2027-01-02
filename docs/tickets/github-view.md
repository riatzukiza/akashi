---
kind: story
title: A view of pull requests and what they wait for
state: draft
slug: github-view
id: AK-035
tags: [github]
---

# A view of pull requests and what they wait for

As a [maintainer](../user-journeys/akashi-personas.md#maintainer), I want a list of all open pull requests by what they wait for, so that I see in one place what I have to do and what can go in.

Akashi works out what each waits for. To see it you have to write a rule or select one after the other.

## Requirements

- A window with the open pull requests of all repositories, in groups: yours to act on, for you to review, ready, waiting for others.
- Stacks are shown as such.
- Workflow runs that failed or are running, and runners that are busy.
- Beside it the graph around the one selected, and its conversation.

## Acceptance criteria

- [ ] The groups agree with `:github/waits-for` of each.
- [ ] It also works in the past.
- [ ] Opening it asks nothing extra of GitHub.

## Constraints

- Must not: write to GitHub. Merging and answering stay there.

## Related tickets

- [A view of a clone](git-view.md)
- [Many viewers open, each in its place](viewers-side-by-side.md)

## Tasks

- [ ] A view in `main/views.cljs`, from `health.cljc` and what is on the graph.
- [ ] The window.
- [ ] Which runner a run is on, if GitHub's list of jobs can be had without a request for each run.
