---
slug: storyboard-and-tickets
id: 2027.01.01.14.27.30
kind: process
---


## Story Board

All Epics, stories, and chores are tickets
Some features and tasks are tickets

Features are deliverable artifacts which fulfill story requirements
Tasks are actions to be taken to fulfill a chore or story's requirements

Epics must depend only on other epics and stories

Large features with their own tickets must also have requirements and features

There is a general definition of done defined for the project, and for 
individual tickets may specify additional DoD rules


### Ticket

- Stories
- Epics
- chores

A document representing a unit of work.
A Ticket may be a git tracked markdown file with frontmatter , or a github issue or PR

### Epics
A description of a complex user need or larger intent that is broken into several stories and described as a story


### Stories
A description of a user need and the features required to facilitate that need.

A small testable slice of user value

### Features
A behavior to be added to facilitate a user story.

### Tasks

Describes some work that needs to be done to fulfil a buisness need
Can be a checkbox item in the `asks` section of a ticket, or
can be written out as an independent ticket and refered to by a parent story, feature, or chore as a dependency


---

# Tickets

Each Ticket is a document and some meta data about the ticket for tracking.


A Tickets document may either be a github issue, or a git tracked markdown file with frontmatter.

Tickets have the following states:
- draft
- open
- closed

Closed tickets must have a valid reason associated with them:
- done
- superseded
- duplicate
- stale
- rejected


Each kind of ticket has different structural requirements
- epic
- story
- chore
- feature
- task
## Structure of a ticket


### Github Issue

### Frontmatter Schema

- kind
- title
- state
- slug
- id
- tags

## Akashi integration
There is an akashi view for looking at tickets on a board, on a graph, and interacting with them.

it represents tickets distinctly from their data sources

### Requirements

Describes the needs the work submitted must fulfill

### Acceptance Criteria

Describes what will be checked when deciding if the work is completed or not
A 

### Dependencies
List tickets which must be completed for this work to be started accompanied by a description of the nature of the dependency
### Blockers

Blockers should be discussed in comments and the tickets body updated when a blocker becomes persistent.

Describes any circumstance which prevents the work from being completed as written.


### Constraints

Describes the context the definition of done must be met under.
What *MUST* be true
What *SHOULD* be true

How much memory? how much time? How much space? How many users?
What *MUST* change?
What *MUST NOT* change?

And answers to similar such questions depending on context.

### Priorities and Preferences

Highlights design details, priorities, preferences and their rationale.

### Related Tickets

Tickets related to this one.
