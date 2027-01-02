# From local commit to production

**This page is the reference for every project.** [A table](livraison-exigences.html) links each rule to its requirements.

## The main steps

**What are you changing?** The answer gives the path. Commands are run in the folder of the project you change.

**First, on your computer**: you code, you commit, and `bb local` starts the project locally so you can see your change.

**If you changed a rule, or how a project applies one**: [have it reviewed](#reviewing-the-rules-before-delivering) before you deliver.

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
<tr><td><nobr>&nbsp;&nbsp;<em>Duration</em></nobr></td><td align="center"><em>2 min 51, then 1 min 35 for <code>la</code> to run it</em></td><td align="center"><em>2 min 58</em></td><td align="center"><em>1 min 08</em></td><td align="center"><em>2 min 56</em></td></tr>
<tr><td><strong>Update consumer apps</strong></td><td></td><td></td><td>• wave by wave: <a href="#bb-propagate-give-a-library-to-the-projects-that-use-it"><code>bb propagate</code></a><br>• without stopping: <a href="#bb-propagate-give-a-library-to-the-projects-that-use-it"><code>bb propagate … --sequence</code></a></td><td></td></tr>
<tr><td><strong>Acceptance testing</strong></td><td>on <code>la</code></td><td>on laptop</td><td>on consumer apps</td><td>on consumer apps</td></tr>
<tr><td><strong>Trigger release</strong></td><td colspan="4" align="center"><strong><code>bb prod</code></strong> starts on GitHub:</td></tr>
<tr><td><nobr>&nbsp;&nbsp;• Deploy</nobr></td><td align="center"><a href="https://github.com/hephaistox/landing/actions/workflows/deploy.yml"><strong>X</strong></a></td><td align="center"><a href="https://github.com/hephaistox/escaliers-blues/actions/workflows/deploy.yml"><strong>X</strong></a></td><td align="center"></td><td align="center"></td></tr>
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

<br>

---

## How long until production everywhere?

The longest path is a change of auto-build: every project uses it.

| Case | Until production, without your acceptance testing |
| --- | --- |
| **At best**, with `--sequence`: nothing fails, no project to adapt | 8 to 10 min |
| **Wave by wave**, by default | the same steps, plus your acceptance testing after each wave |
| **Something fails** | the time to run the command again, about 5 min: 4 min 44 on 31 December 2026, with `bb chantier la --go` |

The case at best:

![A change of auto-build: at best 8 to 10 minutes of commands and checks, plus your acceptance testing](livraison-globale.svg)

- **All at once**: finishing a project unlocks all those that waited for it. They are prepared together, the short blue bars, and GitHub checks them together. The two static sites are among them.
- **In order**: a project moves once the one it depends on has moved. auto-network-design waits for auto-sim; no application waits for auto-sim.
- **Promote**: the three applications and the two static sites at the same time. One after the other, add about 6 min.
- **Not in the drawing**: monorepo and auto-socle, updated at the same time as auto-core. The tag comes last, and is not timed.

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
| **End, static site** | on `la`, until your `bb prod` | on `la`, until your `bb prod` |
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
| **① Rebase** | puts your work after the latest commits of the others | – | – | – | – |
| **Fast tests** | `bb bp`: format, lint, test; if they fail, nothing is sent | 50 s, with ① to the push | 13 s, with ① to the push | 14 s, with ① to the push | 1 min 13, with ① to the push |
| **② Squash** | turns your work commits into one, called A | – | – | – | – |
| **Push** | sends A to GitHub, on a branch `ship/…` | – | – | – | – |
| **③ GitHub checks** | all at the same time, so the longest one counts | **1 min 46** | **2 min 45** | **37 s** | **1 min 33** |
| • Commit validation | `bb gha` | 1 min 22 | 2 min 45 | 37 s | 1 min 33 |
| • Vulnerabilities | `bb vulns` | 1 min 08 | 48 s | 35 s | 24 s |
| • Dependencies up to date | `bb deps-check` | 20 s | 22 s | 11 s | 17 s |
| • Audit | `bb audit` | 1 min 46 | in Commit validation | | |
| • Links | `bb links` | 23 s | in Commit validation | | |
| **④ Fast-forward** | `la` or `main` moves to A | 15 s, on `la` | on `la`, not timed yet | 17 s | 10 s |
| **Wait for `la`** | until the trial environment runs A in good health | 1 min 35 | | | |
| **Open the site** | `bb local`, on your computer | | – | | |
| **Total** | | **4 min 26** | **2 min 58** | **1 min 08** | **2 min 56** |
| *Then, on its own* | Documentation, `bb docs` | | | 34 s | 56 s |

What happens to your commits at ① to ④. A new id means a new commit, to be tested; the same id means nothing to test again:

![Rebase, squash, test A, fast-forward: the commit before and after](livraison-operations.svg)

<details><summary><strong>Example: the whole timeline of an application, commit by commit</strong></summary>

![Applications: the timeline of a commit, from your computer to production](livraison-applications.svg)

Orange: you. Blue: a command. Black: the GitHub workflow running it. Small circles a, b, c: your work commits. A: the commit delivered, green once tested.

</details>

### bb propagate: give a library to the projects that use it

Each project names the exact commit of every library it uses. After `bb la`, the library is on `main`, but its consumers still use the former commit: this command moves them to the new one. That is how a release candidate gets tried for real.

Without it, they would wait for Monday's automatic update, and until then "Dependencies up to date" would refuse their own deliveries.

Run it at the root of the monorepo: `bb propagate auto_core`. It reads every project on GitHub: a commit still on your computer is delivered from its chantier first.

| Step | What it does | Duration |
| --- | --- | --- |
| **Pin** | in each consumer, its own `bb la --pins-only`: from the version published, in a temporary copy, one commit with the new commit of the library and the shared files, on its own branch. Your work in progress is not touched | ≈ 7 s per project, those of a wave together |
| **GitHub checks** | the same as for `bb la`, in every consumer at the same time | 1 min 37 |
| **Fast-forward** | each consumer moves once the projects it depends on have moved: `la` for an application or a static site, `main` for the others | – |
| **Try the sites** | once the wave is delivered, each site opens in your browser, one at a time: the static sites, served on your computer, then the applications, on `la` | – |

**It works wave by wave.** A wave is every project that waits for no other one: they all start at once. The command stops at the end of the wave, for your acceptance testing. Run the same command again for the next wave.

For a change of auto-build:

| Wave | Projects, all at once |
| --- | --- |
| **1** | auto-core, vigie, auto-socle, monorepo |
| **2**, unlocked by auto-core | auto-opti, landing, box63, agora, escaliers-blues, himalaya |
| **3**, unlocked by auto-opti | auto-sim |
| **4**, unlocked by auto-sim | auto-network-design |

| Command | What starts |
| --- | --- |
| `bb propagate auto_build` | the next wave |
| `bb propagate auto_build --sequence` | all the waves, one after the other, without stopping: for a small change |
| `bb propagate auto_build --only auto_core` | the project you name, refused if one of its dependencies is late |

- **A project has to be adapted**: it keeps its former version. Adapt it in a chantier, with the library when both change; they are delivered together.
- **A static site starts as soon as possible**, like any other project: in the wave after the projects it pins, or copies files from. Its trial environment is your computer. It is not online until `bb prod`, in its folder.
- **The sites are tried at the end**, as with `bb la` in a chantier: type `ok` when one is good, anything else leaves it to try.
- **The monorepo is one of the projects**: once it has moved, the root, where you run the command, is put on its new commit. With a change not committed, another branch or a commit of its own, the root is left as it is, and the command says so.
- **A private repository** is followed by (P) in what the command prints.
- **auto-build changes again on the way**: the projects already done are late again, and come back in the first wave.
- **On Mondays at 5:00 UTC**, the automatic update moves every project still late, static sites included.

An application stops on `la`, ready for acceptance testing. A static site stops on your computer, ready for acceptance testing. A library or a tool gets a new release candidate.

**The issues follow by themselves**: when `bb la` pushes, those the commits cite between brackets in their title, `… (#12)`, become « en cours », and those they close (`Closes #12`) « livraison en cours », in their label and in the GitHub projects. `bb prod` cleans up those it closed. For a work still in a chantier, `bb issues` at the root of the monorepo does the same for every project. It also puts every open issue in the GitHub project « Toutes les issues », its field « Projet » at « À trier » until you set it. Its field « Chantier » holds the name of the chantier an issue is treated in, and keeps it once the chantier is closed.

### bb prod: release it

Run it once your acceptance testing is done. It is your approval, and nothing is tested again.

| Kind | Step | What it does | Duration |
| --- | --- | --- | --- |
| **Application** | Deploy | checks `la` is healthy, moves `main` to the commit you tried | 16 s |
| | | puts it in production, checks it is healthy | 1 min 32 |
| | **Total** | | **1 min 48** |
| **Static site** | Deploy | checks the commit was validated, moves `main` to the commit you tried | not timed yet |
| | | prepares the tested copy (15 s), sends it to OVH (28 s), checks the site (6 s) | 49 s |
| | **Total** | | **about 1 min**, to time again |
| **Library** | Release | `bb prod 1.2.3`: puts the tag on the release candidate, publishes the version | not timed |
| **Tooling** | Release | the same, without users to wait for | not timed |

For a library, promote the applications that use it first, then the library.

**A library or a tool waits for what still runs on `main`**, its documentation included: run `bb prod 1.2.3` right after `bb la`, it names the workflows it waits for, one hour at most, then starts Release. Anything else that blocks the version is told at once, and nothing is started: a workflow that failed, an issue or a pull request labelled « bloquant », or this label missing in the repository. Other branches and pull requests are only named: the version is put on one commit, they change nothing to it.

**An application can also be released from the page of the vigie**, on a phone for example. Its button starts the same Deploy as `bb prod`: the same checks, the same commit, and `la` is switched off afterwards. It shows only when `la` is healthy and holds a validated commit that production does not have. For a static site, a library or a tool, use `bb prod`.

**`la` runs only between `bb la` and `bb prod`.** Once production is healthy on the new commit, `bb prod` switches `la` off, unless it received another commit meanwhile. The next `bb la` switches it on again, and tells you to try it once it is healthy. A weekly update or `bb propagate` switches it on too: it then stays on until your next `bb prod`.

<br>

---

## Reviewing the rules before delivering

A change of a rule of the [socle](https://github.com/hephaistox/auto-socle), of the way a project applies one, or of a decision in the specs of a project, is read by the maintainer **before** it is delivered: approving the idea is not approving its text.

| Step | Command, in the folder of the chantier | Duration |
| --- | --- | --- |
| **Read** | `bb decisions`: gathers what the chantier adds, changes or removes, committed or not, with the former text. At the root of the monorepo, it gathers every rule, and how each project applies it, as published, and does the same for every chantier open. The commands that open, complete, deliver or close a chantier do it by themselves | 19 s at the root, for 13 projects and 7 chantiers |
| **Judge** | in the review page: agreement or refusal, with a comment | you |
| **Write back** | `bb decisions --apply <file>`: writes each opinion beside its rule, and each text corrected in the review in its spec. It refuses one given on a text that changed since | not timed |
| **Commit** | `git commit`, the opinions only; they are delivered with the rest | – |

- **A refusal** is a correction to make before `bb la`, not after.
- **An agreement on a text that did not change** is not asked again.
- **Once code arrived**, on `la` for an application or a site, on `main` for a library or a tool, an agent reads the project, and writes in its audit issue, and in the review page, each rule the code contradicts.

[Reviewing the decisions](decisions.html) tells the details.

<br>

---

## Several projects at once: the chantier

When a change touches several projects, develop them together on your computer, and deliver once at the end. All of it is done in the folder of the chantier, where each project takes the others from their folder; [the README](https://github.com/hephaistox/monorepo#readme) tells more.

| Step | Command, in `chantiers/file` | What it does |
| --- | --- | --- |
| **Open** | at the root of the monorepo, `bb chantier open file auto-sim agora --issue auto-sim#12` | creates `chantiers/file`: a clone of each project, on a new branch `file` linked to its issue on GitHub, and a `CLAUDE.md` giving its issues, where its aim and its limits are written. On a project all the others share, `auto_build`, `auto_core` or `auto-socle`, those depending on it come too, unless `--alone` is given. Start Claude there |
| **Add a project** | `bb add landing` | clones it the same way, without touching the others |
| **See them all** | at the root, `bb chantier list` | each chantier with its projects, and for each its branch, its commits to deliver, its changes not committed and its stashes; then the projects in several chantiers |
| **See its state** | `bb status` | what is not committed, and the pins that are not the commits of the chantier |
| **Try** | `bb test` | runs the tests of every project on what is in the folders: the branch checked out, changes not committed included. `--only landing` for one project |
| **Review** | `bb decisions`, then `bb decisions --apply <file>` | when the specs changed: [your opinion on it](#reviewing-the-rules-before-delivering), written in the projects and committed |
| **Look** | `bb la` | shows the commits each project would deliver, and delivers nothing |
| **Deliver** | `bb la --go` | runs `bb la` in each project as soon as those it depends on are **pushed**, without waiting for their checks. Your commits are kept, not squashed, and each project takes the commits the others just pushed |
| **Follow** | at the root, `bb progress` | shows [where each project is](#where-each-project-is), step by step |
| **See production** | `bb prod` | shows what production would get of each application and static site, and changes nothing |
| **Release** | `bb prod --go` | runs `bb prod` in all of them at the same time; `--only landing` for one. A library or a tool: `bb prod 1.2.3` in its folder |
| **Close** | `bb close` | deletes the folder, and its branch on GitHub. Refused, and told why, as long as something is only there |

- **Commit on the branch of the chantier**, that has its name, in every folder you change. A folder left elsewhere is named by every command, and nothing is delivered until it is back.
- **The monorepo is a project like the others**: in the chantier when it has to change, and delivered after them all. The root of the monorepo, where you run the commands, then takes its new commit.
- **At the root, the same commands name the chantier**: `bb chantier test file`, `bb chantier la file --go`.
- **Everything is committed first**: a single change not committed in a project to deliver, and nothing leaves.
- **GitHub checks them all at the same time**, and each branch moves once its checks succeeded and the projects it depends on moved, as with `bb propagate`. The socle goes first: the checks of the others read the one online.
- **A rule added to the socle is classified in each project first**: `bb la` names the rules missing in `specs/socle.edn` of a project, in the chantier or not, and nothing leaves. Each project would refuse them as soon as the socle is online.
- **During the delivery, change nothing in the folders** of the projects not delivered yet, from another session either.
- **You try the sites at the end**, and no project waits for you. Each one opens in your browser, one at a time: the static sites, served on your computer, then the applications, the first whose `la` runs the commit delivered first, for 20 min at most. Type `ok` when it is good; anything else leaves it to try. Nothing is kept of your answers: run again, the command asks for every site that production does not have yet. None is in production until `bb prod --go`.
- **The last lines tell apart** the sites tried, those still to try, with their address, and the failures. A site that does not start on your computer is still to try, with the reason: `la` has it. Only a failure gives a code of failure.
- **Interrupted**, by Ctrl-C for example, every delivery stops, and the command tells where each project is: delivered, pushed, or not. What is pushed stays. Killed without a chance to stop them, it is the next one that does. Run the same command again: it goes on with what is left.
- **A failure** only holds back the projects that depend on it, stopped if they had started. Fix it and run the same command again: it goes on with what is left.

**How long it takes.** The delivery of 28 December 2026, twelve projects, took **26 min**. The command then tested everything on the computer first, and waited for a whole wave to be over before pushing the next one:

| Step | From | Duration |
| --- | --- | --- |
| Tests of all, on the computer (this step no longer exists) | 16:53:06 | 3 min 03 |
| auto-socle | 16:56:09 | 1 min 21 |
| auto-build | 16:57:30 | 1 min 08 |
| auto-core | 16:58:40 | 2 min 32 |
| auto-opti | 17:01:13 | 2 min 07 |
| box63, landing, agora, at the same time, `la` running included | 17:01:13 | 3 min 44, 4 min 26, 4 min 43 |
| auto-sim, that waited 2 min 36 for agora without depending on it | 17:05:57 | 3 min 39 |
| auto-network-design | 17:09:37 | 1 min 42 |
| escaliers-blues and himalaya checked, at the same time | 17:11:19 | 2 min 58 |
| Your acceptance testing of both | 17:14:17 | 1 min 53 |
| monorepo | 17:16:10 | 2 min 56 |

Each project is now pushed as soon as the ones it depends on are pushed. The same evening, eleven projects, auto-socle and monorepo being delivered apart, took **6 min 30**, plus your acceptance testing:

| Since the start | What happened |
| --- | --- |
| 1 min 33 | every project is on GitHub |
| 2 min 27 | auto-core and auto-opti are on `main`, the two static sites open for your acceptance testing |
| 4 min 55 | the other libraries are on `main`, box63 and agora run on `la` |
| 6 min 22 | landing, the last one, runs on `la` |

The delivery of 31 December 2026, eleven projects, landing left out, confirms the order and the durations. It took two runs: a Chrome froze in the tests of auto-core, and GitHub refused it. **6 min 39** until the monorepo was on `main`, then **4 min 44** for what auto-core held back:

| Since the start of the first run | What happened |
| --- | --- |
| 1 min 32 | auto-build is on `main` |
| 1 min 42 | auto-socle is on `main` |
| 2 min 19 | the ten projects before the monorepo are on GitHub, agora the last one |
| 2 min 44 | auto-core is refused: the five projects that depend on it are stopped, the others go on |
| 3 min 13, 3 min 27 | escaliers-blues, then himalaya, are on `la`, ready for your acceptance testing |
| 6 min 39 | the monorepo is on `main`: 1 min 14 to test it on the computer, 2 min for GitHub |

| Since the start of the second run | What happened |
| --- | --- |
| 1 min 52 | the projects left are on GitHub again |
| 2 min 59 | auto-core is on `main` |
| 3 min 09, 3 min 34, 3 min 57 | auto-opti, auto-sim, then auto-network-design are on `main` |
| 4 min 02 | agora is refused by its audit, for a real defect |
| 4 min 40 | box63 runs on `la` |

- **The longest checks on GitHub**: auto-sim 2 min 55, himalaya 2 min 39, escaliers-blues 2 min 10, auto-core, auto-network-design and the monorepo about 2 min, agora 1 min 47, auto-build 48 s.
- **Run without a terminal**, by an assistant for example, the command opens nothing: all the sites are still to try, with their address, and this is no failure. Run it again in a terminal, or try a static site by `bb local`, in its folder.

<br>

---

## Where each project is

`bb progress`, at the root of the monorepo, shows a short line for each project, in the order a delivery goes through them, and a column for each step: ✓ done, ▶ running, on a yellow background, ✗ failed, with its time.

| Column | What it tells |
| --- | --- |
| **commit**, **here** | the last commit pushed, and how many the chantiers still have to deliver |
| **push** | when it reached GitHub |
| **checks** | the critical ones, those its branch waits for |
| **branch** | `la` or `main`, once it has the commit |
| **others** | the actions nothing waits for: Documentation, CodeQL… |
| **la** | for an application, its deployment on Clever Cloud: ▶ since it started, ✓ once over; for a static site, ▶ local while it is served on this computer |
| **prod** | read the same way for every project: ✓ all is delivered, and since when; « 3 waiting », the commits that wait for `bb prod`. The production of a library is its last version, that of auto-socle and of the monorepo is their `main`, where they are used from. « main » alone: never released, what runs elsewhere is not known here |
| **version** | the last version of a library |

Under the table, what failed or runs is named.

Then comes a line for each chantier open: its projects with work, their branch between brackets, and how many commits are to deliver, **+3**, or the step reached once they leave, **▶ checks**, **✗ checks**, **✓ la**, read as above. Files not committed are counted: a delivery would refuse them. The projects without work are only counted, and a chantier without any work can be closed. What follows, `la` and production, is in the table of the projects.

In the terminal, each cell is a link, if the terminal knows them: a step leads to its page on GitHub, or to the run that failed or runs; **la** and **prod** lead to the site itself, **version** to its tag.

It is read on GitHub and on Clever Cloud, and updated in the terminal every 10 seconds until Ctrl-C; `--once` shows it once. Clever Cloud does not tell when a deployment ended: when the table did not see it end, ✓ comes with the time it started. It is never written in a file: this repository is public, some projects are not.

<br>

---

## If something goes wrong

- **A check fails**: nothing moves. Fix it, run the same command again.
- **`main` or `la` moved during the checks**: A has to be rebased, so it gets a new id and is tested again. `bb la` does it by itself; `bb propagate` must be run again.
- **A project fails in `bb propagate`**: it keeps its former pins, and still works. Only those that depend on it wait. Its copy is kept, to look into it.
- **Acceptance testing fails**: fix it, and start again from `bb la`.
- **The deployment fails**: run `bb prod` again, it resumes. For a static site, the old version stays online.
- **`bb prod` answers « Not published, nothing is started »**: the version is not out. Fix what it names, run the same command again.

<br>

---

## Common rules

- **Approval**: running `bb la` is an approval until the first failure. `bb prod` asks for a second one.
- **A commit that reached the main branch** is never changed. A fix is a new commit.
- **GitHub has the last word**: it starts from a clean copy. It only runs `bb gha`, which you can run on your computer. A new test is added there.
- **A new push** stops the checks of the previous one, never a deployment.
- **Each rule of the [socle](https://github.com/hephaistox/auto-socle)**, the rules shared by all projects, has a line in `specs/socle.edn`. GitHub refuses a commit when a line is missing, or when a gap has no open issue. On Mondays, an issue lists those to classify.
- **Durations** come from real deliveries: 28 December 2026 for `bb la`, the chantier and the review of the rules (landing, escaliers-blues, auto-build, monorepo), 24 and 25 December for the rest and the drawings (auto-core for `bb propagate`). They give an order of magnitude and do not update by themselves.
