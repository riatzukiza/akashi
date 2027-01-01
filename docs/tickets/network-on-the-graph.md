---
kind: story
title: Ports and connections on the graph
state: draft
slug: network-on-the-graph
id: AK-027
tags: [network, processes, docker]
---

# Ports and connections on the graph

As a [DevSecOps engineer](../user-journeys/akashi-personas.md#devsecops-engineer), I want to see which process listens where and which talks to what, so that I find what holds a port and what calls home.

## Requirements

- Ports that one of your processes or containers listens on are on the graph, linked to it.
- Connections to other computers are shown while you look, and not recorded.
- Networks of Docker, and the ports that containers publish.

## Acceptance criteria

- [ ] Start a server on a port. The port is on the graph, linked to the process, within a minute.
- [ ] A container that can't start as its port is taken is linked to who has it.
- [ ] A port open to the whole network looks different from one for this machine alone.

## Blockers

Whether the computers you talk to may ever be recorded is the owner's decision. This ticket says no.

## Constraints

- Must: work without being root, so only for your own processes.
- Should: leave out ports that are open for less than 30 seconds, like processes.

## Related tickets

- [A view of processes](process-view.md)
- [See what agents and programs are doing](agents-and-programs-at-work.md)

## Tasks

- [ ] Read `/proc/net` and the open files of your processes.
- [ ] A kind `:port`, its look and its place.
- [ ] Ports and networks in `main/docker.cljs`.
- [ ] A problem for a port that is taken.
