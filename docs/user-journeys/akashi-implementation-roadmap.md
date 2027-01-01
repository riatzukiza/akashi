# Akashi Implementation Roadmap & Git Worktree Isolation Plan

**Base Branch:** `links-layout` (`33809553747f882cfa73e3c228c4f9023ea26997`)

**Goal:** Sequence delivery safely from immediate stabilization through core vision gaps (full graph-persisted state, universal focus folding, global union view, browser extension, interactive process/network graph, named benchmarks, Axxium policy/actor kernel, accessibility, and threat hardening) using isolated git worktrees for parallel sub-agents.

## 1. Phased Roadmap

### Phase 0 — Stabilize & Merge Open Foundations *(Immediate / Week 1)*

* **Focus:** Land PR #14 (`links-layout`) and PR #13 (`document-pdfs`) cleanly; audit PR #12 (`discord-view`).

* **Key Deliverables:**

  * Fix all 19 CodeRabbit findings on PR #14 (critical non-Linux Clio dir-sync, `known/open!` race, `complete!` double-apply, empty snapshot persistence, disk-full fallback, DataScript buffer loss, `node >= 22.15.0`).

  * Fix PR #13 `raw` URL `refs/heads/` split bug.

  * Run post-merge review pass on PR #12 (`discord.cljs` rate limits & error paths).

  * Resolve i3 PR #4/#6 review gaps (`xprop` negative cache, monotonic `gather!`/`restore!`, unique container IDs).

* **Exit Gate:** `main` green across Test, Build, and Security CI jobs; clean startup/shutdown across restarts.

### Phase 1 — Named Benchmark Suite & Full Graph-Backed App State *(Weeks 2–3)*

* **Focus:** Establish quantitative performance guardrails *before* adding major new collectors; close the restart-restore gap.

* **Key Deliverables:**

  * **E-06 (`bench/`):** Implement named benchmarks (`startup-cold-169k`, `startup-warm-snapshot`, `event-burst-20k`, `fold-by-links-100k`, `fold-by-place-370k`, `git-poll-idle-74k`, `ipc-chunked-transit`) + CI regression delta reporting.

  * **E-01 (`S-01.2`):** Persist camera/layout, filters, hidden kinds, open viewers, and pinned inspectors as debounced events in Clio; restore cleanly on restart.

* **Exit Gate:** `npm run bench` runs deterministically in CI; closing/reopening Akashi restores full UI workspace state from the graph.

### Phase 2 — Witness Focus Folding & Global Union View *(Weeks 3–5)*

* **Focus:** Unlock *all* layout modes at any scale and unify cross-viewer attention.

* **Key Deliverables:**

  * **E-02 (`S-02.1`):** Replace `force/too-much?` 10k-node refusal with attention-distance dynamic folding budgeter; fix bundle cache mutations and `graph/sample`.

  * **E-02 (`S-02.2`):** Ship first-class **Global Union View** aggregating live active focus across graph views, document/PDF viewers, Emacs, Discord, and Git.

  * **E-05 (`S-05.1`):** Paginate GitHub `with-threads` safely under 16 MiB buffer; add GitHub Actions workflow/worker nodes.

* **Exit Gate:** "By links" force layout stays responsive on 100k+ fixture (`p95 frame < 16.7ms`); Global View updates `< 200ms` across open viewers.

### Phase 3 — Axxium Identity/Policy Kernel & Interactive Process/Network Graph *(Weeks 5–7)*

* **Focus:** Introduce cryptographic actor identity & least-privilege policy *before* expanding local system/browser integrations.

* **Key Deliverables:**

  * **E-07 (`S-07.1`):** `src/akashi/main/axxium.cljs` integrating Foresight/Axxium actors, credential vault (replacing raw env vars), EDN/Merkle policy checks, signed provenance (**Verified Record** vs. **Unverified Claim**), and actor pause/revoke panel.

  * **E-04 (`S-04.1`):** Dedicated `main/network.cljs` + `renderer/processes.cljs` graph connecting PIDs, ports, sockets, Docker containers, repos, and agent actors with Axxium-gated controls.

* **Exit Gate:** Zero plaintext tokens in Clio/SQLite; Rogue Agent test cannot forge verified status or exceed rate/policy limits.

### Phase 4 — Browser Extension Integration & Active i3 Placement Rules *(Weeks 7–9)*

* **Focus:** Bring live web navigation into the graph and automate tiling window orchestration.

* **Key Deliverables:**

  * **E-03 (`S-03.1`):** Manifest V3 Browser Extension (Chromium + Firefox) + authenticated local bridge + `main/browser.cljs` collector capturing open windows/tabs, navigation history DAG, and linked page resources (with incognito exclusion & query-secret redaction).

  * **E-05 (`S-05.2`):** Declarative `:i3/placement-rule` engine for opening PDFs, diffs, inspectors, and graph views cleanly in i3 splits.

* **Exit Gate:** Navigating tabs populates history-path & linked-resource edges in `< 1s` with zero incognito/secret leakage.

### Phase 5 — Accessibility, Multi-Editor Bridges & Threat-Model Hardening *(Weeks 9–12)*

* **Focus:** Complete inclusive access for Edge Case personas, broaden editor support, and lock down all Threat vectors.

* **Key Deliverables:**

  * **E-08 (`S-08.1`):** Synchronized ARIA tree/outline mirror for Sigma graph canvas; non-color encodings across all kinds/statuses; high-contrast, reduced-motion, keyboard/switch navigation.

  * **E-05 (`S-05.3`):** Extract shared `:editor/*` protocol from `emacs.cljs`; add Neovim RPC & VS Code extension bridges.

  * **E-08 (`S-08.2`):** Complete Electron IPC validator, symlink/path-traversal containment helper, `activity` log encryption/purge controls, and `test/akashi/security_test.cljs` suite covering T-01–T-06.

* **Exit Gate:** Keyboard-only + screen-reader walkthrough passes core journeys; Security CI suite passes all threat-model fixtures.

## 2. Parallel Sub-Agent Git Worktree Isolation Plan

Run these commands locally inside your `riatzukiza/akashi` clone to isolate parallel sub-agents cleanly on branches based on `links-layout` (`33809553`):

```
# Fetch latest refs
git fetch origin links-layout

# Base docs worktree (for committing these 5 planning documents)
git worktree add ../akashi-wt-docs -b docs/user-journeys-roadmap origin/links-layout

# Phase 0 — Stabilization
git worktree add ../akashi-wt-pr14-fixes -b fix/links-layout-review origin/links-layout
git worktree add ../akashi-wt-pr13-pdf -b fix/document-pdfs-raw-refs origin/document-pdfs

# Phase 1 — Benchmarks & Full State Restore
git worktree add ../akashi-wt-bench -b feat/named-benchmark-suite origin/links-layout
git worktree add ../akashi-wt-state-restore -b feat/graph-persisted-ui-state origin/links-layout

# Phase 2 — Focus Folding & Global Union View
git worktree add ../akashi-wt-focus-fold -b feat/focus-folding-all-layouts origin/links-layout
git worktree add ../akashi-wt-global-view -b feat/global-union-view origin/links-layout
git worktree add ../akashi-wt-gh-workers -b feat/github-workers-pagination origin/links-layout

# Phase 3 — Axxium & Process/Network Graph
git worktree add ../akashi-wt-axxium -b feat/axxium-policy-actors origin/links-layout
git worktree add ../akashi-wt-proc-net -b feat/process-network-graph origin/links-layout

# Phase 4 — Browser Extension & i3 Rules
git worktree add ../akashi-wt-browser-ext -b feat/browser-extension-bridge origin/links-layout
git worktree add ../akashi-wt-i3-rules -b feat/i3-placement-rules origin/links-layout

# Phase 5 — Accessibility, Editors & Security
git worktree add ../akashi-wt-a11y -b feat/a11y-semantic-mirror origin/links-layout
git worktree add ../akashi-wt-editors -b feat/editor-bridge-nvim-vscode origin/links-layout
git worktree add ../akashi-wt-security -b feat/threat-hardening-suite origin/links-layout

```

### Worktree Coordination Rules

1. Keep **pure `.cljc` schema changes** (`event.cljc`, `projection.cljc`, `graphs.cljc`) minimal and coordinated through Phase 1 PRs before fanning out Phase 2–4 merges.

2. Require every worktree PR to pass `.github/workflows/checks.yml` (Test, Build, Security) plus relevant `npm run bench` checks once Phase 1 lands.

3. Never let two sub-agents edit `src/akashi/renderer/graph.cljs` (\~48 KB) or `src/akashi/renderer/layout.cljs` (\~42 KB) concurrently without rebasing after modular splits.

4. Remove finished worktrees cleanly with `git worktree remove <path>`.
