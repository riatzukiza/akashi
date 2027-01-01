---
kind: story
title: See where two agents change the same thing
state: draft
slug: agents-in-each-others-way
id: AK-025
tags: [agents, git]
---

# See where two agents change the same thing

As a [tech lead](../user-journeys/akashi-personas.md#tech-lead), I want to see that two agents are changing the same file before they both open a pull request, so that I can stop one in time.

## Requirements

- Worktrees of one repository are linked to it, and the same file in each of them counts as the same.
- A file with changes in two worktrees or on two open branches is a problem with a cause that names both.

## Acceptance criteria

- [ ] Changing one file in two worktrees of a repository gives one problem that leads to both.
- [ ] It goes when one of them is committed and merged, or undone.

## Dependencies

- [Agent sessions on the graph](agent-sessions.md): to name the agent. Without it, only the worktree can be named.

## Constraints

- Should: be amber and not red. It may be on purpose.

## Related tickets

- [See what agents and programs are doing](agents-and-programs-at-work.md)

## Tasks

- [ ] Tell worktrees of one repository from separate clones in `main/git.cljs`.
- [ ] A rule in `health.cljc`, with tests.
