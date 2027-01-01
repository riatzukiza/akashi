# Akashi User Journeys

End-to-end journeys covering Primary, Meta, Edge Case, and Threat personas. Each journey specifies **Trigger**, **Preconditions**, **Steps**, **Akashi Graph / System Behavior**, **Pain-Point Relief**, and **Outcome / Acceptance Signal**.

---

## Journey 1: Fast Cold Start & Full State Restoration After Restart
- **Personas:** General User (P-01), Senior Developer (P-09), Vibe Coder (P-40), Sys Administrator (M-07)
- **Trigger:** User reboots their machine or relaunches Akashi after a crash/shutdown.
- **Preconditions:** Previous session had 3 graph views (with custom Datalog rules, hidden kinds, layouts, and camera positions), 2 pinned inspectors, 4 open document/PDF viewers, and an i3 workspace layout recorded in the Clio journal.
- **Steps:**
  1. Launch Akashi.
  2. Window shell and page appear immediately while `graph.db` snapshot loads from disk.
  3. Akashi replays only Clio journal events recorded since the snapshot watermark.
  4. All saved graph views, filters, camera/layout states, held inspectors, open documents, and i3 workspace bindings restore from the graph.
  5. Background worker catches up on any incremental Git/GitHub/Discord/browser deltas without blocking UI input.
- **Graph Behavior:** Every view, filter, inspector focus, window placement, and active document is queried directly from the restored graph projection. If `graph.db` is missing or damaged, partial progressive growth serves the UI immediately while rebuilding in a background process.
- **Outcome:** User resumes exact mental context in seconds without manually reopening files, tabs, or windows.

---

## Journey 2: Attention-Driven Witness Focus & Memory-Safe Folding Across All Layout Modes
- **Personas:** Researcher (P-02), Data Analyst (P-07), 3D Animator (P-06), Lisper (P-32), Systems Architect (P-29)
- **Trigger:** User opens a graph with 370,000+ nodes/links (docs, repos, web pages, Discord messages, texture frames) and switches between **By links** (force), **By place**, and tree/radial layout modes.
- **Preconditions:** Memory budget and frame-time budget are bounded (12ms layout slice).
- **Steps:**
  1. User selects a node (or runs a Datalog rule) in the **Inspector / Witness Focus**.
  2. Akashi computes attention distance from the focused set across all active views.
  3. Far-field siblings and low-signal leaves fold dynamically into count-labeled bundles (`open-bundle!` / `fold-again!`) until the active scene fits inside the layout mode's node/edge budget.
  4. User switches to **By links** force layout—instead of refusing at >10,000 nodes, it runs smoothly on the focus-folded subgraph.
  5. User expands a bundle containing a flagged blocker/unverified claim; layout smoothly reflows from existing coordinates while distant branches refold if needed.
- **Graph Behavior:** Any node that is selected, searched, marked, unverified, or has an active problem stays highlighted/bubbled up inside its parent bundle.
- **Outcome:** *Every* layout mode remains responsive and usable at any total corpus size.

---

## Journey 3: Supervising Parallel AI Agents Without Reading Long Session Logs
- **Personas:** Orchestrator (P-37), Vibe Coder (P-40), Senior Developer (P-09), Tech Lead (P-10), Agent (P-24)
- **Trigger:** 4 coding agents are running simultaneously on separate Git worktrees/branches opening PRs and updating tests.
- **Preconditions:** Agents authenticate via **Axxium** actor identities and emit events to Clio / GitHub / local Git.
- **Steps:**
  1. Orchestrator opens the **Global Union View** showing the union of all nodes active across open Akashi views.
  2. Agents appear as typed actor nodes linked to their active worktree, branch, edited files, running processes, and GitHub PRs.
  3. Two agents touch overlapping files; the graph visually links both worker nodes to the contested file node before a merge conflict happens.
  4. One agent stalls on a failing CI check; its PR node highlights the exact actionable blocker ("waits for Test job / review").
  5. Orchestrator opens the agent's causal trail in the Inspector (key events, commits, PR diffs, failed `attempts.jsonl` entries) without opening a 50,000-token transcript.
  6. If an agent loops or violates policy, Orchestrator clicks **Pause/Revoke Actor** (enforced via Axxium).
- **Outcome:** Full situational awareness over a multi-agent fleet in seconds with zero log-tailing fatigue.

---

## Journey 4: Local Git Subgraph & Cross-PR Review Flow
- **Personas:** Junior Developer (P-08), Senior Developer (P-09), Contributor (P-33), Maintainer (P-34), Pair Programmers (P-39)
- **Trigger:** Developer inspects a complex local repository and reviews incoming GitHub PRs.
- **Preconditions:** Repository is cloned inside an added folder; GitHub CLI/token configured (or managed via Axxium).
- **Steps:**
  1. Akashi polls idle repos with smart backoff (waking immediately on `.git` or watched file changes).
  2. Developer opens the **Local Git Subgraph** centered on the current branch/commit—seeing related files, ahead/behind status, submodules, and linked PRs.
  3. Clicking a PR opens the **GitHub Conversations** view message-by-message alongside the diff and readiness checklist (branches, reviews, CI checks, rulesets).
  4. Developer sees an unverified claim or duplicate PR linked from another repo or Discord thread.
  5. Developer approves, requests changes, or jumps straight into Emacs/editor at the exact file/line.
- **Outcome:** Code review stays anchored to live system context, PR blockers, and repository history.

---

## Journey 5: Browser Extension Tab, History Path & Linked-Resource Graph
- **Personas:** Researcher (P-02), College Student (P-18), Web Designer (P-03), Journalist (P-19), Event Planner (P-13), Marketing (P-15)
- **Trigger:** User researches a topic across 4 browser windows and 45 tabs, hopping across docs, PDFs, GitHub issues, and vendor sites.
- **Preconditions:** Akashi Browser Extension is installed, authenticated to the local Akashi daemon via Axxium-scoped capability, and configured with domain/incognito redaction rules.
- **Steps:**
  1. User opens, navigates, and forks tabs in the browser.
  2. Extension streams *structured, redacted* events to Akashi: window ID, tab ID, active URL (stripped of secret query params/tokens), referrer/history-path edge, and extracted outbound resource links.
  3. Incognito/private tabs and user-blocked domains are never emitted.
  4. Inside Akashi, user inspects a GitHub PR or Markdown note and immediately sees which open browser tab and navigation path led to it.
  5. User closes 30 tabs safely knowing the full navigation path and linked resources remain recoverable in the graph.
- **Outcome:** Eliminates "tab hoarding anxiety" and weaves live web research seamlessly into local files, notes, and PRs.

---

## Journey 6: Multi-Document & Cross-Viewer Knowledge Synthesis
- **Personas:** Novelist (P-20), Researcher (P-02), Product Manager (P-11), UX Researcher (P-16), Graphic Designer (P-04)
- **Trigger:** User opens 8+ concurrent viewers (local Markdown specs, GitHub PDFs, local PDFs, PR threads, Discord channels, and web pages).
- **Preconditions:** PR #13 PDF reading fixes merged; uniform cross-viewer link protocol active.
- **Steps:**
  1. User searches Documents across all added folders and GitHub repos.
  2. Opening a Markdown file shows its prose, inbound wiki-links, outbound URLs/PDFs, and local subgraph.
  3. Clicking a link to a GitHub PDF opens it in a dedicated PDF viewer linked back to the originating Markdown node.
  4. Clicking a Discord mention jumps to the message context without losing the held inspector on the spec.
  5. Every open viewer actively registers its focused node into the **Global Union View**.
- **Outcome:** Seamless jumping across heterogeneous artifacts while preserving focus and provenance.

---

## Journey 7: Active i3 Window Management & Layout Persistence
- **Personas:** Emacser (P-26), Spacemacser (P-27), Vimmer (P-25), Senior Developer (P-09), Pair Programmers (P-39)
- **Trigger:** User organizes Akashi graph windows, inspectors, Emacs frames, terminals, and browser windows across i3 workspaces—and later opens new content from the graph.
- **Preconditions:** Running under i3 WM with `i3.cljs` connected.
- **Steps:**
  1. Akashi mirrors the live i3 tree into the graph (`window of` PID links) and displays a zoomable workspaces map.
  2. User resizes a split or renames a workspace; the confirmed state is recorded in Clio.
  3. User opens a PDF or PR diff from a graph node; Akashi actively instructs i3 to place/focus the viewer in the preferred container rule rather than dumping it randomly.
  4. After reboot, user triggers **Restore Workspace Layout**; Akashi recreates the i3 tree, launches missing windows where allowed, and restores embedded graph frames to their exact splits.
- **Outcome:** The window manager itself becomes a queryable, restorable projection of the graph.

---

## Journey 8: Live Process & Network Graph Debugging
- **Personas:** DevSecOps Engineer (P-30), Music Producer (P-05), 3D Animator (P-06), Sys Administrator (M-07), Systems Architect (P-29)
- **Trigger:** CPU spikes, a port conflict blocks a dev server, or a stray background worker/container hangs.
- **Preconditions:** Process/Docker/network collectors running under read-only default scope.
- **Steps:**
  1. User opens the **Process & Network Graph View**.
  2. Processes connect visually to parent processes, open files, Docker containers, listening ports, remote connections, and originating repos/agents.
  3. High-CPU/memory or failed-health nodes pulse with non-color badges.
  4. User traces the stray worker back to the exact Git worktree and agent actor that spawned it.
  5. With Axxium confirmation, user terminates/restarts the process directly from the graph.
- **Outcome:** Replaces `ps`/`lsof`/`ss`/`docker ps` terminal juggling with instant visual causality.

---

## Journey 9: Axxium Policy, Identity & Credential Governance
- **Personas:** Administrator (P-35), Parent (P-22), Child (P-23), DevSecOps Engineer (P-30), Pen Tester (M-04)
- **Trigger:** Adding a new human user, child profile, or autonomous AI agent to Akashi with external integrations (GitHub, Discord, browser extension).
- **Preconditions:** Axxium/Foresight policy kernel connected locally with non-root signing keys.
- **Steps:**
  1. Admin creates a scoped actor (e.g., `agent:pr-reviewer` or `user:child-profile`) in Axxium.
  2. Credentials live inside Axxium's vault—never plain env vars or Clio events.
  3. Each grant specifies allowed graph reads, write namespaces, remote-fetch rules, command permissions, and recipient-bound expiry.
  4. When the actor attempts an out-of-policy action (e.g., modifying main branch, spawning shell, accessing blocked URL), Akashi denies it deterministically and records an immutable audit event.
- **Outcome:** Least-privilege, auditable multi-actor computing for humans, families, and agents alike.

---

## Journey 10: Benchmarking as Testing (Meta / Release Gate)
- **Personas:** Tester (M-02), Contributor (M-01), Reviewer (M-03), Maintainer (M-06), Owner (M-05), Quality Assurance (P-31)
- **Trigger:** Contributor opens a PR touching layout, Clio storage, DataScript snapshots, or Git polling.
- **Preconditions:** Named benchmark suite (`bench/*`) committed with baseline thresholds.
- **Steps:**
  1. Contributor runs named component and integration benchmarks locally (e.g., `cold-start-169k`, `force-fold-100k`, `git-idle-74k`, `burst-20k-events`).
  2. CI runs the deterministic benchmark subset on the PR and compares against baseline budgets.
  3. PR summary shows exact delta (startup ms, peak RSS MB, frame p95 ms, IPC payload bytes).
  4. Any regression exceeding threshold blocks merge until fixed or explicitly waived by Maintainer.
- **Outcome:** Performance stays a tested invariant—never an afterthought discovered after merge.

---

## Journey 11: Accessible Navigation (Physically Disabled & Visually Impaired)
- **Personas:** Physically Disabled (E-01), Visually Impaired (E-02)
- **Trigger:** User opens Akashi to inspect a PR blocker and follow a linked PDF without using a mouse or relying on color perception.
- **Preconditions:** Screen reader enabled, OS reduced-motion and high-contrast flags respected.
- **Steps:**
  1. User opens Akashi; semantic DOM landmark tree mirrors the active graph view, witness focus, and bundles.
  2. User navigates nodes, opens a bundle, and jumps to the inspector using keyboard-only / single-switch / voice-command actions (no drag-and-drop or multi-key chords required).
  3. Status states (verified record, unverified claim, failing check, security alert) announce clearly via text/ARIA labels and display distinct shapes/patterns visually.
  4. High-contrast typography scales cleanly without overlapping labels or clipped panels.
- **Outcome:** Equal access to Akashi's graph intelligence regardless of motor or visual ability.

---

## Journey 12: Threat Containment & Defense (Phisher, Trojan, SSRF, Rogue Agent)
- **Personas:** Attacker (T-01), Infiltrator (T-02), Phisher (T-03), Mole (T-04), Trojan (T-05), Rogue Agent (T-06) → Defended by DevSecOps (P-30) & Pen Tester (M-04)
- **Trigger:** Adversarial input enters the graph: a phishing URL/invite in Discord, a DNS-rebinding link in a Markdown doc, a malicious repo containing scripts/symlinks, or a prompt-injected agent spamming unverified events.
- **Steps:**
  1. **Phisher:** Discord invite/webhook or credential-bearing URL is redacted before graph ingestion; origin host is displayed explicitly before any remote fetch.
  2. **Attacker (SSRF):** `remote.cljs` resolves DNS once, blocks loopback/RFC1918/metadata IPs, and connects to the pinned address with zero cookies or scripts.
  3. **Trojan:** Repo scanner never executes `.git` hooks or scripts; PDF viewer runs sandboxed; symlink/path-traversal checks block escaping watched roots.
  4. **Mole / Rogue Agent:** Agent cannot forge a "verified record" flag; Axxium verifies actor signatures, rate-limits event ingestion, flags anomalies on the graph, and lets the user revoke the actor key in one click.
- **Outcome:** Attacks are contained at the boundary, visible in the graph, and never silently corrupt user state or leak secrets.
