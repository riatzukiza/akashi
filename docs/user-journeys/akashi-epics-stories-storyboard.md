# Akashi Story Board: Epics, Stories, Features, Requirements & Tasks

Structured strictly to the Akashi Story Board schema: **Epics → Stories → Features → Requirements (Definition of Done + Dependencies) → Tasks**. Formatted ready to publish as GitHub issues (`riatzukiza/akashi` currently has `0` issues).

---

## E-01: Core Durability, Fast Startup & Graph-Backed State Restoration
**Epic Story:** *As any Akashi user or operator, I want every piece of app state persisted cleanly in the event graph with fast, crash-safe startup across OSes, so I never lose context or wait on slow rebuilds.*

### S-01.1: Stabilize PR #14 (`links-layout`) Storage & Cross-Platform Clio Durability
- **Story:** As a user on Linux, macOS, or Windows, I want Akashi to open, write, recover, and snapshot its Clio journal and caches without corrupting data or crashing on startup.
- **Features:**
  - `F-01.1a` Cross-platform Clio journal directory sync & clean recovery.
  - `F-01.1b` Resilient SQLite `known.db` & zstd `graph.db` snapshot lifecycle (including empty graphs and disk-full handling).
  - `F-01.1c` Atomic background rebuild handoff without double-applying queued `:events/recorded` events.
- **Requirements:**
  - *DoD:* All 19 PR #14 CodeRabbit review items resolved; `node >= 22.15.0` enforced in `package.json`/README; `npm test` green across Linux + macOS/Windows CI matrix; disk-full simulation falls back gracefully without blocking UI completion.
  - *Dependencies:* Upstream `open-hax/clio` fix if dir-sync lives in Clio.
- **Tasks:**
  - [ ] Fix Clio `journal/create!` dir-sync on non-Linux platforms (or upstream PR to `clio`).
  - [ ] Gate `rebuild.cljs` completion announcement until `known/open!` finishes.
  - [ ] Deduplicate queued `:events/recorded` during `complete!`.
  - [ ] Persist empty-graph snapshots and catch disk-full / SQLite constructor errors cleanly.
  - [ ] Fix DataScript `*store-buffer*` page loss on pack failure and `persistent_sorted_set` shared checkpoint mutation.
  - [ ] Fix `store.cljs` session reads after journal recovery (`:clio.journal/closed`) and `emit!` watermark advancement.
  - [ ] Fix `scripts/dev.mjs` launch-after-shutdown and update README / `engines.node` to `22.15.0+`.

### S-01.2: Persist All App State (Views, Layout, Camera, Filters, Inspectors, Windows) in the Graph
- **Story:** As a General User / Senior Developer, I want Akashi to restore my exact views, camera positions, node layouts, filters, held inspectors, and open viewers on restart directly from the event graph.
- **Features:**
  - `F-01.2a` Graph event schemas (Malli/EDN) for view layout, camera pan/zoom, hidden kinds, search queries, and open viewer panels.
  - `F-01.2b` Deterministic restart hydration replacing split `graphs.edn`/`inspectors.edn` renderer-local gaps.
- **Requirements:**
  - *DoD:* Closing and reopening Akashi restores 100% of view names, Datalog rules, filters, camera coordinates, layout modes, pinned inspectors, and open document/PDF viewers; pure `.cljc` round-trip tests pass.
  - *Dependencies:* S-01.1.
- **Tasks:**
  - [ ] Define pure `.cljc` events for view camera/layout, panel geometry, and active viewer focus.
  - [ ] Emit debounced layout/camera events into the Clio journal projection (avoiding spam on every frame).
  - [ ] Replay persisted UI state during startup hydration after page-first boot.
  - [ ] Add migration shim for existing `graphs.edn` and `inspectors.edn`.

---

## E-02: Witness Focus, Dynamic Memory Folding & Universal Layout Modes
**Epic Story:** *As a user navigating massive multi-system graphs, I want my inspector/witness focus to drive automatic folding so every layout mode stays responsive inside memory limits.*

### S-02.1: Focus-Guided Folding Across All Layout Modes (Remove 10k Force Cap)
- **Story:** As a Researcher / Systems Architect / 3D Animator, I want to use **By links** (force), **By place**, and future layout modes on a 370k+ node graph without hitting hard refusals.
- **Features:**
  - `F-02.1a` Attention-distance scoring centered on Witness Focus / Inspector selection.
  - `F-02.1b` Dynamic bundle folding budgeter targeting configurable node/edge/RAM caps.
  - `F-02.1c` Non-destructive cache handling in `bundles.cljs` & scene-aware `graph/sample`.
- **Requirements:**
  - *DoD:* Switching to "By links" on a 100k+ synthetic fixture folds far-field nodes automatically and stays responsive (`p95 frame < 16.7ms`, slice `<= 12ms`); expanding a bundle keeps existing layout stable and refolds distant low-attention bundles cleanly.
  - *Dependencies:* S-01.1.
- **Tasks:**
  - [ ] Replace `force/too-much?` hard refusal with iterative attention-weighted folding loop.
  - [ ] Fix shared `latest-gathered` bundle cache mutation and `graph/sample` layout override bug.
  - [ ] Preserve force-run node sizes in `graph.cljs` across incremental updates.
  - [ ] Add user-visible indicator showing how many nodes are folded vs. live and quick "Unfold near focus" / "Fold again" controls.

### S-02.2: First-Class Global Union View
- **Story:** As an Orchestrator / Tech Lead / Vibe Coder, I want a single Global View whose focus is always the live union of every node active across *all* open Akashi views and viewers.
- **Features:**
  - `F-02.2a` Reactive cross-view active-node aggregator in `projection.cljc` / `session.cljs`.
  - `F-02.2b` Built-in pinned "Global Focus" view showing cross-view bridges, collisions, and blockers.
- **Requirements:**
  - *DoD:* Opening a PDF, selecting a PR, and focusing an Emacs buffer simultaneously populates all three (plus connecting edges) inside the Global View within `< 200ms`. Closing a viewer removes its active focus cleanly.
  - *Dependencies:* S-01.2, S-02.1.
- **Tasks:**
  - [ ] Add `:view/active-focus` contract shared by graph views, document/PDF viewers, Emacs, Discord, Git, and future Browser/Process viewers.
  - [ ] Compute union subgraph + shortest bridge edges purely in `.cljc`.
  - [ ] Surface collision badges when two views/agents touch the same node.

---

## E-03: Browser Extension Integration (Tabs, Windows, History Path & Linked Resources)
**Epic Story:** *As a Researcher, Web Designer, Student, or General User, I want my browser's live state, tab history paths, and linked resources represented inside Akashi's graph with strong privacy controls.*

### S-03.1: Local-First Akashi Browser Extension & Bridge Protocol
- **Story:** As a user researching across dozens of tabs, I want Akashi to know which windows/tabs are open, how I navigated to each page, and what resources each page links to.
- **Features:**
  - `F-03.1a` WebExtension (Manifest V3 — Chrome/Chromium + Firefox compatible) capturing window/tab lifecycle, navigation referrer/history path, and DOM link extraction.
  - `F-03.1b` Authenticated local native-messaging or loopback WebSocket bridge with Axxium-compatible token handshake.
  - `F-03.1c` Privacy/redaction pipeline (exclude incognito, blocklist domains, strip secret/OAuth/token query params, opt-in per-domain resource extraction).
- **Requirements:**
  - *DoD:* Open tabs, windows, tab-history DAG edges, and extracted outbound links appear in the Akashi graph within `1s`; incognito tabs and secret query params never enter Clio logs or SQLite; zero unauthenticated local port exposure.
  - *Dependencies:* E-07 (Axxium grant recommended; local paired secret minimum fallback).
- **Tasks:**
  - [ ] Define pure `.cljc` browser event/entity schema (`:browser/window`, `:browser/tab`, `:browser/visit`, `:browser/linked-resource`).
  - [ ] Build `src/akashi/main/browser.cljs` collector + privacy redactor using `address.cljs`.
  - [ ] Scaffold `extension/` MV3 extension with background service worker, content-script link extractor, and pause/blocklist popup UI.
  - [ ] Add renderer tab-path view and cross-viewer click-to-focus tab action.
  - [ ] Add integration tests verifying redaction and incognito exclusion.

---

## E-04: Interactive Process, Container & Network Topology Graph
**Epic Story:** *As a DevSecOps Engineer, Systems Architect, Music Producer, or Orchestrator, I want live processes, containers, ports, and network connections represented visually in the graph.*

### S-04.1: Dedicated Process & Network Graph View
- **Story:** As a user diagnosing runaway processes, port conflicts, or agent workers, I want an interactive graph connecting processes → files → ports → remote hosts → containers → Git repos/agents.
- **Features:**
  - `F-04.1a` Network socket/port/connection collector (`src/akashi/main/network.cljs`) linked to PIDs in `processes.cljs` and `docker.cljs`.
  - `F-04.1b` Dedicated `renderer/processes.cljs` graph window with CPU/RAM/health badges and agent-actor attribution.
  - `F-04.1c` Safe, confirmation-gated process controls (focus/inspect/SIGTERM/kill) governed by Axxium policy.
- **Requirements:**
  - *DoD:* Shows parent/child process tree, open listening ports, active remote endpoints, and Docker container mappings; respects privacy/redaction and requires explicit confirmation for destructive actions.
  - *Dependencies:* E-07 for policy-gated kill actions.
- **Tasks:**
  - [ ] Extend `processes.cljs` with cross-platform PID sampling and delta-only event emission.
  - [ ] Implement `network.cljs` collector (listening ports, established sockets, host labels).
  - [ ] Build `renderer/processes.cljs` view wired to shared Inspector & Global Union View.
  - [ ] Add unit tests with mocked OS process/socket snapshots.

---

## E-05: Deep Local Git, GitHub Workers & Active i3 Window Orchestration
**Epic Story:** *As a Developer, Maintainer, or Emacser, I want Akashi to interact fluidly with local Git subgraphs, GitHub PRs/workers, and the i3 window manager.*

### S-05.1: Harden GitHub Viewer & Add Live Actions/Worker Subgraph
- **Story:** As a Maintainer / Orchestrator, I want GitHub PR conversations, reviews, checks, and Actions/agent workers visualized reliably even on large repositories.
- **Features:**
  - `F-05.1a` Streaming/chunked GraphQL pagination fixing the 16 MiB `util/exec` buffer limit in `with-threads`.
  - `F-05.1b` GitHub Actions workflow runs / worker job nodes linked to PRs, commits, and failure logs.
  - `F-05.1c` Preserved authorship edges even when search filters narrow out endpoints.
- **Requirements:**
  - *DoD:* Large repo (70+ PRs with deep threads) syncs without buffer overflow; Actions worker runs appear as live status nodes on PR subgraphs; PR #13 `raw` URL `refs/heads/` bug fixed.
  - *Dependencies:* None.
- **Tasks:**
  - [ ] Fix PR #13 `raw` URL `refs/heads/` parsing bug in `address.cljs`/`github.cljs`.
  - [ ] Paginate `with-threads` safely under `util/exec` buffer limits.
  - [ ] Ingest GitHub Actions workflow runs/jobs as linked worker nodes.
  - [ ] Post-merge audit pass on PR #12 (`discord.cljs` rate limits & error handling).

### S-05.2: Harden Active i3 Layout Management & Rule-Driven Content Placement
- **Story:** As an i3 power user, I want Akashi to save/restore exact i3 trees reliably and place newly opened viewers into sensible splits automatically.
- **Features:**
  - `F-05.2a` Fix all PR #4/#6 review gaps (unique fallback IDs across workspaces, size-only split resize detection, race-free restore vs. `gather!`, uncached failed `xprop` PID lookups, confirm-before-rename).
  - `F-05.2b` Declarative placement rules for opening PDFs, diffs, inspectors, and graph views inside i3.
- **Requirements:**
  - *DoD:* Renaming/resizing/restoring a multi-monitor/multi-workspace i3 tree round-trips cleanly with zero stale-`gather!` overwrites; opening a document from a graph places it via active rule without hijacking focus unexpectedly.
  - *Dependencies:* S-01.2.
- **Tasks:**
  - [ ] Fix container ID uniqueness, `xprop` negative-cache bug, and resize-only dirty tracking.
  - [ ] Serialize `gather!` and `restore!` operations monotonically.
  - [ ] Add declarative placement rules (`:i3/placement-rule`) editable from workspace view.

### S-05.3: Multi-Editor Bridge Expansion (Vim/Neovim & VS Code)
- **Story:** As a Vimmer / VScoder, I want the same live open-file/buffer graph integration that Emacsers enjoy.
- **Features:**
  - `F-05.3a` Generalized editor-bridge protocol extracted from `emacs.cljs`.
  - `F-05.3b` Neovim RPC bridge + lightweight VS Code extension companion.
- **Requirements:**
  - *DoD:* Open buffers/tabs appear on the graph with jump-to-file/line support; editor hooks exit cleanly if Akashi stops.
  - *Dependencies:* None (can run in parallel worktree).
- **Tasks:**
  - [ ] Extract shared `:editor/*` event schema from `emacs.cljc`.
  - [ ] Implement Neovim RPC adapter and VS Code extension skeleton.

---

## E-06: Named Benchmark Suite ("Benchmarking as Testing")
**Epic Story:** *As a Maintainer, Tester, or Contributor, I want a named, repeatable benchmark suite treated with the same rigor as automated tests.*

### S-06.1: Benchmark Harness, Registry & CI Regression Gates
- **Story:** As a Reviewer / Maintainer, I want every PR to report deltas across named component and integration benchmarks so startup and frame-time regressions never slip through silently.
- **Features:**
  - `F-06.1a` Named benchmark runner (`bench/`) covering: `startup-cold-169k`, `startup-warm-snapshot`, `event-burst-20k`, `fold-by-links-100k`, `fold-by-place-370k`, `git-poll-idle-74k`, `ipc-chunked-transit`, `pdf-search-index`.
  - `F-06.1b` JSON/EDN baseline comparator with configurable regression budgets and CI artifact summary.
- **Requirements:**
  - *DoD:* `npm run bench` runs deterministic fixtures with reproducible seed, prints median/p95/RSS, and exits non-zero when a gated budget regresses beyond threshold; wired into `.github/workflows/checks.yml`.
  - *Dependencies:* S-01.1.
- **Tasks:**
  - [ ] Create `bench/` directory with deterministic synthetic graph/log generators.
  - [ ] Implement each named benchmark script and baseline `bench/baselines.edn`.
  - [ ] Add GitHub Actions workflow job posting benchmark delta table on PRs.

---

## E-07: Axxium (Foresight) Identity, Policy, Credentials & Multi-Actor Security
**Epic Story:** *As an Administrator, Parent, DevSecOps Engineer, or Orchestrator, I want Axxium from Foresight governing user policies, credential vaulting, and actor identities (human and agent) inside Akashi.*

### S-07.1: Axxium Actor Kernel, Credential Vault & Policy Enforcement
- **Story:** As a DevSecOps Engineer / User, I want every human, child profile, and AI agent identified by Axxium with least-privilege scoped grants and zero plaintext secrets in logs or env vars.
- **Features:**
  - `F-07.1a` Axxium client adapter integrating actor membership, OIDC/DID identity, EDN/Merkle policy evaluation, and non-root signing keys.
  - `F-07.1b` Credential vault binding for Discord, GitHub, and Browser Extension tokens (replacing raw env vars).
  - `F-07.1c` Signed provenance distinguishing **Verified Records** from **Unverified Claims** (blocking Rogue Agent self-certification).
  - `F-07.1d` Rate limiting, actor pause/revoke controls, and tamper-evident audit trails.
- **Requirements:**
  - *DoD:* Zero plaintext tokens written to Clio journal or SQLite; denied policy checks produce clear user-visible reason + audit event; agent actors cannot write verified-record flags or invoke privileged shell/i3 actions without explicit grant.
  - *Dependencies:* Alignment with `open-hax/axxium` contract (`docs/axxium-integration`).
- **Tasks:**
  - [ ] Implement `src/akashi/main/axxium.cljs` adapter + policy evaluator interface.
  - [ ] Migrate Discord/GitHub/Extension token lookups to Axxium vault (with explicit legacy env fallback flag).
  - [ ] Add actor identity & revoke panel in renderer.
  - [ ] Add adversarial tests for spoofed claims, expired grants, and event-flood rate limits.

---

## E-08: Accessibility (Edge Case Personas) & Threat Hardening
**Epic Story:** *As a Physically Disabled or Visually Impaired user, I want full non-visual and non-pointer access to Akashi; as any user, I want Akashi hardened against Attacker, Infiltrator, Phisher, Mole, Trojan, and Rogue Agent threats.*

### S-08.1: Accessible Semantic Graph Mirror & Keyboard/Switch Control
- **Story:** As a Visually Impaired or Physically Disabled user, I want to explore graph views, bundles, inspectors, and viewers using a screen reader, keyboard-only navigation, or switch/voice control.
- **Features:**
  - `F-08.1a` Synchronized ARIA tree/outline mirror of the active witness-focused graph and bundles.
  - `F-08.1b` Non-color visual encodings (shape/pattern/icon/badge) across all health, blocker, and claim statuses.
  - `F-08.1c` Reduced-motion, high-contrast, configurable hit-target size, and zero-chord keyboard command navigation.
- **Requirements:**
  - *DoD:* Complete core journey (open bundle → inspect node → open PR/PDF → restore layout) achievable via keyboard alone with screen-reader announcements and zero WCAG AA contrast failures.
  - *Dependencies:* S-02.1.
- **Tasks:**
  - [ ] Build semantic DOM outline component synced with `renderer/graph.cljs` focus/bundles.
  - [ ] Audit `icons.cljs`/`kinds.cljs`/`style.css` for non-color cues and high-contrast theme tokens.
  - [ ] Add keyboard/command-palette actions for every mouse-only graph operation.

### S-08.2: Threat-Model Hardening & Security Verification Suite
- **Story:** As a Pen Tester / DevSecOps Engineer, I want automated checks verifying Akashi resists SSRF, IPC escalation, symlink traversal, phishing leaks, and rogue-agent floods.
- **Features:**
  - `F-08.2a` Hardened Electron `preload.js` IPC schema validation & strict CSP audit.
  - `F-08.2b` Symlink/path-traversal guard across `files.cljs`, `documents.cljs`, and `pdf.cljs`.
  - `F-08.2c` Encryption-at-rest + instant pause/purge controls for `activity` key-press logs.
- **Requirements:**
  - *DoD:* Automated pen-test fixture suite covers SSRF DNS-rebinding, malicious PDF/HTML scripts, webhook/invite URL redaction, symlink escape, and IPC fuzzing; all pass in CI Security job.
  - *Dependencies:* E-07 for signed-event integrity checks.
- **Tasks:**
  - [ ] Add IPC message schema validator at Electron main boundary.
  - [ ] Add canonical-path containment helper shared by `files`, `documents`, and `pdf`.
  - [ ] Add `activity` log encryption/purge UI and retention policy control.
  - [ ] Create `test/akashi/security_test.cljs` covering T-01 through T-06 vectors.
