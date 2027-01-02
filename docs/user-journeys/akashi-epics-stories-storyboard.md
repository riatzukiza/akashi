# Epics and their stories

An index of the tickets in [`docs/tickets/`](../tickets/), drafted on 2027-01-01 at commit `7f060f3`. The tickets say what is wanted, when it is
done and what holds it up. This only says which there are. What comes when is in the [roadmap](akashi-implementation-roadmap.md), and what
exists is in the [feature map](akashi-feature-map-and-existing.md). All are drafts until the owner has read them. The state of each is in its file, not here.

Epics are in the order of their ids, which says nothing about what comes first.

## AK-001: [The log and the graph can be trusted](../tickets/sound-foundation.md)

- AK-018 story: [Akashi starts on macOS and Windows, or says that it won't](../tickets/journal-beyond-linux.md)
- AK-019 story: [PDFs on GitHub open in Documents](../tickets/pdfs-on-github.md)
- AK-011 chore: [Nothing is lost after a write that failed halfway](../tickets/log-after-a-failed-write.md)
- AK-012 chore: [A graph made in the background always ends up whole](../tickets/graph-made-in-the-background.md)
- AK-013 chore: [Saving never takes pages from an earlier graph](../tickets/saved-tree-keeps-its-pages.md)
- AK-014 chore: [Bundles keep to their own graph and size](../tickets/bundles-and-their-layout.md)
- AK-015 chore: [The small findings on pull request 14](../tickets/small-review-findings.md)
- AK-016 chore: [Three small faults of the map of workspaces](../tickets/map-of-workspaces-leftovers.md)
- AK-017 chore: [Review what nobody else has looked at](../tickets/late-reviews.md)
- AK-050 chore: [The graph of a long log can be made again](../tickets/graph-of-a-long-log.md)

## AK-002: [A stable Akashi that people and agents can ask](../tickets/stable-service.md)

- AK-020 story: [A stable Akashi runs from the moment i3 starts](../tickets/stable-beside-dev.md)
- AK-021 story: [Ask the graph with GraphQL](../tickets/graph-api.md)
- AK-022 story: [Agents know how to use the graph](../tickets/agent-skills.md)
- AK-023 chore: [Questions don't hold up the windows](../tickets/api-stays-quick.md)
- AK-051 chore: [Rules that follow links answer on a large graph](../tickets/rules-that-follow-links.md)

## AK-003: [See what agents and programs are doing](../tickets/agents-and-programs-at-work.md)

- AK-024 story: [Agent sessions on the graph](../tickets/agent-sessions.md)
- AK-052 story: [An agent walks you through something](../tickets/agent-walkthroughs.md)
- AK-025 story: [See where two agents change the same thing](../tickets/agents-in-each-others-way.md)
- AK-026 story: [A view of processes](../tickets/process-view.md)
- AK-027 story: [Ports and connections on the graph](../tickets/network-on-the-graph.md)

## AK-004: [The graph folds itself around what you look at](../tickets/fold-around-the-focus.md)

- AK-028 story: [By links works at any size](../tickets/by-links-at-any-size.md)
- AK-029 story: [One view of all that is open](../tickets/global-view.md)
- AK-030 chore: [Trials as large as a real graph](../tickets/trials-at-full-size.md)

## AK-005: [Akashi comes back as you left it](../tickets/everything-comes-back.md)

- AK-031 story: [Windows come back after a restart](../tickets/what-you-had-open-comes-back.md)
- AK-032 story: [Akashi is on its own graph](../tickets/akashi-on-its-own-graph.md)
- AK-033 story: [Put a workspace back as it was at a moment](../tickets/workspace-as-it-was.md)

## AK-006: [Many viewers open, each in its place](../tickets/viewers-side-by-side.md)

- AK-034 story: [Several documents open at once](../tickets/many-documents.md)
- AK-035 story: [A view of pull requests and what they wait for](../tickets/github-view.md)
- AK-036 story: [A view of a clone](../tickets/git-view.md)
- AK-037 story: [New windows open where they belong](../tickets/new-windows-have-a-place.md)

## AK-007: [Tickets on a board and on the graph](../tickets/tickets-in-akashi.md)

- AK-038 story: [Tickets are things on the graph](../tickets/tickets-on-the-graph.md)
- AK-039 story: [A board of tickets](../tickets/ticket-board.md)
- AK-040 chore: [CI checks the tickets](../tickets/ticket-check.md)

## AK-008: [The browser in the graph](../tickets/browser-in-the-graph.md)

- AK-042 story: [Open tabs, and how you got to them](../tickets/browser-tabs.md)
- AK-043 story: [Pages you visit are linked to what they point at](../tickets/pages-link-to-things.md)
- AK-041 chore: [How a browser talks to Akashi](../tickets/browser-bridge.md)

## AK-009: [People and agents may do what you allow](../tickets/who-may-do-what.md)

- AK-045 story: [The log says who did it](../tickets/actors-in-the-log.md)
- AK-046 story: [Tokens are kept safely](../tickets/tokens-out-of-the-environment.md)
- AK-044 chore: [Find out what Axxium can do for Akashi](../tickets/axxium-fit.md)
- AK-047 chore: [Tests for what strangers can send in](../tickets/threat-checks.md)

## AK-010: [Usable without a mouse, and without seeing colors](../tickets/usable-without-the-picture.md)

- AK-048 story: [The graph as a list](../tickets/graph-as-a-list.md)
- AK-049 story: [Nothing is told by color alone](../tickets/told-without-color.md)

## Where the first draft went

The draft in pull request #15 had eight epics and twelve stories. This is what became of each.

| Then | Now |
|---|---|
| S-01.1 storage and platforms | split by cause: [Nothing is lost after a write that failed halfway](../tickets/log-after-a-failed-write.md), [A graph made in the background always ends up whole](../tickets/graph-made-in-the-background.md), [Saving never takes pages from an earlier graph](../tickets/saved-tree-keeps-its-pages.md), [Bundles keep to their own graph and size](../tickets/bundles-and-their-layout.md), [The small findings on pull request 14](../tickets/small-review-findings.md), [Akashi starts on macOS and Windows, or says that it won't](../tickets/journal-beyond-linux.md) |
| S-01.2 all state in the graph | [Windows come back after a restart](../tickets/what-you-had-open-comes-back.md), which can begin, and [Akashi is on its own graph](../tickets/akashi-on-its-own-graph.md), which waits for a decision |
| S-02.1 folding by focus | [By links works at any size](../tickets/by-links-at-any-size.md) |
| S-02.2 global view | [One view of all that is open](../tickets/global-view.md) |
| S-03.1 browser extension | [How a browser talks to Akashi](../tickets/browser-bridge.md), [Open tabs, and how you got to them](../tickets/browser-tabs.md), [Pages you visit are linked to what they point at](../tickets/pages-link-to-things.md) |
| S-04.1 processes and network | [A view of processes](../tickets/process-view.md), [Ports and connections on the graph](../tickets/network-on-the-graph.md). Asking before something is ended is there already |
| S-05.1 GitHub | [A view of pull requests and what they wait for](../tickets/github-view.md). Workflows, runs and runners are on the graph, `with-threads` is gone, and the authorship link was fixed |
| S-05.2 i3 | [Three small faults of the map of workspaces](../tickets/map-of-workspaces-leftovers.md) for the three faults that are left, [New windows open where they belong](../tickets/new-windows-have-a-place.md), [Put a workspace back as it was at a moment](../tickets/workspace-as-it-was.md) |
| S-05.3 Neovim and VS Code | dropped, until someone who uses one of them asks |
| S-06.1 benchmarks | exists as Olympiad. What is left is [Trials as large as a real graph](../tickets/trials-at-full-size.md) |
| S-07.1 Axxium | [Find out what Axxium can do for Akashi](../tickets/axxium-fit.md) first, then [The log says who did it](../tickets/actors-in-the-log.md) and [Tokens are kept safely](../tickets/tokens-out-of-the-environment.md). No tickets yet for signed records and policy |
| S-08.1 accessibility | [The graph as a list](../tickets/graph-as-a-list.md), [Nothing is told by color alone](../tickets/told-without-color.md) |
| S-08.2 threats | [Tests for what strangers can send in](../tickets/threat-checks.md), [Review what nobody else has looked at](../tickets/late-reviews.md). Encrypting recorded keys was dropped: a key on the same account protects little, and deleting them exists |

New since then: [Agent sessions on the graph](../tickets/agent-sessions.md) and [See where two agents change the same thing](../tickets/agents-in-each-others-way.md), the [stable service](../tickets/stable-service.md), [tickets in Akashi](../tickets/tickets-in-akashi.md), [Several documents open at once](../tickets/many-documents.md), [A view of a clone](../tickets/git-view.md) and [PDFs on GitHub open in Documents](../tickets/pdfs-on-github.md).
