---
kind: story
title: A view of a clone
state: draft
slug: git-view
id: AK-036
tags: [git]
---

# A view of a clone

As a [senior developer](../user-journeys/akashi-personas.md#senior-developer), I want a view of a repository with its branches, worktrees and changes, and the graph around what I select, so that I can look through and commit my work there.

Clones, branches and commits are on the graph. What you can do is stage all, commit, fetch and switch, from the inspector.

## Requirements

- A window with the branches and worktrees, the history of the one chosen, and what isn't committed.
- Stage and unstage a file, and see its changes first.
- Beside it the graph around the commit or file selected: pull request, other files, who needs it.

## Acceptance criteria

- [ ] With changes in three files, commit two of them without leaving Akashi.
- [ ] A clone with 70,000 commits opens without a pause that is noticed.

## Constraints

- Must: every action is a command with a schema in `command.cljc`, and recorded.
- Must not: rebase, reset or force push. That is for a terminal, until someone asks.

## Related tickets

- [A view of pull requests and what they wait for](github-view.md)
- [See where two agents change the same thing](agents-in-each-others-way.md) needs worktrees too.
- [Many viewers open, each in its place](viewers-side-by-side.md)

## Tasks

- [ ] Commands to stage and unstage one file.
- [ ] The window.
- [ ] Changes that aren't committed, drawn by `renderer/diff.cljs`.
