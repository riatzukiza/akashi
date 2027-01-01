# Plan: a view for documents

Akashi is to become something you navigate your computer with, by way of a graph. The graph of
everything is a stress test; real use is views that draw only what is needed, like those of
the workspaces and Emacs. This one is for moving through documents and doing things with them,
local and remote.

## How it works

- One document is in the middle, readable. What it links to is on one side, what links to
  it on the other. Nothing else is drawn.
- Clicking a neighbour goes there. Back, forward, and the trail you took.
- What you do with a document you do there: edit it, open it in Emacs, jump to a heading,
  create the file that a dead link points to.
- Typing finds any document by name.
- A remote document is the same kind of thing, fetched when you go to it.
- Nothing has to be watched beforehand: links are read when a document is opened, so the
  limit on files per folder doesn't matter here.

## Steps

1. [x] **Local Markdown.** Read, follow links, go back, find, edit. "What links here" comes
       from a light index of the links in all Markdown files of the folders you added.
2. [x] **GitHub.** Issues, pull requests and Markdown files in repositories, through `gh`.
3. [x] **Web pages**, as readable text, and PDFs as their pages. Nothing is fetched before you click.
   The documents around the one you read are drawn as a graph, or as lists. Websites are on the
   main graph too, and the view can show all of it that has to do with documents.
4. [ ] **Services with a login of their own**, such as Google Docs or Notion, one at a time.

Remote documents are read-only at first: writing back brings conflicts and permissions.

## Open

- Which service of step 4 comes first.
