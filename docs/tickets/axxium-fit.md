---
kind: chore
title: Find out what Axxium can do for Akashi
state: draft
slug: axxium-fit
id: AK-044
tags: [policy, axxium]
---

# Find out what Axxium can do for Akashi

The vision note wants Axxium for policy, credentials and actors. Its README describes a server with PostgreSQL that keeps actors and sessions, and gives agents credentials that expire and can be taken back. Nothing was found in its code for a vault. What is built of the policy in its specs wasn't checked.

## Requirements

- An answer to each: can it run on one computer without a server to look after? What of policy, grants and credentials works today? What happens in Akashi when it is down?
- A proposal for what Akashi takes from it, and what it does itself until then.

## Acceptance criteria

- [ ] A note of a page or two in `docs/`, with what was tried.
- [ ] Stories for [People and agents may do what you allow](who-may-do-what.md), or the decision to wait.

## Constraints

- Must: Akashi goes on working for one person without an account anywhere.

## Related tickets

- [The log says who did it](actors-in-the-log.md) doesn't need to wait for this.

## Tasks

- [ ] Run it, make an agent, and check its credential from a small program.
- [ ] Write the note.
