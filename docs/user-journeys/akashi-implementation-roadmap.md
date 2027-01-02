# Roadmap

What to do in which order, by what depends on what and by what is of most use. Drafted on 2027-01-01 at commit `7f060f3`. It has no dates.
Nobody has estimated any of this. The tickets are [drafts](akashi-epics-stories-storyboard.md), and what exists already is in the
[feature map](akashi-feature-map-and-existing.md).

## For the owner to decide

Decided on 2027-01-01: all of them as proposed. The table stays, as it says what follows from each.

| Question | Decision | What waits for it |
|---|---|---|
| Who comes first? | The six in [the personas](akashi-personas.md#who-comes-first) | the order of phases 3 to 6 |
| Is Akashi for Linux only? | Say so for now | [Akashi starts on macOS and Windows, or says that it won't](../tickets/journal-beyond-linux.md) |
| Does how you look at things belong in the log? | Small files first, the graph later | [Akashi is on its own graph](../tickets/akashi-on-its-own-graph.md) |
| Which agents first, and may Akashi read their session files? | Yes, without putting their text in the log | [Agent sessions on the graph](../tickets/agent-sessions.md) |
| May an agent change or start anything through the API? | No, until it is known who asks. Only opening windows that [walk you through something](../tickets/agent-walkthroughs.md) is allowed | [People and agents may do what you allow](../tickets/who-may-do-what.md) |
| May Akashi need a server with PostgreSQL, for Axxium? | Find out first what it can do | [Find out what Axxium can do for Akashi](../tickets/axxium-fit.md) and what follows |
| May pages that you visit be recorded, and where? Which browser first? | Off by default, in files that can be deleted | [Open tabs, and how you got to them](../tickets/browser-tabs.md) |
| May Akashi ever write to GitHub? | No, as now | moving issues on the [board](../tickets/ticket-board.md) |
| May computers you connect to be recorded? | No, only shown | [Ports and connections on the graph](../tickets/network-on-the-graph.md) |
| Should Olympiad be required for a merge? | Not while its bounds are in seconds on shared computers | nothing |

## Phase 1: what is there can be trusted

First, because everything else adds to the log and the graph, and agents will soon reason from them. Epic: [The log and the graph can be trusted](../tickets/sound-foundation.md).

1. [Nothing is lost after a write that failed halfway](../tickets/log-after-a-failed-write.md). It loses something without saying so.
2. [A graph made in the background always ends up whole](../tickets/graph-made-in-the-background.md) and [Saving never takes pages from an earlier graph](../tickets/saved-tree-keeps-its-pages.md).
3. [The graph of a long log can be made again](../tickets/graph-of-a-long-log.md). Until then, a change to the code that makes the graph can leave the owner with a part of it.
4. [Bundles keep to their own graph and size](../tickets/bundles-and-their-layout.md) and [The small findings on pull request 14](../tickets/small-review-findings.md).
5. Push `links-layout`. Five commits with code in them aren't on GitHub, and CI hasn't seen them. Then merge #14.
6. [PDFs on GitHub open in Documents](../tickets/pdfs-on-github.md), which is #13 on top of that.
7. Beside it, as none of these holds up another: [Akashi starts on macOS and Windows, or says that it won't](../tickets/journal-beyond-linux.md), [Review what nobody else has looked at](../tickets/late-reviews.md), [Three small faults of the map of workspaces](../tickets/map-of-workspaces-leftovers.md), [CI checks the tickets](../tickets/ticket-check.md).

CI on #14 is red at Build. It stood still for ten minutes while fetching dependencies, and the same job passed on another branch later. Run it again before
looking further.

**Exit check**

```sh
npm test                       # with a new test for each fault that was reproduced
npm run build
gh pr checks 14                # Test, Build and Security pass
gh pr view 13 --json state     # MERGED, and 14 too
```

And by hand: make `graph.db` impossible to write, start with a long log, and see the whole graph.

## Phase 2: a stable Akashi to ask

The first three are built, on the branch `stable-daemon`, and wait for a review. The rest can go on beside phase 1, but it should be given to agents for daily use only
with the first two points of that fixed. Epic: [A stable Akashi that people and agents can ask](../tickets/stable-service.md).

1. [A stable Akashi runs from the moment i3 starts](../tickets/stable-beside-dev.md)
2. [Ask the graph with GraphQL](../tickets/graph-api.md)
3. [Agents know how to use the graph](../tickets/agent-skills.md)
4. [Questions don't hold up the windows](../tickets/api-stays-quick.md), and the API on the list of [Tests for what strangers can send in](../tickets/threat-checks.md).
5. [Rules that follow links answer on a large graph](../tickets/rules-that-follow-links.md)
6. [Tokens are kept safely](../tickets/tokens-out-of-the-environment.md), as a service doesn't have the environment of your terminal.

**Exit check**: log out of i3 and in again, and start nothing by hand. `akashi status` answers. Restart the development app: `akashi status` still answers. Ask an agent that
has only the skills why a given pull request can't be merged. What it says is right.

## Phase 3: see what the agents do, and go on where you were

The heart of the vision, and the largest gap. Epics: [See what agents and programs are doing](../tickets/agents-and-programs-at-work.md) and [Akashi comes back as you left it](../tickets/everything-comes-back.md).

1. [Agent sessions on the graph](../tickets/agent-sessions.md), for one agent. Then [The log says who did it](../tickets/actors-in-the-log.md), so that what they note isn't taken for yours.
2. [See where two agents change the same thing](../tickets/agents-in-each-others-way.md)
3. [Windows come back after a restart](../tickets/what-you-had-open-comes-back.md). It depends on nothing, and is of use every day.
4. [A view of pull requests and what they wait for](../tickets/github-view.md). All it shows is known already. It only lacks a list.

**Exit check**: start three agents in three worktrees, two of which change the same file. One view names all three, the file, and which of them waits for you. Kill Akashi and
start it again. The same windows are open. `grep` finds no text of a session in the journal.

## Phase 4: any size, and without the picture

Epics: [The graph folds itself around what you look at](../tickets/fold-around-the-focus.md) and [Usable without a mouse, and without seeing colors](../tickets/usable-without-the-picture.md).

1. [Trials as large as a real graph](../tickets/trials-at-full-size.md), to know what is slow before changing it.
2. [By links works at any size](../tickets/by-links-at-any-size.md)
3. [One view of all that is open](../tickets/global-view.md)
4. [The graph as a list](../tickets/graph-as-a-list.md), which shows the same folds.
5. [Nothing is told by color alone](../tickets/told-without-color.md)

**Exit check**: `npm run olympiad` passes with the large trials. Arrange the full graph of the stable Akashi by links. Then find a failing pull request and
what it waits for, with the keyboard alone.

## Phase 5: more viewers, each in its place

Epics: [Many viewers open, each in its place](../tickets/viewers-side-by-side.md) and [Tickets on a board and on the graph](../tickets/tickets-in-akashi.md), and the rest of phase 3's.

1. [Several documents open at once](../tickets/many-documents.md), which also settles how there can be several of any viewer.
2. [New windows open where they belong](../tickets/new-windows-have-a-place.md)
3. [Tickets are things on the graph](../tickets/tickets-on-the-graph.md), then [A board of tickets](../tickets/ticket-board.md).
4. [A view of processes](../tickets/process-view.md), then [Ports and connections on the graph](../tickets/network-on-the-graph.md).
5. [A view of a clone](../tickets/git-view.md)
6. [Put a workspace back as it was at a moment](../tickets/workspace-as-it-was.md), and [Akashi is on its own graph](../tickets/akashi-on-its-own-graph.md) if that was decided.

**Exit check**: open two documents, a clone and the board from one window. Each lands where you said. The board shows the tickets of this folder, and `git diff` shows one changed line after
moving a card.

## Phase 6: the browser, and who may do what

Last, because both need decisions, and both let something new in. Epics: [The browser in the graph](../tickets/browser-in-the-graph.md) and [People and agents may do what you allow](../tickets/who-may-do-what.md).

1. [Find out what Axxium can do for Akashi](../tickets/axxium-fit.md). It can be done at any time, and decides what the second epic becomes.
2. [How a browser talks to Akashi](../tickets/browser-bridge.md), with what it lets in on the list of [Tests for what strangers can send in](../tickets/threat-checks.md).
3. [Open tabs, and how you got to them](../tickets/browser-tabs.md)
4. [Pages you visit are linked to what they point at](../tickets/pages-link-to-things.md)

**Exit check**: open a private window and visit a page, then an address with `?token=abc` in an ordinary one. `grep -r` in the data folder finds neither the page nor `abc`. Close a tab that you reached
through three pages, and find your way back from Akashi.

## Working on several at once

- `main/session.cljs`, `main/views.cljs`, `main/core.cljs` and `renderer/graph.cljs` are touched by most of this. Two people or agents shouldn't change the
  same one at the same time.
- New kinds in `event.cljc` are small and come first, in a pull request of their own.
- Each pull request passes the checks, and has a trial if it adds something that runs all the time.
- Close a ticket in the pull request that does it.
