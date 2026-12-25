# From local commit to production

**This page is the reference for every project.** [A table](livraison-exigences.html) links each rule to its requirements.

## The main steps

**What are you changing?** The answer gives the path. Commands are run in the folder of the project you change.

**First, on your computer**: you code, you commit, and `bb try` starts the project locally so you can see your change.

**Then**, depending on what you changed:

<table>
<thead><tr><th></th><th>An application</th><th>A static site</th><th>A library</th><th>Tooling</th></tr></thead>
<tbody>
<tr><td><strong>Projects</strong></td><td>landing, box63, agora</td><td>escaliers-blues, himalaya</td><td>auto-build, auto-core, auto-opti, auto-sim, auto-network-design</td><td>monorepo, auto-socle, vigie</td></tr>
<tr><td><strong>Your computer</strong></td><td colspan="4" align="center"><strong><code>bb claude-ship</code></strong> pushes your commit to GitHub, which runs:</td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Commit validation</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/commit_validation.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/commit_validation.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/commit_validation.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/commit_validation.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Vulnerabilities</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/vulnerabilities.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Dependencies up to date</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/deps_check.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/deps_check.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/deps_check.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/deps_check.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Audit</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/audit.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/commit_validation.yml"><strong>X</strong></a>&nbsp;*</td><td align="center"></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Links</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/links.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/commit_validation.yml"><strong>X</strong></a>&nbsp;*</td><td align="center"></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Documentation</nobr></td><td align="center"></td><td align="center"></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/docs.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/monorepo/actions/workflows/documentation.yml"><strong>X</strong></a></td></tr>
<tr><td><nobr>&nbsp;&nbsp;<em>Duration</em></nobr></td><td align="center"><em>1 min 49, plus fast tests</em></td><td align="center"><em>≈ 1 min 40</em></td><td align="center"><em>1 min 11</em></td><td align="center"><em>1 min 50</em></td></tr>
<tr><td><strong>Update consumer apps</strong></td><td></td><td></td><td>• all at once: <a href="#bb-claude-propagate-give-a-library-to-the-projects-that-use-it"><code>bb claude-propagate</code></a><br>• project by project: <a href="#bb-claude-propagate-give-a-library-to-the-projects-that-use-it"><code>bb claude-propagate … --only</code></a></td><td></td></tr>
<tr><td><strong>Acceptance testing</strong></td><td>on <code>la</code></td><td>on laptop</td><td>on consumer apps</td><td>on consumer apps</td></tr>
<tr><td><strong>Trigger release</strong></td><td colspan="4" align="center"><strong><code>bb claude-promote</code></strong> starts on GitHub:</td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Deploy</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/deploy.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/deploy_prod.yml"><strong>X</strong></a></td><td align="center"></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Release</nobr></td><td align="center"></td><td align="center"></td><td align="center"><a href="https://github.com/hephaistox/auto-build/actions/workflows/release.yml"><strong>X</strong></a></td><td align="center"></td></tr>
<tr><td><nobr>&nbsp;&nbsp;<em>Duration</em></nobr></td><td align="center"><em>1 min 48</em></td><td align="center"><em>1 min 05</em></td><td align="center"><em>not timed</em></td><td align="center"><em>not timed</em></td></tr>
<tr><td><strong>End</strong></td><td><strong>in production</strong></td><td><strong>online</strong></td><td><a href="#bb-claude-promote-release-it"><strong>tag</strong></a>, published</td><td><a href="#bb-claude-promote-release-it"><strong>tag</strong></a></td></tr>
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
- **Documentation**: publishes the latest documentation, the only one online (`bb docs`); not in vigie
- **Release**: creates the tag and publishes the version (`bb deploy`), nothing is tested again

For a library or a tool, the commit brought to `main` by `bb claude-ship` is a **release candidate**, known by its id, `6ca859c` for example. The release can come later, after several of them.

*Not there yet: `bb claude-promote` for a library or a tool, the documentation of a library as soon as the release candidate, and acceptance testing on laptop for a static site that has not received the latest auto-build: until then, its `bb claude-ship` puts it online.*

<br>

---

## How long until production everywhere?

The longest path is a change of auto-build: every project uses it.

| Case | Until production, without your acceptance testing |
| --- | --- |
| **At best**: nothing fails, no project to adapt | 8 to 10 min |
| **A project has to be adapted**: `--branch` | about the same: GitHub tests the adaptation on its branch (not timed yet) |
| **Something fails** | the time of a new `bb claude-propagate`, about 5 min (estimated) |

The case at best:

![A change of auto-build: at best 8 to 10 minutes of commands and checks, plus your acceptance testing](livraison-globale.svg)

- **One after the other**: `bb claude-propagate` prepares the projects, the short blue bars.
- **In parallel**: GitHub checks them all at the same time.
- **In order**: a project moves once the one it depends on has moved. auto-network-design waits for auto-sim; no application waits for auto-sim.
- **Promote**: the three applications at the same time. One after the other, add about 4 min.
- **Not in the drawing**: monorepo and auto-socle use auto-build as a tool only, and update their own pin. The tag comes last, and is not timed.

<br>

---

## Automatic updates

Two more paths, run by GitHub without you:

| | Dependencies | GitHub actions |
| --- | --- | --- |
| **What** | libraries, tools and Hephaistox projects used | the actions our workflows use |
| **When** | Mondays at 5:00 UTC; a security fix, at once | Mondays; a security fix, at once |
| **Proposed by** | Dependencies, with `bb deps` | Dependabot |
| **GitHub runs** | the same checks as `bb claude-ship` | the same checks as `bb claude-ship` |
| **Acceptance testing** | not | not |
| **Integrated by** | Dependencies | Dependabot merge |
| **Duration** | 2 to 4 min, checks included | up to 1 min, after the checks |
| **End, application** | on `la`, until your `bb claude-promote` | on `la`, until your `bb claude-promote` |
| **End, static site** | **online** | **online** |
| **End, library or tool** | **release candidate** | **release candidate** |

A new version waits 7 days before it is proposed, except for a security fix. GitHub also looks for vulnerabilities every day at 4:00 UTC, checks the dependencies on Mondays at 6:00 UTC, and runs the long tests of auto-build on Mondays at 7:00 UTC.

<br>

---

## The commands in detail

An empty cell: the step does not exist there. A dash: it was not timed.

### bb claude-ship: test and integrate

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
| **④ Fast-forward** | `la` or `main` moves to A | 10 s, on `la` | later, by `bb claude-promote` | 13 s | 10 s |
| **Open the site** | `bb try`, on your computer | | – | | |
| **Total** | | **1 min 49**, plus fast tests | **≈ 1 min 40** | **1 min 11** | **1 min 50** |
| *Then, on its own* | Documentation, `bb docs` | | | – | 56 s |

What happens to your commits at ① to ④. A new id means a new commit, to be tested; the same id means nothing to test again:

![Rebase, squash, test A, fast-forward: the commit before and after](livraison-operations.svg)

<details><summary><strong>Example: the whole timeline of an application, commit by commit</strong></summary>

![Applications: the timeline of a commit, from your computer to production](livraison-applications.svg)

Orange: you. Blue: a command. Black: the GitHub workflow running it. Small circles a, b, c: your work commits. A: the commit delivered, green once tested.

</details>

### bb claude-propagate: give a library to the projects that use it

Each project names the exact commit of every library it uses. After `bb claude-ship`, the library is on `main`, but its consumers still use the former commit: this command moves them to the new one. That is how a release candidate gets tried for real.

Without it, they would wait for Monday's automatic update, and until then "Dependencies up to date" would refuse their own deliveries.

Run it at the root of the monorepo: `bb claude-propagate auto_core`.

| Step | What it does | Duration |
| --- | --- | --- |
| **Pin** | in each consumer, writes the new commit of the library, in a commit on its own branch | ≈ 7 s per project |
| **GitHub checks** | the same as for `bb claude-ship`, in every consumer at the same time | 1 min 37 |
| **Fast-forward** | each consumer moves once the projects it depends on have moved | – |

There are two ways to run it:

| | All at once | Project by project |
| --- | --- | --- |
| **When** | a small change, nothing to adapt | a big change, or projects to adapt |
| **Command** | `bb claude-propagate auto_build` | `bb claude-propagate auto_build --only auto_core` |
| **What moves** | every consumer | the project you name; the others keep the former version and still work |
| **Order** | handled by the command | the command refuses a project whose dependency is late, and ends with those that can come next |

**Project by project**, for a change of auto-build:

1. **Work on auto-build** until it is ready, then `bb claude-ship` in its folder. No consumer moves.
2. **Take one project that can come next.** If it has to be adapted, commit the adaptation on a branch of that project.
3. **Update it**: `bb claude-propagate auto_build --only auto_core`, with `--branch <name>` if you adapted it.
4. **Check it**, then go back to 2 with one of the projects the command names.

| Round | Projects that can be updated |
| --- | --- |
| **1** | auto-core, box63, escaliers-blues, himalaya, vigie |
| **2**, after auto-core | auto-opti, landing, agora |
| **3**, after auto-opti | auto-sim |
| **4**, after auto-sim | auto-network-design |

If auto-build has to change again on the way, the projects already done are late again: they come back in the list.

**On Mondays at 5:00 UTC**, the automatic update moves every project still late: finish before, or expect it.

An application stops on `la`, ready for acceptance testing. A static site goes **online** at once. A library or a tool gets a new release candidate.

### bb claude-promote: release it

Run it once your acceptance testing is done. It is your approval, and nothing is tested again.

| Kind | Step | What it does | Duration |
| --- | --- | --- | --- |
| **Application** | Deploy | checks `la` is healthy, moves `main` to the commit you tried | 16 s |
| | | puts it in production, checks it is healthy | 1 min 32 |
| | **Total** | | **1 min 48** |
| **Static site** | Fast-forward | moves `main` to the commit you tried | 16 s |
| | Deploy | prepares the tested copy (15 s), sends it to OVH (28 s), checks the site (6 s) | 49 s |
| | **Total** | | **1 min 05** |
| **Library** | Release | `bb claude-promote 1.2.3`: puts the tag on the release candidate, publishes the version | not timed |
| **Tooling** | Tag | `bb claude-promote 1.2.3`: puts the tag on the release candidate | not timed |

For a library, promote the applications that use it first, then the library.

<br>

---

## If something goes wrong

- **A check fails**: nothing moves. Fix it, run the same command again.
- **`main` or `la` moved during the checks**: A has to be rebased, so it gets a new id and is tested again. `bb claude-ship` does it by itself; `bb claude-propagate` must be run again.
- **Acceptance testing fails**: fix it, and start again from `bb claude-ship`.
- **A static site: `main` moved since your acceptance testing**: `bb claude-promote` refuses. Run `bb claude-ship` again.
- **The deployment fails**: run `bb claude-promote` again, it resumes. For a static site, the old version stays online.

<br>

---

## Common rules

- **Approval**: running `bb claude-ship` is an approval until the first failure. `bb claude-promote` asks for a second one.
- **A commit that reached the main branch** is never changed. A fix is a new commit.
- **GitHub has the last word**: it starts from a clean copy. It only runs `bb gha`, which you can run on your computer. A new test is added there.
- **A new push** stops the checks of the previous one, never a deployment.
- **Each rule of the [socle](https://github.com/hephaistox/auto-socle)**, the rules shared by all projects, has a line in `specs/socle.edn`. GitHub refuses a commit when a line is missing, or when a gap has no open issue. On Mondays, an issue lists those to classify.
- **Durations** come from real deliveries of 24 and 25 December 2026: landing, escaliers-blues, auto-build, monorepo; auto-core for `bb claude-propagate`. They give an order of magnitude and do not update by themselves.
