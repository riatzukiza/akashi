---
kind: chore
title: Tests for what strangers can send in
state: draft
slug: threat-checks
id: AK-047
tags: [security, tests]
---

# Tests for what strangers can send in

Repositories, issues, messages, web pages and PDFs are written by others. Much is guarded: addresses on your own network, symlinks, links that run programs, who may call the main process. The tests for that are spread out, and some of it has none.

## Requirements

- A list of each way in, what it may do at most, and the test that shows it.
- Arguments of events from windows are checked, and not only their names as now (`from-windows` in `main/session.cljs`).

## Acceptance criteria

- [ ] A repository with symlinks that lead out, a Markdown file with a script, a PDF with a script, a page that redirects to this machine, and a commit subject of a megabyte: each has a test.
- [ ] An event with arguments of the wrong form is refused, and the app goes on.

## Constraints

- Should: each test is where the code it is about is tested. The list only points there.

## Related tickets

- [Review what nobody else has looked at](late-reviews.md)
- [Ask the graph with GraphQL](graph-api.md) and [How a browser talks to Akashi](browser-bridge.md) are new ways in, and belong on the list.
- [People and agents may do what you allow](who-may-do-what.md)

## Tasks

- [ ] The list, in `docs/`.
- [ ] Schemas for events, as commands have.
- [ ] The tests that are missing.
