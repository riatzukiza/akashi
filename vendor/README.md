# Code of others that Akashi changes

- `datascript/` is [Logseq's fork of DataScript](https://github.com/logseq/datascript) at
  `b08f3a38a7fa519571f488821ac14e1fd4f71b40`, which can keep a db on disk from ClojureScript.
  License: `datascript/LICENSE` (EPL).
- `me/tonsky/` is the tree it builds on, `org.clojars.tiensonqin/persistent-sorted-set` 0.1.2.
  License: `me/tonsky/persistent_sorted_set/LICENSE` (MIT). The jar is still needed for macros.

What is different here:

- `persistent_sorted_set.cljs`: pages of up to 256 entries, not 32 (`bits-per-level`).
- `storage.cljs`: `IPages`, so that a storage packs each page as soon as it is stored and holds on
  to the ones used last. It no longer notes which pages are unused, or which dbs were stored.
- All: `*warn-on-infer*` is off, as our build takes warnings for errors.

They come before the jar on the classpath, see `:source-paths` in `shadow-cljs.edn`.
