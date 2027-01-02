# Inbox

Text put here is dealt with later. Files are mostly called after when they were written,
`YYYY.MM.DD.hh.mm.ss.md`; some have a name already. The rules come from the note
[Inbox protocol](../notes/inbox-protocol.md). What that left open is filled in here and marked *proposed*.

## Sorting

1. Commit what is new in the inbox as it is, so that nothing of it can get lost.
2. Give each note its frontmatter:

   ```yaml
   slug: user-experience-vision   # what it is about, and the name of its file from now on
   id: 2027.01.01.14.26.38        # when it was written; never changes, whatever the slug does
   kind: vision
   ```

3. Move it to `docs/notes/<slug>.md` and commit that. The text stays as it was written.
4. *Proposed:* work it into what it is about, and link both ways. One note is about one thing, so split
   one that is about several, and have each part link to where it came from.

   | A note that… | goes into |
   |---|---|
   | asks for something | [tickets](../tickets/README.md), as drafts |
   | says how we work | the rules for it, such as this file, or [AGENTS.md](../../AGENTS.md) |
   | is about who Akashi is for | the [personas](../user-journeys/akashi-personas.md) |
   | is none of these | stays a note, linked from the notes it has to do with |

5. *Proposed:* what is unclear becomes a question to who wrote it, and not a guess that reads like a decision.

*Proposed* kinds: `vision` (what Akashi should be), `brief` (what somebody is to make), `process` (how we work),
`objectives` (what is to be done now), `question`, and `idea`.

An empty file stays in the inbox: somebody may be about to write in it. One that is open in an
editor is committed as it is on disk. Say so, as there may be more that wasn't saved.
