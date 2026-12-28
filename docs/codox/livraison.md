# From local commit to production

**This page is the reference for every project.** [A table](livraison-exigences.html) links each rule to its requirements.

## The main steps

**What are you changing?** The answer gives the path. Commands are run in the folder of the project you change.

**First, on your computer**: you code, you commit, and `bb local` starts the project locally so you can see your change.

**Then**, depending on what you changed:

<table>
<thead><tr><th></th><th>An application</th><th>A static site</th><th>A library</th><th>Tooling</th></tr></thead>
<tbody>
<tr><td><strong>Projects</strong></td><td>landing, box63, agora</td><td>escaliers-blues, himalaya</td><td>auto-build, auto-core, auto-opti, auto-sim, auto-network-design</td><td>monorepo, auto-socle, vigie</td></tr>
<tr><td><strong>Your computer</strong></td><td colspan="4" align="center"><strong><code>bb la</code></strong> pushes your commit to GitHub, which runs:</td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Commit validation</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/commit_validation.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/commit_validation.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/commit_validation.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/commit_validation.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Vulnerabilities</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Dependencies up to date</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/deps_check.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/deps_check.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/deps_check.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/deps_check.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Audit</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/audit.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/commit_validation.yml"><strong>X</strong></a>&nbsp;*</td><td align="center"></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Links</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/links.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/commit_validation.yml"><strong>X</strong></a>&nbsp;*</td><td align="center"></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Documentation</nobr></td><td align="center"></td><td align="center"></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/docs.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/documentation.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;<em>Duration</em></nobr></td><td align="center"><em>1 min 49, plus fast tests</em></td><td align="center"><em>≈ 1 min 40</em></td><td align="center"><em>1 min 11</em></td><td align="center"><em>1 min 50</em></td></tr>
<tr><td><strong>Update consumer apps</strong></td><td></td><td></td><td>• wave by wave: <a href="#bb-propagate-give-a-library-to-the-projects-that-use-it"><code>bb propagate</code></a><br>• without stopping: <a href="#bb-propagate-give-a-library-to-the-projects-that-use-it"><code>bb propagate … --sequence</code></a></td><td></td></tr>
<tr><td><strong>Acceptance testing</strong></td><td>on <code>la</code></td><td>on laptop</td><td>on consumer apps</td><td>on consumer apps</td></tr>
<tr><td><strong>Trigger release</strong></td><td colspan="4" align="center"><strong><code>bb prod</code></strong> starts on GitHub:</td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Deploy</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/deploy.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/deploy_prod.yml"><strong>X</strong></a></td><td align="center"></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Release</nobr></td><td align="center"></td><td align="center"></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/release.yml"><strong>X</strong></a></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;<em>Duration</em></nobr></td><td align="center"><em>1 min 48</em></td><td align="center"><em>1 min 05</em></td><td align="center"><em>not timed</em></td><td align="center"><em>not timed</em></td></tr>
<tr><td><strong>End</strong></td><td><strong>in production</strong></td><td><strong>online</strong></td><td><a href="#bb-prod-release-it"><strong>tag</strong></a>, published</td><td><a href="#bb-prod-release-it"><strong>tag</strong></a></td></tr>
</tbody>
</table>

Each X opens the action on GitHub, for one project of its kind: landing, escaliers-blues, auto-build, monorepo.

\* For a static site, these checks run inside Commit validation.

- **Commit validation**: code style and tests (`bb gha`)
- **Vulnerabilities**: known flaws in dependencies and tools (`bb vulns`)
- **Dependencies up to date**: latest Hephaistox commits (`bb deps-check`); not in auto-socle
- **Audit**: accessibility and weight of the pages (`bb audit`; `bb browser-test` for a static site)
- **Links**: links to other sites answer (`bb links`)
- **Deploy**, an application: checks `la` is healthy, moves `main`, checks production
- **Deploy**, a static site: prepares the tested copy, sends it to OVH, checks the site
- **Documentation**: publishes the latest documentation, the only one online (`bb docs`), each time `main` moves; nothing waits for it; not in vigie
- **Release**: creates the tag and publishes the version (`bb deploy`), nothing is tested again

For a library or a tool, the commit brought to `main` by `bb la` is a **release candidate**, known by its id, `6ca859c` for example. The release can come later, after several of them.

*Until landing, agora, auto-opti, auto-sim and auto-network-design receive the latest auto-build, their commands are still called `bb try` (here `bb local`), `bb claude-ship` (`bb la`) and `bb claude-promote`, `bb claude-release` for a library (`bb prod`).*

<br>

---

## How long until production everywhere?

The longest path is a change of auto-build: every project uses it.

| Case | Until production, without your acceptance testing |
| --- | --- |
| **At best**, with `--sequence`: nothing fails, no project to adapt | 8 to 10 min |
| **Wave by wave**, by default | the same steps, plus your acceptance testing after each wave |
| **A project has to be adapted**: `--branch` | about the same: GitHub tests the adaptation on its branch (not timed yet) |
| **Something fails** | the time of a new `bb propagate`, about 5 min (estimated) |

The case at best:

![A change of auto-build: at best 8 to 10 minutes of commands and checks, plus your acceptance testing](livraison-globale.svg)

- **All at once**: finishing a project unlocks all those that waited for it. They are prepared together, the short blue bars, and GitHub checks them together.
- **In order**: a project moves once the one it depends on has moved. auto-network-design waits for auto-sim; no application waits for auto-sim.
- **Promote**: the three applications at the same time. One after the other, add about 4 min.
- **Not in the drawing**: escaliers-blues and himalaya, delivered by their own `bb la`. monorepo and auto-socle use auto-build as a tool only, and update their own pin. The tag comes last, and is not timed.

<br>

---

## Automatic updates

Two more paths, run by GitHub without you:

| | Dependencies | GitHub actions |
| --- | --- | --- |
| **What** | libraries, tools and Hephaistox projects used | the actions our workflows use |
| **When** | Mondays at 5:00 UTC; a security fix, at once | Mondays; a security fix, at once |
| **Proposed by** | Dependencies, with `bb deps` | Dependabot |
| **GitHub runs** | the same checks as `bb la` | the same checks as `bb la` |
| **Acceptance testing** | not | not |
| **Integrated by** | Dependencies | Dependabot merge |
| **Duration** | 2 to 4 min, checks included | up to 1 min, after the checks |
| **End, application** | on `la`, until your `bb prod` | on `la`, until your `bb prod` |
| **End, static site** | **online** | **online** |
| **End, library or tool** | **release candidate** | **release candidate** |

A new version waits 7 days before it is proposed, except for a security fix. GitHub also looks for vulnerabilities every day at 4:00 UTC, checks the dependencies on Mondays at 6:00 UTC, and runs the long tests of auto-build on Mondays at 7:00 UTC.

<br>

---

## The commands in detail

An empty cell: the step does not exist there. A dash: it was not timed.

### bb la: test and integrate

Run it in the folder of the project you changed. It turns your work into one tested commit.

| Step | What it does | Application | Static site | Library | Tooling |
| --- | --- | --- | --- | --- | --- |
| **① Rebase** | puts your work after the latest commits of the others | – | – | 1 s | 2 s |
| **Fast tests** | `bb bp`: format, lint, test; if they fail, nothing is sent | – | 8 s | 9 s | 31 s |
| **② Squash** | turns your work commits into one, called A | – | – | – | – |
| **Push** | sends A to GitHub, on a branch `ship/…` | – | – | 5 s | 3 s |
| **③ GitHub checks** | all at the same time, so the longest one counts | **1 min 37** | **1 min 27** | **41 s** | **1 min 03** |
| • Commit validation | `bb gha` | 1 min 15 | 1 min 27 | 33 s | 1 min 03 |
| • Vulnerabilities | `bb vulns` | 54 s | 1 min 05 | 41 s | 22 s |
| • Dependencies up to date | `bb deps-check` | 13 s | 24 s | 15 s | 12 s |
| • Audit | `bb audit` | 1 min 37 | in Commit validation | | |
| • Links | `bb links` | 29 s | in Commit validation | | |
| **④ Fast-forward** | `la` or `main` moves to A | 10 s, on `la` | later, by `bb prod` | 13 s | 10 s |
| **Open the site** | `bb local`, on your computer | | – | | |
| **Total** | | **1 min 49**, plus fast tests | **≈ 1 min 40** | **1 min 11** | **1 min 50** |
| *Then, on its own* | Documentation, `bb docs` | | | – | 56 s |

What happens to your commits at ① to ④. A new id means a new commit, to be tested; the same id means nothing to test again:

![Rebase, squash, test A, fast-forward: the commit before and after](livraison-operations.svg)

<details><summary><strong>Example: the whole timeline of an application, commit by commit</strong></summary>

![Applications: the timeline of a commit, from your computer to production](livraison-applications.svg)

Orange: you. Blue: a command. Black: the GitHub workflow running it. Small circles a, b, c: your work commits. A: the commit delivered, green once tested.

</details>

### bb propagate: give a library to the projects that use it

Each project names the exact commit of every library it uses. After `bb la`, the library is on `main`, but its consumers still use the former commit: this command moves them to the new one. That is how a release candidate gets tried for real.

Without it, they would wait for Monday's automatic update, and until then "Dependencies up to date" would refuse their own deliveries.

Run it at the root of the monorepo: `bb propagate auto_core`.

| Step | What it does | Duration |
| --- | --- | --- |
| **Pin** | in each consumer, writes the new commit of the library, in a commit on its own branch | ≈ 7 s per project, those of a wave together |
| **GitHub checks** | the same as for `bb la`, in every consumer at the same time | 1 min 37 |
| **Fast-forward** | each consumer moves once the projects it depends on have moved | – |

**It works wave by wave.** A wave is every project that waits for no other one: they all start at once. The command stops at the end of the wave, for your acceptance testing. Run the same command again for the next wave.

For a change of auto-build:

| Wave | Projects, all at once |
| --- | --- |
| **1** | auto-core, box63, vigie |
| **2**, unlocked by auto-core | auto-opti, landing, agora |
| **3**, unlocked by auto-opti | auto-sim |
| **4**, unlocked by auto-sim | auto-network-design |

| Command | What starts |
| --- | --- |
| `bb propagate auto_build` | the next wave |
| `bb propagate auto_build --sequence` | all the waves, one after the other, without stopping: for a small change |
| `bb propagate auto_build --only auto_core` | the project you name, refused if one of its dependencies is late |

- **A project has to be adapted**: commit the adaptation on a branch of that project, and add `--branch <name>`.
- **A static site is in no wave**, since reaching `main` puts it online. The command names those that are late. In the folder of the site: `bb deps` and `bb copy`, commit, then `bb la`, which starts it on your computer first.
- **auto-build changes again on the way**: the projects already done are late again, and come back in the first wave.
- **On Mondays at 5:00 UTC**, the automatic update moves every project still late, static sites included.

An application stops on `la`, ready for acceptance testing. A library or a tool gets a new release candidate.

### bb prod: release it

Run it once your acceptance testing is done. It is your approval, and nothing is tested again.

| Kind | Step | What it does | Duration |
| --- | --- | --- | --- |
| **Application** | Deploy | checks `la` is healthy, moves `main` to the commit you tried | 16 s |
| | | puts it in production, checks it is healthy | 1 min 32 |
| | **Total** | | **1 min 48** |
| **Static site** | Fast-forward | moves `main` to the commit you tried | 16 s |
| | Deploy | prepares the tested copy (15 s), sends it to OVH (28 s), checks the site (6 s) | 49 s |
| | **Total** | | **1 min 05** |
| **Library** | Release | `bb prod 1.2.3`: puts the tag on the release candidate, publishes the version | not timed |
| **Tooling** | Tag | `bb prod 1.2.3`: puts the tag on the release candidate | not timed |

For a library, promote the applications that use it first, then the library.

**`la` runs only between `bb la` and `bb prod`.** Once production is healthy on the new commit, `bb prod` switches `la` off, unless it received another commit meanwhile. The next `bb la` switches it on again, and tells you to try it once it is healthy. A weekly update or `bb propagate` switches it on too: it then stays on until your next `bb prod`.

<br>

---

## Several projects at once: the chantier

When a change touches several projects, develop them together on your computer, and deliver once at the end. While `chantier.edn` is at the root of the monorepo, each project it lists takes the others from their folder; [the README](https://github.com/hephaistox/monorepo#readme) tells how to write it.

| Step | Command, at the root of the monorepo | What it does |
| --- | --- | --- |
| **Try** | `bb chantier test` | runs the tests of every project on what is in the folders: the branch checked out, changes not committed included. `--only landing` for one project |
| **Look** | `bb chantier la` | shows the commits each project would deliver, and delivers nothing |
| **Deliver** | `bb chantier la --go` | runs all the tests, then `bb la` in each project, after those it depends on. Your commits are kept, not squashed, and each project takes the latest commits of the others |
| **See production** | `bb chantier prod` | shows what production would get of each application and static site, and changes nothing |
| **Release** | `bb chantier prod --go` | runs `bb prod` in all of them at the same time; `--only landing` for one. A library or a tool: `bb prod 1.2.3` in its folder |

- **Commit on the branch of the chantier**, when `chantier.edn` names one with `:branch`: the same in every folder you change. Without it, on the branch the project delivers to: `la` for an application, `main` for the others. A folder left elsewhere is named by every command, and nothing is delivered until it is back.
- **The monorepo is part of the chantier**: tested with the projects, and delivered after them all.
- **Everything is committed first**: a single change not committed in a project to deliver, or a test that fails, and nothing leaves.
- **During the delivery, change nothing in the folders** of the projects not delivered yet, from another session either.
- **Static sites come after the other projects**: each opens on your computer. Try them, then press Enter once for each. They are not online until `bb chantier prod --go`.
- **A failure** only holds back the projects that depend on it. Fix it and run the same command again: it goes on with what is left.
- **Once all is delivered**, `chantier.edn` becomes `chantier.closed.edn`, and everything comes from GitHub again. Rename it back to go on.

<br>

---

## Where each project is

`bb progress`, at the root of the monorepo, shows a line for each project: what is only on your computer, what `la` or `main` has and whether its checks succeeded, what production has and what waits for `bb prod`.

It is read on GitHub and updated in the terminal every 2 minutes, until Ctrl-C; `--once` shows it once. It is never written in a file: this repository is public, some projects are not.

<br>

---

## If something goes wrong

- **A check fails**: nothing moves. Fix it, run the same command again.
- **`main` or `la` moved during the checks**: A has to be rebased, so it gets a new id and is tested again. `bb la` does it by itself; `bb propagate` must be run again.
- **Acceptance testing fails**: fix it, and start again from `bb la`.
- **A static site: `main` moved since your acceptance testing**: `bb prod` refuses. Run `bb la` again.
- **The deployment fails**: run `bb prod` again, it resumes. For a static site, the old version stays online.

<br>

---

## Common rules

- **Approval**: running `bb la` is an approval until the first failure. `bb prod` asks for a second one.
- **A commit that reached the main branch** is never changed. A fix is a new commit.
- **GitHub has the last word**: it starts from a clean copy. It only runs `bb gha`, which you can run on your computer. A new test is added there.
- **A new push** stops the checks of the previous one, never a deployment.
- **Each rule of the [socle](https://github.com/hephaistox/auto-socle)**, the rules shared by all projects, has a line in `specs/socle.edn`. GitHub refuses a commit when a line is missing, or when a gap has no open issue. On Mondays, an issue lists those to classify.
- **Durations** come from real deliveries of 24 and 25 December 2026: landing, escaliers-blues, auto-build, monorepo; auto-core for `bb propagate`. They give an order of magnitude and do not update by themselves.
