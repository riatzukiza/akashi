# Tickets

A ticket is a document about a unit of work, with some data to keep track of it. It is a file here or an
issue or pull request on GitHub. The rules come from the note
[Storyboard and tickets](../notes/storyboard-and-tickets.md); what that left open is filled in here and
marked *proposed*. The [storyboard](../user-journeys/akashi-epics-stories-storyboard.md) lists them by epic, and
the [roadmap](../user-journeys/akashi-implementation-roadmap.md) says in which order.

## Kinds

| Kind | What it is | A ticket of its own |
|---|---|---|
| epic | a larger need, told like a story and broken into several | always. Depends only on epics and stories |
| story | what a user needs, in a small slice that can be tested | always |
| chore | work that no user would ask for, but that the project needs | always |
| feature | something that is delivered to fulfil a story | if it is large. Then with requirements of its own |
| task | something to do for a story or chore | rarely: mostly a checkbox in its ticket |

## Frontmatter

```yaml
kind: story
title: The log says who did it
state: draft
slug: actors-in-the-log     # the name of the file, without .md
id: AK-045                  # the next number that is free; never used again for another
tags: [log, actors]
```

- `draft`: being written, nobody should start. `open`: agreed on. `closed`: with a `reason`, one of
  `done`, `superseded`, `duplicate`, `stale`, `rejected`.
- *Proposed:* the owner opens tickets. Agents may draft them, and close those whose work was merged.
- *Proposed:* `superseded` and `duplicate` name the other ticket in its first paragraph.
- *Proposed:* a ticket lives in one place. If it becomes an issue, its file is closed as `superseded` with a link.

## Sections

Leave out what would be empty, except for the first three.

1. **What it is for.** For an epic or story: "As a …, I want …, so that …", with a link to the
   [persona](../user-journeys/akashi-personas.md).
2. **Requirements:** what the work has to fulfil.
3. **Acceptance criteria:** what will be checked to decide whether it is done. Each can be answered with yes or no.
4. **Dependencies:** tickets that have to be done before this can start, and why. An epic lists the stories that complete it.
5. **Blockers:** what keeps it from being done as written. Talk about it in comments first, and write it here once it stays.
6. **Constraints:** what must and should be true, and what must not change. How much memory, time, space?
7. **Priorities and preferences:** details of the design, with the reasons.
8. **Related tickets.**
9. **Tasks,** as checkboxes.

## When something is done

*Proposed*, as the note says there is a general definition but not what it is. A ticket can add to it.

- Its acceptance criteria are met, and somebody has seen it work in the running app.
- There are tests for it, and all tests pass in one process. What could become slow has a trial.
- The checks on the pull request pass, and a person has reviewed it.
- The README says how it works, if a user would notice it.
- It reads and writes logs from before, or the ticket says why it doesn't.
