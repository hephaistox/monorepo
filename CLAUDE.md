# Hephaistox monorepo (orchestration root)

This directory is **not a single repo**. Each subdirectory is its
**own independent git repo**, wired together by `deps.edn` `:git/sha` refs. This root is
only the orchestration layer: `monorepo/src/tasks/{local,latest,status,dirs,propagate,projects}.clj`
driven by the root `bb.edn`. Per-project detail lives in each project's **Specy files**
(`<project>/specs/<project>.{prd,sysreq,domain,arch}`), not in a per-project `CLAUDE.md`:
read them there, and don't create a `CLAUDE.md` in a project. A project's commands are in its
README. Keep this file about cross-repo mechanics.

All repos are cloned with an ssh key, never over https — temporary clones included.

## Projects & dependency DAG

All are publishable libs except `landing` (leaf app). Edges below are `deps.edn` deps
(consumed via `:git/sha`, or `:local/root` after `bb local`). `auto_build` is special:
it is consumed by **every** repo's `bb.edn`, not `deps.edn` (see Gotcha).

| repo         | role                                    | deps.edn → (hephaistox)                                          |
|--------------|-----------------------------------------|------------------------------------------------------------------|
| `auto_build` | shared lib — bb/cicd tooling            | (none)                                                           |
| `auto_core`  | shared lib — core utilities             | (none)                                                           |
| `auto_opti`  | shared lib — optimization               | auto_core                                                        |
| `auto_js`    | shared lib                              | auto_opti                                                        |
| `auto_web`   | shared lib — web (clj/cljc/cljs)        | cljc → auto_core; top → its own clj+cljc submodules (local/root) |
| `auto_sim`   | shared lib — simulation                 | auto_opti; auto_web (cljs-deps)                                  |
| `landing`    | **leaf app** — public website (uberjar) | auto_web clj/cljc/cljs                                           |

Build bottom-up: `auto_build`/`auto_core` → `auto_opti`/`auto_web` → `auto_js`/`auto_sim`
→ `landing`.

## local ↔ latest workflow

`bb <task> <project>` walks the target's monorepo deps transitively (`flatten-deps`
matches `com.github.hephaistox` coords) and rewrites **only `deps.edn`**:

- `bb local <p>`  — swaps a hephaistox `:git/sha`/`:git/url` dep to `:local/root`
  (pointing at the sibling dir) **when it needs to be**: its repo has a change in progress
  (besides `deps.edn`/`bb.edn`), its current commit is on no remote branch, or one of its own
  deps is local (taken by its sha, it would not see that change). A clean and pushed dep is
  pinned on its current commit instead. `--all` (or `-a`) makes every one local, as before.
  Use while developing across repos so edits are picked up without committing.
- `bb latest <p>` — reverse: drops `:local/root`, re-pins `:git/sha` to each sibling's
  **current local commit** (`actual-sha`), restoring `:git/url`/`:deps/root`. Use before
  pushing to publish-and-pin. It tells when that commit is on no remote branch: the pin
  builds here only until it is pushed.
- `bb latest <p> --remote` (or `-r`) — same walk, but each dep is pinned on the **latest
  commit of `main` on its remote** (`git ls-remote <url> refs/heads/main`): only published,
  merged commits, whatever the local checkouts. The url is `:hephaistox/url`, else
  `:git/url`, else `https://github.com/hephaistox/<project>.git`. Use it to re-pin consumers
  after merging a lib, e.g. in a worktree from `origin/main`.
- Either way, a dep whose sha can't be found (no `:hephaistox/dir` in local mode, unreadable
  remote) is reported and left as is; a dep without declared url gets no `:git/url`
  (tools.deps derives it from the `com.github` coordinate).
- A dep's directory is only its declared `:hephaistox/dir` (+ `:hephaistox/root`), never guessed:
  `local`/`latest` tell and leave as is a dep without one. `bb dirs <p>` writes the missing ones,
  found by a search of the sibling repo named after the alias (`auto-core` → `auto_core`), or of a
  sub project in a repo (`auto-web-cljc` → `auto_web/auto_web_cljc`, plus `:hephaistox/root`);
  none or several matches are reported, to be declared by hand.

Both also rewrite the `auto-build` tooling pin in each scanned project's **`bb.edn`**
(`:deps com.github.hephaistox/auto-build`): `local` → `:local/root "../auto_build"`,
`latest` → `:git/sha <auto_build HEAD>`, or its remote `main` with `--remote` (see below).

**Publish→pin loop: `bb propagate <p>`.** When a lib changes, commit it on its local `main` (or on a
branch, see below), then run `bb propagate <p>` from here. It pushes `<p>`, then walks its consumers
layer after layer of the topological order of the DAG (`deps.edn`, sub projects included, plus the
`bb.edn` auto-build pin): each one gets its hephaistox deps pinned on the commit just pushed upstream,
its shared files copied from it (`ext_src.edn`), formatted, **one** commit, and a push on its target
branch (`main`; `la` for landing, whose Deploy workflow promotes `la` to `main` by hand). A project
depending on two changed ones (auto-web on auto-build and auto-core) is pinned once, after both. It does
not wait for the CI between layers; `--watch` waits for all the runs at the end. Everything happens in
worktrees of `origin/<target>` in a temp directory laid out as the monorepo: local checkouts and
branches are untouched. `monorepo/propagate.edn` lists the projects it may push to (agora, vigie… are
never touched) and the target branches.
- **A change some consumers must adapt to**: give the adaptation, in each repo that needs one, a branch
  named like the change's (e.g. `nouvelle-option` in auto_build and auto_sim, developed with `bb local`),
  then `bb propagate auto_build --branch nouvelle-option`. A repo with that branch gets it rebased on its
  target, its pins on top, and is pushed only if `bb gha` passes locally.
- `--check` tests every project locally before its push (any doubt on "no regression"). A project not
  pushed (tests failing, rebase conflict, push refused) keeps its former pins, so it still works; the
  projects depending on it are skipped, and the worktrees are kept for a look.
- `--dry-run` prepares and shows every commit, pushes nothing, tests nothing (unpushed upstream commits
  can't be fetched by the tests).

## auto-build pin lives in bb.edn, not deps.edn

`auto-build` (the bb tooling) is declared only in each repo's **`bb.edn`**
(`:deps {com.github.hephaistox/auto-build {:git/sha …}}`), so it is **not** part of the
`deps.edn` dependency graph the scan walks. `bb local`/`bb latest` therefore handle it
separately, via dedicated `bb.edn` helpers in `project/deps.clj`
(`read-bb`/`update-bb-edn`/`bb-hephaistox-deps`) — `deps-edn-filename`/`read`/`write-edn`
remain `deps.edn`-only. The `bb-deps-to-local`/`bb-deps-to-latest` steps in
`tasks.local`/`tasks.latest` run once per scanned project.

Notes:
- The **root** `bb.edn` is not a scanned project, so its `auto-build` pin
  (`:local/root "auto_build"`) is left alone — that's what lets the tasks run on local
  tooling.
- `write-edn` reflows the whole file on write; a following `bb format` (which `bp` runs
  before push anyway) collapses the diff back to just the changed pin.

## Per-repo git lifecycle

A cross-cutting change = a **separate branch / commit / push in each affected repo**;
there is no umbrella commit. **No branch-naming convention** is enforced (repos sit on
unrelated names), except one shared name for the branches of a change `bb propagate --branch` brings
in (above).

## Root bb tasks (run from here)

- `bb projects`          — list the local git repos available as targets.
- `bb status <p>`        — for `<p>` and its transitive monorepo deps: report uncommitted
                           changes + deps whose pinned sha ≠ the sibling's actual sha, and
                           flag any `:local/root` deps. Run before pushing.
- `bb local <p> [--all]` — point `<p>`'s hephaistox deps at local siblings when needed, else pin
                           them on their current commit; `--all` for every one (dev).
- `bb latest <p>`        — re-pin `<p>`'s hephaistox deps to siblings' latest commits (publish).
- `bb latest <p> --remote` — re-pin them on the latest commit of each remote `main`.
- `bb dirs <p>`          — declare the missing `:hephaistox/dir` of `<p>`'s deps, found by search.
- `bb propagate <p> [--branch <name>] [--check] [--dry-run] [--watch]` — push `<p>` and re-pin its
                           consumers, layer after layer, one commit each (above).
- `bb test`              — tests of the monorepo tasks (`monorepo/test`).

`<p>` is a project **directory name** (e.g. `auto_opti`, `landing`).

## Notes

- `bb format` is idempotent on edn — safe to run after `local`/`latest` rewrites.
- The root `.zprintrc` (copy of auto_build's) lets zprint format the files `local`/`latest`
  rewrite from here: without one above its directory, zprint crashes.
