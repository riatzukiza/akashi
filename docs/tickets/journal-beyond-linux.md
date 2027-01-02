---
kind: story
title: Akashi starts on macOS and Windows, or says that it won't
state: draft
slug: journal-beyond-linux
id: AK-018
tags: [platforms]
---

# Akashi starts on macOS and Windows, or says that it won't

As a [contributor](../user-journeys/akashi-personas.md#contributor), I want to know whether Akashi runs on my system before I build it, so that I don't end up with an error at the first start.

Clio throws when it has to make a folder durable on anything but Linux (`extern/js/fs.cljs`). Akashi makes its journal that way, so a first start fails there. The README doesn't say so. It wasn't tried.

## Requirements

- Either a journal can be made on macOS and Windows, or the README and the app say that Akashi is for Linux.

## Acceptance criteria

- [ ] On macOS, a first start works, or ends with a sentence that says why not.

## Blockers

The owner decided on 2027-01-01 to say so for now, which is the second. The second is small. The first takes a change in Clio, and CI on those systems to keep it working.

## Constraints

- Must not: leave out the guard. It is there because nothing would be certain to be on the disk.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)

## Tasks

- [ ] Decide.
- [ ] README, and a check at the start. Or a change in Clio, a new pin, and a CI job.
