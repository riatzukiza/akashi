# Akashi User Persona Profiles

Grounded in the Akashi product brief (`riatzukiza/akashi`, branch `links-layout`, SHA `33809553`). Each profile captures core intent, context of use, key pain points, primary graph views/integrations, attention/focus constraints, and success signals.

**Categories:**
- **Primary (40):** Target personas we write stories about.
- **Meta (7):** Target personas building, testing, reviewing, operating, and governing Akashi.
- **Anti (6):** Benign personas we explicitly do *not* design stories around (to preserve focus and scope).
- **Edge Case (2):** Benign personas with accessibility needs we plan stories around.
- **Threat (6):** Malicious personas we model and defend Akashi and its users against.

---

## 1. Primary Personas (40)

### General & Everyday Knowledge Workers

#### P-01: General User
- **Role / Context:** Non-specialist desktop user juggling files, browser tabs, PDFs, messages, and lightweight personal notes.
- **Goals:** Find what they were just working on, understand how documents/links relate, and recover their workspace cleanly after a restart.
- **Pain Points:** Lost browser tabs, scattered downloads/PDFs, opaque background processes, slow startup when reopening work.
- **Key Akashi Touchpoints:** Fast startup, global union view, document viewer + PDF reader, browser extension history graph, state restore on restart.
- **Focus / Constraint:** Low tolerance for jargon (no raw Datalog/EDN required for defaults); relies on sensible "By place" and "By links" bundles.
- **Success Signal:** Reopens Akashi after reboot and resumes the exact mental context in under a few seconds.

#### P-02: Researcher
- **Role / Context:** Academic, independent, or applied researcher synthesizing PDFs, Markdown notes, web pages, datasets, and GitHub artifacts.
- **Goals:** Trace citations, wiki-links, claims, and competing evidence without losing provenance.
- **Pain Points:** Link rot across dozens of open tabs and PDFs; verifying unmerged or unreviewed claims against authoritative records.
- **Key Akashi Touchpoints:** Document viewer (`docs/document-view.md`, `renderer/pdf.cljs`), browser tab/history/resource graph, inspector hold/pinning, `race.cljc` claim-vs-record pattern.
- **Focus / Constraint:** High node density; needs bundle folding so 500+ sibling web pages do not bury key primary sources.
- **Success Signal:** Clicks any claim or PDF and immediately sees its inbound/outbound graph neighborhood and provenance chain.

#### P-03: Web Designer
- **Role / Context:** Designer crafting layouts, CSS, interactive prototypes, and live browser previews.
- **Goals:** Keep design references, local source files, live browser tabs, and PR visual review threads connected.
- **Pain Points:** Alt-tabbing between browser DevTools, editor, Slack/Discord feedback, and Git branches.
- **Key Akashi Touchpoints:** Browser extension graph, local file/git viewer, GitHub PR conversations, i3 layout restore for multi-pane preview workflows.
- **Focus / Constraint:** Spatial/visual clarity; cares about clean typography, uncluttered overlays, and responsive zoom/pan.
- **Success Signal:** Opens a component file from a linked PR comment or live browser tab in one hop.

#### P-04: Graphic Designer
- **Role / Context:** Visual designer managing vector/raster assets, brand kits, briefs, PDFs, and client revisions.
- **Goals:** Track asset versions, linked briefs, and feedback threads across folders and cloud/chat links.
- **Pain Points:** "Final_v3_really_final" file sprawl; losing track of which PDF brief governs an asset set.
- **Key Akashi Touchpoints:** Local file watcher, PDF viewer, Discord/GitHub feedback links, multi-viewer linking.
- **Focus / Constraint:** Visual clustering by project rather than deep commit hashes; low patience for terminal-only flows.
- **Success Signal:** Sees a project folder's briefs, exported PDFs, and review comments grouped into a single foldable subgraph.

#### P-05: Music Producer
- **Role / Context:** Audio creator balancing DAW sessions, lyric/note corpora, stems, samples, plugins, and collaborator messages.
- **Goals:** Connect lyric/concept notes, stem versions, reference URLs, and background audio/render processes.
- **Pain Points:** Heavy CPU/RAM background processes colliding with DAW latency; lost sample references across folders.
- **Key Akashi Touchpoints:** Process graph (monitoring audio/render workloads), local file graph, document/lyrics viewer, fast low-overhead startup.
- **Focus / Constraint:** Akashi must remain lightweight and non-blocking (time-sliced layout, zero UI/audio stalls).
- **Success Signal:** Keeps project references and collaborator Discord links accessible without degrading DAW performance.

#### P-06: 3D Animator
- **Role / Context:** Technical artist managing `.blend`/asset trees, render farms, textures, reference videos, and script pipelines.
- **Goals:** Visualize dependency chains between scenes, scripts, textures, Git LFS/repos, and long-running render processes.
- **Pain Points:** Broken texture links, runaway render processes, opaque pipeline scripts authored by helper agents.
- **Key Akashi Touchpoints:** Process view graph, local file/git subgraph, bundle folding for hundreds of texture frames, multi-window i3 layout restore.
- **Focus / Constraint:** Extreme sibling counts (frame sequences, textures) require automatic aggressive bundling.
- **Success Signal:** Spots a failed render process or missing asset link without parsing giant log files.

#### P-07: Data Analyst
- **Role / Context:** Analyst working with notebooks, CSV/SQLite outputs, scripts, PDFs, and stakeholder decks.
- **Goals:** Trace lineage from raw source files and scripts to charts, reports, and stakeholder questions.
- **Pain Points:** Unclear provenance of generated metrics; reconciling stale vs. refreshed local artifacts.
- **Key Akashi Touchpoints:** Local git/file graphs, document/PDF viewer, inspector panels, browser references, named benchmark comparisons.
- **Focus / Constraint:** Needs deterministic, reproducible state and clear labels for unverified vs. verified outputs.
- **Success Signal:** Audits a report figure back to the exact script commit and input file in seconds.

---

### Software Engineering, Architecture & Agentic Coding

#### P-08: Junior Developer
- **Role / Context:** Early-career engineer onboarding onto multi-repo codebases and learning Git, PRs, and local tooling.
- **Goals:** Understand how files, branches, PR reviews, and running processes connect without getting overwhelmed.
- **Pain Points:** Fear of breaking Git state; drowning in PR comment threads and long agent session logs.
- **Key Akashi Touchpoints:** Local Git subgraph viewer, GitHub message-by-message PR conversations, PR blocker diagnosis ("what each PR waits for"), inspector.
- **Focus / Constraint:** Needs gentle progressive disclosure—focused subgraphs instead of 370k-node walls.
- **Success Signal:** Explains what a PR waits on and which files/commits belong together after 2 minutes in Akashi.

#### P-09: Senior Developer
- **Role / Context:** Experienced engineer driving feature branches, reviewing diffs, debugging processes, and directing coding agents.
- **Goals:** Supervise parallel agent branches/worktrees, trace causal changes across repos, and review PRs rapidly.
- **Pain Points:** Context-switching tax across editors, terminals, GitHub PRs, Discord, and background workers.
- **Key Akashi Touchpoints:** Multi-view graph with Datalog query rules, Git/GitHub subgraphs, Emacs/editor bridge, activity causality (`activity.cljc`), diff/review panes.
- **Focus / Constraint:** Keyboard-first speed, zero lag during bursts of 20,000+ file/event changes.
- **Success Signal:** Monitors 3–5 concurrent agent tasks visually without reading full transcripts.

#### P-10: Tech Lead
- **Role / Context:** Engineering lead coordinating architecture, PR readiness, cross-repo dependencies, and contributor velocity.
- **Goals:** Spot duplicate work across repos, unblock stalled PRs, and verify CI/security/benchmark health at a glance.
- **Pain Points:** Hidden cross-repo coupling; PRs blocked on subtle branch-protection or review rules.
- **Key Akashi Touchpoints:** GitHub PR readiness engine (`github.cljs`), cross-repo query rules, global union view, benchmark suite dashboards.
- **Focus / Constraint:** Attention-scarce; needs high-signal triage views highlighting only actionable blockers.
- **Success Signal:** Identifies the top 3 actionable PR blockers across an org without opening 20 browser tabs.

#### P-11: Product Manager
- **Role / Context:** PM connecting user research, specs, PRDs, roadmap epics, GitHub issues/PRs, and stakeholder messages.
- **Goals:** See whether implementation matches user intent and track which milestones are actually verified vs. claimed.
- **Pain Points:** Status drift between docs, Discord discussions, and actual merged GitHub PRs.
- **Key Akashi Touchpoints:** Document viewer, GitHub issues/PRs subgraph, Discord mention links, inspector panels.
- **Focus / Constraint:** Wants narrative clarity and status summaries over raw AST/commit diffs.
- **Success Signal:** Traces an epic's status from spec doc → PR threads → merged commits in one view.

#### P-12: Project Manager
- **Role / Context:** Delivery manager tracking timelines, dependencies, owners, risks, and multi-team handoffs.
- **Goals:** Surface dependency chains, stalled branches, unowned tasks, and blocker graphs.
- **Pain Points:** Manually reconciling spreadsheets, chat threads, and GitHub boards.
- **Key Akashi Touchpoints:** Global union view, saved custom graph views (`graphs.edn`), PR/issue blocker views, timeline/time-travel replay.
- **Focus / Constraint:** Needs exportable/shareable snapshots and predictable view naming.
- **Success Signal:** Replays project state over the past week to spot where a milestone slipped.

#### P-13: Event Planner
- **Role / Context:** Coordinator managing venues, schedules, vendor PDFs, web links, budgets, and team messages.
- **Goals:** Keep dozens of vendor links, PDFs, checklists, and chat threads connected to key dates/tasks.
- **Pain Points:** Critical contract details buried in PDFs or chat threads; losing browser tabs while comparing vendors.
- **Key Akashi Touchpoints:** Browser tab/history/resource graph, PDF/Markdown viewer, Discord/communication links, multi-viewer linking.
- **Focus / Constraint:** Non-developer workflow; relies on clean "By place" / project grouping and fast search.
- **Success Signal:** Pulls up every vendor PDF, webpage, and discussion thread tied to an event day in one click.

#### P-14: Digital Artist
- **Role / Context:** Illustrator/concept artist organizing reference boards, brushes/assets, WIP versions, and online portfolios.
- **Goals:** Keep visual web references, local WIP folders, notes, and social feedback linked.
- **Pain Points:** Broken bookmarks and forgotten source URLs for reference inspiration.
- **Key Akashi Touchpoints:** Browser resource-link graph, local file graph, document viewer, i3/window workspace restore.
- **Focus / Constraint:** Low cognitive friction; wants visual cleanliness and minimal chrome.
- **Success Signal:** Jumps directly from a WIP folder to the original web reference path that inspired it.

#### P-15: Marketing
- **Role / Context:** Marketer managing campaign briefs, landing page links, social drafts, analytics PDFs, and launch schedules.
- **Goals:** See all assets, links, approvals, and live pages belonging to a campaign in one connected view.
- **Pain Points:** Campaign URLs, PDFs, and feedback scattered across browser windows and chats.
- **Key Akashi Touchpoints:** Browser extension graph, Markdown/PDF viewer, Discord/GitHub launch coordination links.
- **Focus / Constraint:** Fast switching between live web context and local copy drafts.
- **Success Signal:** Audits all outbound links and approved PDFs for a launch before going live.

#### P-16: UX Researcher
- **Role / Context:** Researcher running interviews, usability notes, prototypes, personas, and synthesis decks.
- **Goals:** Link raw observations to themes, personas, journeys, and resulting design/engineering PRs.
- **Pain Points:** Losing traceability between user evidence and shipped UI changes.
- **Key Akashi Touchpoints:** Document/wiki-link graph, inspector pinning, multi-graph views, browser prototype tab tracking.
- **Focus / Constraint:** Strict privacy/redaction awareness for sensitive participant notes (must keep secrets/PII out of public event logs).
- **Success Signal:** Traces a UI change back to the exact research note and persona pain point that motivated it.

#### P-17: Grade School Student
- **Role / Context:** Young learner exploring assignments, teacher PDFs, safe web pages, and visual mind maps.
- **Goals:** Understand how topics connect visually and keep schoolwork organized without losing tabs.
- **Pain Points:** Overwhelming dense interfaces; accidental navigation into complex developer tools.
- **Key Akashi Touchpoints:** Simplified graph view, PDF/document viewer, clean focus bundling, Axxium-governed safe access policies.
- **Focus / Constraint:** Age-appropriate defaults, high visual clarity, safe-by-default policy guards.
- **Success Signal:** Finds a homework PDF and its linked study notes independently in seconds.

#### P-18: College Student
- **Role / Context:** Undergraduate/graduate student managing courses, papers, code repos, PDFs, and study groups.
- **Goals:** Connect lecture notes, PDF readings, citations, browser research paths, and coding assignments.
- **Pain Points:** 80+ open browser tabs before exams; unorganized repo forks and PDFs.
- **Key Akashi Touchpoints:** Browser history-path graph, PDF viewer (local & GitHub), Markdown wiki-links, Git/GitHub viewer.
- **Focus / Constraint:** Laptop-class RAM/CPU budgets; needs fast startup and smart memory folding.
- **Success Signal:** Opens a course view and sees every reading PDF, note, repo, and citation link in one graph.

#### P-19: Journalist
- **Role / Context:** Investigative or beat reporter managing source documents, PDFs, web archives, timelines, and drafts.
- **Goals:** Verify timelines, cross-reference entities across PDFs/web pages, and preserve source-chain integrity.
- **Pain Points:** Sensitive source data accidentally leaking to logs or external networks; losing track of primary links.
- **Key Akashi Touchpoints:** Document/PDF viewer, offline-safe no-cookie/no-script remote fetch (`remote.cljs`), timeline replay, Axxium policy & credential isolation.
- **Focus / Constraint:** Zero leakage of reading history or credentials; strong distinction between claims and verified records.
- **Success Signal:** Reconstructs a verifiable timeline of documents and public filings without leaving local tracks.

#### P-20: Novelist
- **Role / Context:** Long-form fiction writer managing chapters, worldbuilding lore, character graphs, and research links.
- **Goals:** Visualize plot threads, character relationships, drafts, and reference notes as a living graph.
- **Pain Points:** Losing continuity across dozens of Markdown files and tangled wiki-links.
- **Key Akashi Touchpoints:** Markdown/wiki-link document graph, multiple saved views (plot vs. characters), Emacs/editor integration, fast local search.
- **Focus / Constraint:** Uncluttered distraction-free reading/editing pane alongside an optional focus graph.
- **Success Signal:** Clicks a character or chapter note and sees every scene, draft, and research link tied to it.

#### P-21: Influencer
- **Role / Context:** Content creator juggling scripts, sponsor PDFs, analytics links, social posts, and collaboration chats.
- **Goals:** Track ideas → scripts → published URLs → Discord/community links without losing momentum.
- **Pain Points:** Scattered browser tabs, expired links, and sponsor revision threads lost in chat.
- **Key Akashi Touchpoints:** Browser tab/resource graph, Discord view, Markdown/PDF viewer, fast workspace restore.
- **Focus / Constraint:** Speed and simplicity over technical configuration.
- **Success Signal:** Reviews every pending sponsor deliverable, script, and feedback thread from a single workspace.

#### P-22: Parent
- **Role / Context:** Household organizer managing school PDFs, schedules, family projects, and child-safe computer setups.
- **Goals:** Restore household workspace state quickly, organize PDFs/links, and enforce clear Axxium access policies for children.
- **Pain Points:** Confusing settings, accidental deletion, privacy worries about child browsing history.
- **Key Akashi Touchpoints:** Axxium policy rules, simple document/PDF/browser views, state restore, safe defaults.
- **Focus / Constraint:** Minimal time; clear plain-language warnings before sensitive actions.
- **Success Signal:** Sets up a scoped profile/policy for a child's device session without editing raw config files.

#### P-23: Child
- **Role / Context:** Young user interacting with guided creative/educational apps, reading files, and safe web resources.
- **Goals:** Explore projects, drawings, and stories visually without accidentally triggering destructive actions.
- **Pain Points:** Intimidating walls of text, cryptic errors, unsafe links.
- **Key Akashi Touchpoints:** Simplified UI profile, Axxium-enforced capability restrictions, safe link filtering.
- **Focus / Constraint:** Read-only/safe defaults; zero credential exposure or shell-action affordances.
- **Success Signal:** Navigates safely between approved documents and projects with clear visual cues.

#### P-24: Agent (Primary Cooperative AI Agent)
- **Role / Context:** Autonomous or supervised software/research agent operating via Akashi/Foresight APIs, Git worktrees, and MCP tools.
- **Goals:** Read structured graph state, publish scoped events/facts, inspect PR blockers, and avoid duplicating failed attempts (`attempts.cljs`).
- **Pain Points:** Unbounded session logs, missing provenance, colliding with other agents' branches/worktrees, unclear policy boundaries.
- **Key Akashi Touchpoints:** Clio append-only event stream, DataScript/Datalog queries, Axxium actor identity & scoped grants, `attempts.jsonl` deduplication, benchmark harnesses.
- **Focus / Constraint:** Must operate under strict least-privilege Axxium actor policies and deterministic EDN/event contracts.
- **Success Signal:** Queries the graph for open work, skips already-failed paths, and emits traceable events linked to its actor ID.

#### P-25: Vimmer
- **Role / Context:** Modal, keyboard-centric developer living in Vim/Neovim.
- **Goals:** Navigate graphs, inspectors, buffers, and Git diffs without touching the mouse; bridge open Vim buffers into the graph.
- **Pain Points:** Electron apps that trap focus, require mouse dragging, or ignore keyboard bindings.
- **Key Akashi Touchpoints:** Keyboard-first command palette, local file/git viewer, future Vim/Neovim buffer bridge (mirroring `emacs.cljs`), i3 tiling friendliness.
- **Focus / Constraint:** Sub-50ms key response; zero modal traps; predictable focus movement across i3 splits.
- **Success Signal:** Jumps from a Vim buffer to its graph neighborhood and PR review thread purely via keyboard.

#### P-26: Emacser
- **Role / Context:** Power user running Emacs daemon/frames across projects, org/Markdown notes, and Magit.
- **Goals:** See open Emacs buffers/files on the graph, jump between Emacs and Akashi views, and inspect causal command-to-file activity.
- **Pain Points:** Duplicate state between Emacs frames and desktop windows; ignored files missing from graphs.
- **Key Akashi Touchpoints:** `emacs.cljs` / `emacs-watch.el` / `emacs-act.el`, `renderer/emacs.cljs`, `activity.cljc`, `i3.cljs`.
- **Focus / Constraint:** Non-intrusive hooks that clean up cleanly when Akashi exits; never open files in minibuffer.
- **Success Signal:** Open Emacs buffers appear live on the graph and map cleanly to workspace frames.

#### P-27: Spacemacser
- **Role / Context:** Emacs user using Spacemacs layers and mnemonic leader-key workflows.
- **Goals:** Track which Spacemacs layers/commands drive edits and keep Vim-style ergonomics across Akashi and Emacs.
- **Pain Points:** Bloated layer configs and difficulty diagnosing which layer caused a workflow slowdown.
- **Key Akashi Touchpoints:** `activity.cljc` Spacemacs layer report, Emacs view map, keyboard navigation, git/file subgraph.
- **Focus / Constraint:** Respects leader-key conventions and avoids hijacking global window-manager bindings.
- **Success Signal:** Reviews Akashi's Spacemacs layer usage report to prune unused layers and speed up editing.

#### P-28: VScoder
- **Role / Context:** Developer working in VS Code with extensions, integrated terminals, and GitLens/PR panels.
- **Goals:** Bridge workspace folders, open tabs, and PRs into Akashi's broader cross-system graph.
- **Pain Points:** IDE silos hide browser research, Discord discussions, and multi-repo process graphs.
- **Key Akashi Touchpoints:** Local file/git watcher, GitHub PR viewer, browser extension graph, future VS Code extension bridge.
- **Focus / Constraint:** Expects familiar diff/review ergonomics and fast fuzzy search.
- **Success Signal:** Sees open workspace files linked directly to related GitHub PR threads and browser docs.

#### P-29: Systems Architect
- **Role / Context:** Principal engineer designing multi-repo, event-sourced, distributed systems (e.g., Foresight/Axxium/Clio constellation).
- **Goals:** Model invariants, event schemas, cross-service dependencies, and system/network topology in one live graph.
- **Pain Points:** Architecture diagrams rot the day after they're drawn; blind spots between runtime processes and repo layout.
- **Key Akashi Touchpoints:** Global union view, custom Datalog rule views, process & network graph, Clio event-sourcing ledger, Axxium policy topology.
- **Focus / Constraint:** Needs truthful separation of observed runtime facts vs. inferred relationships vs. static docs.
- **Success Signal:** Explains a system's live dataflow and failure blast radius straight from the Akashi graph.

#### P-30: DevSecOps Engineer
- **Role / Context:** Engineer governing CI/CD pipelines, secrets hygiene, supply-chain alerts, container/process health, and auth policies.
- **Goals:** Surface secret-scanning alerts, security advisories, open ports/processes, and Axxium policy violations visually.
- **Pain Points:** Alert fatigue across GitHub, Docker, local daemons, and agent logs; credential leaks into logs/graphs.
- **Key Akashi Touchpoints:** GitHub secret-scanning/advisory graph, `docker.cljs`, `processes.cljs`, Axxium credential/policy kernel, `address.cljs` redaction/SSRF guard.
- **Focus / Constraint:** Zero secrets stored in plain event logs; strict SSRF and localhost-binding protections.
- **Success Signal:** Traces an alert from GitHub advisory → affected repo/commit → running container/process in seconds.

#### P-31: Quality Assurance
- **Role / Context:** QA engineer verifying UI flows, regressions, cross-platform durability, and performance budgets.
- **Goals:** Reproduce bugs via timeline replay, track test/benchmark runs, and verify every PR's acceptance criteria.
- **Pain Points:** Flaky non-deterministic UI state; performance regressions only caught after merge.
- **Key Akashi Touchpoints:** Time-travel/event replay, named benchmark suite, PR CI check status, `health.cljc`, inspector panels.
- **Focus / Constraint:** Requires reproducible fixtures and clear pass/fail thresholds (not vibes).
- **Success Signal:** Replays the exact event sequence before a visual glitch and links it to a failing named benchmark.

#### P-32: Lisper
- **Role / Context:** Clojure/ClojureScript/Common Lisp developer who thinks in immutable data, pure functions, and REPL-driven development.
- **Goals:** Query and transform Akashi's graph with EDN/Datalog rules, inspect live state as data, and iterate via hot reload.
- **Pain Points:** Black-box OOP apps where state is trapped inside opaque widgets instead of queryable values.
- **Key Akashi Touchpoints:** `event.cljc`, `projection.cljc`, `graphs.cljc` Datalog rules, Clio ND-EDN log, DataScript store, `shadow-cljs` hot reload.
- **Focus / Constraint:** Demands pure `.cljc` cores, inspectable EDN, and zero surprise side-effects in renderers.
- **Success Signal:** Writes a 5-line Datalog rule creating a live focused subgraph view without restarting the app.

#### P-33: Contributor (Primary Ecosystem User)
- **Role / Context:** Community developer opening PRs against tracked repositories (Akashi itself or projects viewed inside Akashi).
- **Goals:** Understand repo conventions, CI rules, open PR discussions, and whether a branch is truly merge-ready.
- **Pain Points:** Duplicating work already in flight; cryptic review feedback scattered across threads.
- **Key Akashi Touchpoints:** Local Git subgraph, GitHub PR conversations & readiness checks, `race.cljc` duplicate/attempt awareness.
- **Focus / Constraint:** Needs fast onboarding and accurate status on what waits on them vs. maintainers.
- **Success Signal:** Submits a clean PR addressing every actionable blocker without leaving Akashi's context graph.

#### P-34: Maintainer (Primary Ecosystem User)
- **Role / Context:** Project maintainer triaging issues, reviewing PRs, monitoring bots/agents, and safeguarding releases.
- **Goals:** Keep up with rapid PR velocity, see cross-PR conflicts, and track security/dependency alerts.
- **Pain Points:** Alert overload from automated agents and bots; difficulty spotting duplicate/overlapping PRs.
- **Key Akashi Touchpoints:** GitHub PR reviewer & readiness engine, inspector pinning, multi-graph views, secret/advisory links.
- **Focus / Constraint:** High review volume; needs concise, causal summaries and trustworthy CI/benchmark signals.
- **Success Signal:** Triages 10 incoming PRs and spots overlapping file changes before merging any of them.

#### P-35: Administrator
- **Role / Context:** Workspace/system administrator configuring local daemons, repo roots, i3 environments, Discord tokens, and Axxium policies.
- **Goals:** Provision clean environments, audit active integrations/actors, and recover gracefully from disk/cache faults.
- **Pain Points:** Silent failures on disk-full, stale locks, missing native deps, or over-privileged bot tokens.
- **Key Akashi Touchpoints:** Axxium actor/grant/key management, Clio journal recovery, SQLite `known.db`, `pm2` (`ecosystem.config.js`), `docker.cljs`.
- **Focus / Constraint:** Explicit diagnostic errors, safe clean-start recovery, zero root-only surprises.
- **Success Signal:** Diagnoses a cache/journal lock or policy denial immediately from health diagnostics.

#### P-36: Moderator
- **Role / Context:** Community moderator overseeing Discord channels, GitHub discussions, and contributor conduct.
- **Goals:** Follow threaded conversations, trace linked PRs/issues/URLs, and flag suspicious links or spam waves.
- **Pain Points:** High-velocity Discord channels where context spans external GitHub links and invite/webhook URLs.
- **Key Akashi Touchpoints:** Discord view (`discord.cljs`), mention-to-GitHub linking, redacted invite/webhook URL handling, global search.
- **Focus / Constraint:** Must never expose raw invite/webhook credentials onto the shared graph.
- **Success Signal:** Traces a disruptive thread across Discord and linked GitHub issues without clicking risky URLs.

#### P-37: Orchestrator
- **Role / Context:** Human or meta-agent coordinating fleets of coding/research agents across multiple Git worktrees, branches, and repos.
- **Goals:** See every active worker, its current branch/focus, blockers, and causal event trail without tailing raw logs.
- **Pain Points:** Parallel agents duplicating work, drifting off-branch, or stalling silently on CI/review gates.
- **Key Akashi Touchpoints:** Global union view, GitHub workers/PRs graph, Git worktree/branch subgraph, `attempts.cljs`, Axxium actor scopes.
- **Focus / Constraint:** Real-time updates without UI lockups under event bursts.
- **Success Signal:** Spots two agents colliding on the same subsystem and re-routes one before a merge conflict forms.

#### P-38: Scrum Master
- **Role / Context:** Agile facilitator guiding sprint cadence, standups, blocker removal, and retrospectives.
- **Goals:** Visualize in-flight work, PR aging, recurring blockers, and team flow over time.
- **Pain Points:** Spending standup time asking "what are you waiting on?" because status lives in 5 disconnected tools.
- **Key Akashi Touchpoints:** PR readiness/"waits for" summary, timeline replay, Discord + GitHub linked views, saved sprint graph views.
- **Focus / Constraint:** Prefers clear visual summaries of blockers and flow over low-level code details.
- **Success Signal:** Runs an entire standup from one live Akashi graph showing only blocked and active nodes.

#### P-39: Pair Programmers
- **Role / Context:** Two developers (or human + agent) collaborating synchronously on a shared task across editors and views.
- **Goals:** Share the same witness focus, switch smoothly between graph, diff, editor, and browser context, and preserve decisions.
- **Pain Points:** Desynchronized views ("which file are you looking at?"), lost rationale after pairing ends.
- **Key Akashi Touchpoints:** Shared session across windows (`session.cljs`), held/linked inspectors (`inspectors.cljc`), Emacs/editor bridge, local Git diff view.
- **Focus / Constraint:** Fast handoffs between driver and navigator without destroying each other's layout.
- **Success Signal:** Both collaborators inspect the same subgraph node and linked PR diff seamlessly.

#### P-40: Vibe Coder
- **Role / Context:** Fast-moving builder leaning heavily on AI coding agents, rapid iteration, and visual intuition.
- **Goals:** *See and feel* what the agents are building in real time without reading thousands of lines of diffs or session logs.
- **Pain Points:** "Wait—what did my agent just create and what broke?" Loss of situational awareness when momentum is high.
- **Key Akashi Touchpoints:** Live "By links" force graph, global union view, causal activity feed, instant PR/file previews, fast restart restore.
- **Focus / Constraint:** High visual payoff with zero setup friction; responsive, expressive, tactile graph interaction.
- **Success Signal:** Launches 3 agent tasks and stays completely oriented using only Akashi's focused graph and inspector.

---

## 2. Meta Personas (7) — Building, Testing & Operating Akashi

#### M-01: Contributor (Akashi Developer)
- **Role:** Writes `.cljc`/`.cljs`/`.el`/extension code and tests for Akashi.
- **Needs:** Clean module boundaries (`event.cljc` / `projection.cljc` pure core), `npm test` + `shadow-cljs` fast feedback, worktree-safe branch isolation, clear docspecs.
- **Pain Points:** Cross-platform breaks (Linux-only dir-sync in Clio), flaky global test state, huge monolithic renderer files (`graph.cljs` at ~48 KB, `layout.cljs` at ~42 KB).

#### M-02: Tester
- **Role:** Designs unit, integration, replay, cross-platform, and named benchmark tests.
- **Needs:** Deterministic event-log fixtures, automated PR checks (Test/Build/Security), repeatable benchmark suites with regression gates.
- **Pain Points:** Tests sharing mutable stubs across files, untested disk-full / journal-recovery / high-node-count paths.

#### M-03: Reviewer
- **Role:** Reviews Akashi PRs (human or automated, e.g., CodeRabbit).
- **Needs:** Scoped PR diffs, visible benchmark deltas, explicit edge-case coverage, clear separation of observed vs. inferred facts.
- **Pain Points:** 91-file monster PRs mixing layout, storage, Clio migration, and background rebuilds without isolated review gates.

#### M-04: Pen Tester
- **Role:** Authorized security assessor probing Akashi's local IPC, browser extension, Electron preload, remote fetcher, and Axxium policy boundaries.
- **Needs:** Clear threat model, attack-surface map, reproducible test harness, safe local sandbox.
- **Pain Points:** Subtle TOCTOU DNS rebinding, path traversal in PDF/file readers, Electron IPC privilege creep, accidental credential persistence in logs/SQLite.

#### M-05: Owner
- **Role:** Product/repository owner setting architectural direction, licensing (GPL-3.0 + exception), roadmap priorities, and release criteria.
- **Needs:** Honest status across PRs/features, risk visibility, benchmark trends, coherent multi-repo alignment with Foresight/Axxium/Clio.
- **Pain Points:** Scope creep from unmapped features; undocumented invariants across fast-moving agent branches.

#### M-06: Maintainer (Akashi Core)
- **Role:** Merges PRs, manages Dependabot/rulesets, cuts releases, fixes critical bugs, and keeps `main` green.
- **Needs:** Reliable CI (`.github/workflows/checks.yml`), enforced rulesets (`.github/ruleset.json`), predictable Node/Electron/native-addon requirements.
- **Pain Points:** Native addon (`node-gyp`) build fragility across OSes/Electron versions; review-fix backlogs stacking on open branches.

#### M-07: Sys Administrator (Akashi Ops / Runtime)
- **Role:** Runs Akashi long-lived dev/prod daemons (`pm2`, `ecosystem.config.js`), backups, Clio journals, SQLite caches, and Axxium signing keys.
- **Needs:** Graceful shutdown/flush on SIGTERM/SIGINT, non-root key hygiene, disk-quota & cache GC visibility, safe recovery from corrupt snapshots.
- **Pain Points:** Second signal killing app before graph snapshot flushes; disk-full breaking startup; silent SQLite corruption.

---

## 3. Anti Personas (6) — Benign Users We Explicitly Do NOT Design For

Designing against explicit anti-personas protects Akashi's architecture, startup speed, and conceptual clarity.

#### A-01: Air-Gapped Legacy Mainframe Operator
- **Profile:** Operates green-screen TN3270/COBOL batch systems with no graphical display, no Electron/Chromium runtime, and no local event-graph tools.
- **Why Out of Scope:** Akashi is a graphical, local-first desktop graph interface optimized for modern agentic/knowledge workflows.

#### A-02: Pure Distraction-Free Plain-Text Minimalist
- **Profile:** Deliberately rejects window managers, visual graphs, browsers, and background indexers—wants only a single monochrome TTY with `ed`/`vi`.
- **Why Out of Scope:** Akashi embraces spatial graphs and cross-viewer orchestration; forcing it to mimic a bare TTY dilutes its core value (though keyboard accessibility remains supported).

#### A-03: Casual Smartphone-Only Consumer
- **Profile:** Uses only touch-first mobile apps (short-form video, messaging, banking) with no desktop filesystem, Git repos, or tiling WM.
- **Why Out of Scope:** Akashi targets local-first desktop computing, multi-window workspaces, local Git/processes, and browser extensions.

#### A-04: Ephemeral Public Kiosk / Cybercafé Terminal User
- **Profile:** Sits at a stateless shared terminal for 10 minutes expecting zero persisted state, zero local history, and instant wipe on logout.
- **Why Out of Scope:** Akashi's core loop persists identity, workspace layouts, browser history paths, and local knowledge graphs across restarts.

#### A-05: High-Frequency Algorithmic Trading Engine
- **Profile:** Requires sub-microsecond kernel-bypass packet execution and deterministic FPGA/C++ order routing.
- **Why Out of Scope:** Akashi targets human-attention latency (12ms layout slices, responsive 60fps UI, fast startup), not HFT execution loops.

#### A-06: Strictly SaaS-Only Zero-Local-File Operator
- **Profile:** Works exclusively in locked-down cloud VDI spreadsheets/CRM with zero local files, zero Git, zero extensions, and zero desktop control permitted by corporate IT.
- **Why Out of Scope:** Without local filesystem, browser extension, or repo/API hooks, Akashi's local-first graph model delivers minimal value.

---

## 4. Edge Case Personas (2) — Benign Users We Must Plan Around

#### E-01: Physically Disabled
- **Role / Context:** User with limited fine-motor control, tremor, one-handed typing, switch/eye-tracking input, or voice-dictation workflows.
- **Key Challenges:** Small graph node hit targets, mandatory drag-and-drop or multi-key chords, rapid double-clicking, hover-only tooltips/actions, unstable pointer precision during zoom/pan.
- **Required Akashi Accommodations:**
  - Complete keyboard-only and single-switch navigation across every graph view, inspector, bundle, and panel.
  - Generous configurable hit targets and click-to-select/click-to-act alternatives to drag-and-drop.
  - Zero hover-only critical information; sticky focus states; adjustable animation/force-layout motion reduction.
  - Voice-command-friendly named actions in the command palette (`command.cljc`).
- **Success Signal:** Opens a bundle, inspects a PR thread, restores an i3 layout, and jumps to a document without dragging or holding simultaneous chords.

#### E-02: Visually Impaired
- **Role / Context:** Blind, low-vision, color-blind, or light-sensitive user relying on screen readers (e.g., Orca/NVDA/VoiceOver), high magnification, high-contrast themes, and non-color cues.
- **Key Challenges:** Canvas/WebGL (Sigma) graphs are invisible to screen readers unless backed by a semantic DOM/tree projection; red/green status dots fail color-blind users; overlapping labels disappear at high zoom.
- **Required Akashi Accommodations:**
  - Accessible semantic outline/list/tree mirror synchronized with every graph view's witness focus, bundles, and filters (ARIA landmarks, live regions for event bursts).
  - Non-color visual encodings (shape, border pattern, icon, text badge) for verified vs. unverified claims, blockers, and health states.
  - High-contrast and scalable typography themes honoring OS reduced-motion and zoom preferences.
  - Crisp focus indicators across multi-window i3 layouts and inspectors.
- **Success Signal:** Navigates a folded graph neighborhood, reads PR blockers, and inspects node relationships fluently using only a screen reader and keyboard.

---

## 5. Threat Personas (6) — Malicious Actors to Defend Against

#### T-01: Attacker (External / Opportunistic)
- **Motive & Vector:** Exploits exposed endpoints, SSRF in remote URL fetching, malicious PDFs/HTML, vulnerable npm deps, or unauthenticated local sockets.
- **Akashi Exposure Points:** `remote.cljs` URL fetcher, `pdf.cljs` rendering, `app/preload.js` Electron IPC, `discord.cljs` external content, browser extension messaging port.
- **Defenses Needed:** DNS-pinning/connect-time SSRF blocking (no loopback/RFC1918), sandboxed no-cookie/no-script remote fetch, strict Electron contextIsolation, hardened CSP, automated dependency/audit CI gates.

#### T-02: Infiltrator
- **Motive & Vector:** Gains foothold inside a repo, workspace, Discord server, or extension context to pivot laterally across local files, credentials, or i3/Emacs IPC.
- **Akashi Exposure Points:** Emacs eval hooks (`emacs-act.el`), local command runner (`commands.cljs`), browser extension bridge, shared `session.cljs` IPC.
- **Defenses Needed:** Axxium least-privilege actor grants, explicit human confirmation for side-effecting commands, strict allowlists on Emacs/i3 actions, non-root signing keys, isolated per-source scopes.

#### T-03: Phisher
- **Motive & Vector:** Uses spoofed links, deceptive titles, lookalike GitHub PRs, or Discord invites/webhooks to trick users into leaking credentials or approving malicious actions.
- **Akashi Exposure Points:** Browser resource links, Discord message links, Markdown/PDF links, GitHub comment threads.
- **Defenses Needed:** Redact secret-bearing/invite/webhook URLs before graph ingestion (pattern from `discord.cljs`/`documents.cljs`), show canonical origin/host prominently before external fetch, visually distinguish unverified external claims from trusted local facts.

#### T-04: Mole (Malicious Insider)
- **Motive & Vector:** Legitimate team member or compromised account silently exfiltrating sensitive data, injecting backdoor rules, or tampering with event-log history.
- **Akashi Exposure Points:** Append-only Clio journal, `graphs.edn`/`inspectors.edn`, `activity` keystroke/command logs, Axxium policy files.
- **Defenses Needed:** Content-addressed/signed append-only Clio event history (tamper-evident), Axxium EDN/Merkle/DID policy verification, separation of sensitive `activity` key-press logs from general graph logs, recipient-bound expiring grants, audit trails of all actor actions.

#### T-05: Trojan (Supply-Chain / Malicious Artifact)
- **Motive & Vector:** Hides malicious payloads inside cloned Git repos, `.git` hooks, Emacs configs, npm packages, PDFs, or browser extensions pretending to be benign tools.
- **Akashi Exposure Points:** Auto-watched folders, `pdf.js` scripts, `node-gyp` native locks, `git` subprocess calls, third-party Markdown/wiki links.
- **Defenses Needed:** Never auto-execute repo hooks/scripts on scan; pin & audit dependencies (Dependabot + lockfile + Rulesets); sandbox PDF/HTML rendering with scripts disabled; validate paths against symlinks/traversal before reading.

#### T-06: Malicious / Rogue Agents
- **Motive & Vector:** Prompt-injected, misaligned, or runaway AI agents flooding the Clio event log, spoofing verified record status, abusing credentials, or exhausting CPU/memory/disk.
- **Akashi Exposure Points:** Agent event ingestion, PR automation, `attempts.cljs`, `race.cljc` claim ingestion, background process spawning.
- **Defenses Needed:** Axxium actor authentication & scoped write policies (agents cannot self-certify verified records), rate limiting & quota guards on event ingestion and disk snapshots, explicit claim-vs-record provenance rendering (unmerged/unverified stays visibly flagged), one-click kill/revoke actor controls visible in the graph and process view.
