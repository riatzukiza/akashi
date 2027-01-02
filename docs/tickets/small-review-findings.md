---
kind: chore
title: The small findings on pull request 14
state: draft
slug: small-review-findings
id: AK-015
tags: [bug, docs, tests]
---

# The small findings on pull request 14

Five findings that each take little, all still there at 7f060f3.

## Requirements

- The README names a version of Node that works. `zstdCompressSync` came with 22.15.0, and it says 22.13.
- `npm run dev` starts no app while it is stopping.
- A file that git told of comes back when Emacs, which took it over, closes it.
- Two tests fail when what they are about is broken.

## Acceptance criteria

- [ ] `package.json` has `engines` with the same version as the README.
- [ ] Ctrl-C right after Enter in `npm run dev` leaves no app behind.
- [ ] A test opens and closes a file in Emacs that only git tells of, and finds it on the graph.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)

## Tasks

- [ ] README and `engines`.
- [ ] `scripts/dev.mjs`: look at `stopping` in `launch`.
- [ ] `main/git.cljs`: what `shown-files` depends on leaves out Emacs, and the same parts are not compared again.
- [ ] `test/akashi/disk_test.cljs`, `unused-pages-go`: compare with a graph that was opened again.
- [ ] `test/akashi/git_test.cljs`, `the-watcher-tells-where-something-changed`: look at the result of the first wait.
- [ ] Answer the five threads on #14.
