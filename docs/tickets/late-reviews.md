---
kind: chore
title: Review what nobody else has looked at
state: draft
slug: late-reviews
id: AK-017
tags: [review, security]
---

# Review what nobody else has looked at

Discord (#12) was merged with the note "Nobody else has reviewed this yet", as CodeRabbit had reached its limit. Neither did it review #7 to #10. Of those, #7 to #9 were read by Gemini, and #10 has the fixes for what that found: 31 problems in Emacs, the map and the recording of keys. Nothing on GitHub shows that anyone has read the fixes.

## Requirements

- Somebody, or an agent other than the author, reads `main/discord.cljs`, `main/messages.cljs` and the changes of #10.

## Acceptance criteria

- [ ] What was found is a ticket, or is said not to be a problem, with the reason.
- [ ] It is checked that no key, token or message text gets into the log or an error that is written down.

## Priorities and preferences

Discord first, as nothing of it was read. Then what #10 changed in `main/activity.cljs`, where a mistake costs most.

## Related tickets

- [Tests for what strangers can send in](threat-checks.md)
- [The log and the graph can be trusted](sound-foundation.md)

## Tasks

- [ ] Discord.
- [ ] The fixes to the recording of keys.
- [ ] The other fixes of #10.
