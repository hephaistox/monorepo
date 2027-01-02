# From local commit to production: the requirements

[From local commit to production](livraison.html) says what to do. This page says who holds each rule, and where to write a new one.

## Who holds what

**The socle says what is required, auto-build does it, each project says how it applies to itself.**

<table>
<tr><th>Place</th><th>What we put there</th><th>What we never put there</th></tr>
<tr><td><strong><a href="https://hephaistox.github.io/auto-socle/">auto-socle</a></strong></td><td>the rules shared by all projects of a kind, and why</td><td>the name of a project, code</td></tr>
<tr><td><strong><a href="https://github.com/hephaistox/auto-build/blob/main/specs/auto_build.sysreq">auto-build</a></strong></td><td>the shared commands and workflows that apply these rules</td><td>the folders, branches or choices of a project</td></tr>
<tr><td><strong><a href="monorepo-sysreq.html">monorepo</a></strong></td><td>what happens between projects: propagation, the chantier, and this page</td><td>what a project can do alone</td></tr>
<tr><td><strong>Each project</strong>, in <code>specs/</code></td><td>its own features, its settings, its exceptions with their reason</td><td>a copy of a rule of the socle</td></tr>
</table>

**An example, vulnerabilities:**

1. **auto-socle** requires every project to look for them (`socle:REQ-MAJ-004`).
2. **auto-build** provides `bb vulns` and the Vulnerabilities workflow (`auto-build:REQ-MNT-021`).
3. **Each project** runs them, and lists the alerts it sets aside, with the reason, in `vulns-ignore.edn`.

<br>

---

## Where do I write a new rule?

- **It is true for every project of a kind**, whatever the tool: auto-socle.
- **It says how a shared command behaves**: auto-build.
- **It is about several projects at once**: monorepo.
- **It is true for one project only**: that project.

<br>

---

## How a project follows the socle

1. It **adopts** the files of its kind, for example `socle_bibliotheque.sysreq` for a library. Their rules apply at once, future ones included: nothing is copied.
2. It **classifies each rule** in `specs/socle.edn`:
    - `:tenue`: the rule is followed; it gives the proof
    - `:ecart`: not yet; it gives the open issue
    - `:derogation`: the project sets it aside; it gives the reason, and its own requirement
    - `:sans-objet`: the project does not have what the rule is about; it gives the reason
3. `bb deps-check`, from auto-build, **refuses the commit** if a rule is not classified, or a gap has no open issue.

<br>

---

## Every rule of the page, and its requirements

If a requirement contradicts [the page](livraison.html), the requirement is the one to fix (`socle:REQ-LIV-010`). The prefix tells who holds it: `socle:`, `auto-build:`, or none for the monorepo. `bb delivery-check` refuses a section without a requirement, a requirement that does not exist, and a requirement on delivery told neither by a rule of the page nor by [the list of the details](#what-the-page-does-not-tell).

| Section | Rule | Requirements |
| --- | --- | --- |
| The main steps | The path depends on the kind of project changed | `socle:REQ-LIV-010` |
| How long until production everywhere? | Every consumer gets the change, each one after its dependencies; those a same one unlocks are prepared together | `REQ-PPG-001`, `REQ-PPG-016`, `REQ-PPG-020` |
| Automatic updates | Robots propose every week, and integrate by themselves once every check of the project succeeded | `auto-build:REQ-MNT-005`, `auto-build:REQ-MNT-012`, `socle:REQ-MAJ-001`, `socle:REQ-MAJ-002`, `socle:REQ-MAJ-005`, `socle:REQ-MAJ-006`, `auto-build:REQ-SOC-002` |
| Automatic updates | A version waits 7 days, except for a security fix | `socle:REQ-MAJ-007`, `auto-build:REQ-MNT-022` |
| Automatic updates | The validated commit is the one that arrives; if the branch moved, the update is rebased and validated again | `socle:REQ-MAJ-006`, `socle:REQ-MAJ-010`, `REQ-LVR-002` |
| Automatic updates | Every day, a vulnerability starts its fix, or an issue gives the line to write | `socle:REQ-MAJ-003`, `auto-build:REQ-MNT-021`, `auto-build:REQ-MNT-027`, `REQ-OTL-004` |
| The commands in detail | A tested commit moves on unchanged; if the branch moved, it is rebased and tested again | `auto-build:REQ-SHP-003` |
| The commands in detail | A commit is validated on a branch before reaching `main`, unchanged | `socle:REQ-DPT-010`, `socle:REQ-CHD-002`, `socle:REQ-CHD-015`, `auto-build:REQ-SHP-003` |
| The commands in detail | GitHub refuses on `main` a commit that is not validated | `socle:REQ-DPT-009`, `REQ-LVR-001` |
| The commands in detail | The documentation of the monorepo is published each time `main` changes | `socle:REQ-LIV-005`, `socle:REQ-LIV-006`, `REQ-DOC-001` |
| The commands in detail | A change is validated on a branch, then `main` moves to that same commit | `auto-build:REQ-SHP-003`, `auto-build:REQ-MNT-031`, `socle:REQ-DPT-001` |
| The commands in detail | Consumers pin the commit as soon as it is on its branch; each one moves only after its dependencies | `auto-build:REQ-MNT-032`, `REQ-PPG-016` |
| The commands in detail | A wave is every late project that waits for no other one; `--sequence` does all the waves | `REQ-PPG-019`, `REQ-PPG-022` |
| The commands in detail | With `--only`, only the named consumer moves, after those it depends on | `REQ-PPG-018` |
| The commands in detail | A static site starts once the projects it pins or copies files from are ready; checked, it is tried on the computer with the other sites, and `bb prod` puts it online | `REQ-PPG-021`, `REQ-CHA-023`, `auto-build:REQ-SHP-011`, `auto-build:REQ-SHP-021` |
| The commands in detail | Each consumer takes the last versions by its own command, from its published version, in a temporary copy: the work in progress is not touched | `REQ-PPG-003`, `REQ-OTL-007`, `auto-build:REQ-SHP-018`, `auto-build:REQ-SHP-019` |
| The commands in detail | Once the monorepo has moved, the root is put on its new commit, unless work is under way there | `REQ-PPG-024` |
| The commands in detail | A private repository is followed by (P) | `REQ-PPG-023` |
| The commands in detail | A candidate only comes from a validated commit, and nothing in the repository blocks it | `socle:REQ-BIB-008`, `auto-build:REQ-PUB-002`, `auto-build:REQ-PUB-011`, `auto-build:REQ-PUB-015`, `auto-build:REQ-SHP-005` |
| The commands in detail | The documentation of a library is published each time `main` changes, and nothing waits for it | `socle:REQ-BIB-012`, `auto-build:REQ-DOC-010` |
| The commands in detail | Each consumer is pinned on the commit and tested, an adaptation too, on its branch, before its main branch moves | `socle:REQ-BIB-006`, `REQ-PPG-001`, `REQ-PPG-002`, `REQ-PPG-005`, `REQ-PPG-006`, `REQ-PPG-013` |
| The commands in detail | The issues a work cites or closes show it, in their label and in the GitHub projects | `auto-build:REQ-SHP-024`, `REQ-VUE-005` |
| The commands in detail | `bb prod` of a library or a tool waits for the workflows running on `main`, one hour at most, and tells at once what else blocks the version | `auto-build:REQ-SHP-023` |
| The commands in detail | The final version waits until every consumer has validated this commit on its `main` | `socle:REQ-BIB-009`, `socle:REQ-BIB-016`, `auto-build:REQ-PUB-012`, `auto-build:REQ-PUB-013`, `auto-build:REQ-PUB-014` |
| The commands in detail | The final tag is put on the commit that was tried, and never changes | `socle:REQ-BIB-010`, `socle:REQ-BIB-011`, `auto-build:REQ-PUB-006`, `auto-build:REQ-PUB-008`, `auto-build:REQ-PUB-012`, `REQ-LVR-004` |
| The commands in detail | An approval is always asked for, once the candidate is tried everywhere; it covers the production of the applications and the final version | `auto-build:REQ-SHP-007` |
| The commands in detail | A static site follows the path of an application, `la` then `main`; its `la` is tried on the computer, and `bb prod` puts it online | `auto-build:REQ-SHP-003`, `auto-build:REQ-SHP-011` |
| The commands in detail | Only the copy tested the same day is sent, otherwise it is built and tested again; on failure, the old version stays online | `socle:REQ-CHD-002` |
| The commands in detail | A test checks that the online site has the right version | `socle:REQ-CHD-017` |
| The commands in detail | A pull request, then `la`, then `main`, on the same commit | `socle:REQ-CHD-007`, `socle:REQ-CHD-008`, `socle:REQ-CHD-009`, `auto-build:REQ-SHP-006` |
| The commands in detail | The promotion waits for an approval, after acceptance testing on `la` | `socle:REQ-CHD-015`, `auto-build:REQ-SHP-006` |
| The commands in detail | The promotion refuses a commit that is not validated or not healthy on `la`, and checks the production settings | `socle:REQ-CHD-002`, `socle:REQ-CHD-013`, `socle:REQ-TST-007`, `auto-build:REQ-SHP-006` |
| The commands in detail | A test checks that production has the right version | `socle:REQ-CHD-017` |
| The commands in detail | `la` is switched off once production is healthy on its commit, and tried only once it is healthy | `socle:REQ-CHD-020`, `auto-build:REQ-SHP-015`, `auto-build:REQ-SHP-016` |
| Reviewing the rules before delivering | Every rule, and how each project applies it, is gathered to be reviewed, as published | `REQ-DEC-001`, `REQ-DEC-004`, `REQ-DEC-008` |
| Reviewing the rules before delivering | A chantier is reviewed apart: only what it changes, with the former text, and what another chantier changes too | `REQ-DEC-009`, `REQ-DEC-010` |
| Reviewing the rules before delivering | At the root, every chantier open is gathered too, with the time it was read | `REQ-DEC-015`, `REQ-DEC-016` |
| Reviewing the rules before delivering | Opening, completing, delivering or closing a chantier prepares the review | `REQ-DEC-017` |
| Reviewing the rules before delivering | An opinion is written beside its rule, and refused when the text changed since | `REQ-DEC-002`, `REQ-DEC-003`, `REQ-DEC-005` |
| Reviewing the rules before delivering | A text corrected in the review is written in the spec with the agreement; left as it was when it changed since, or when specy refuses it | `REQ-DEC-013`, `REQ-DEC-014` |
| Reviewing the rules before delivering | Once code arrived, an agent reads the project delivered, and writes in its audit issue each rule the code contradicts | `REQ-DEC-018`, `REQ-DEC-019` |
| Several projects at once: the chantier | The projects of `chantier.edn` take each other, and the socle, from their folder; nothing is changed in their files | `auto-build:REQ-DEV-011`, `auto-build:REQ-DEV-013`, `auto-build:REQ-DEV-015` |
| Several projects at once: the chantier | A chantier has its own folder, with a clone of each project on its branch; a project can be added later | `REQ-CHA-010`, `REQ-CHA-011` |
| Several projects at once: the chantier | A chantier on a project all the others share has them all, so that they are tried together before | `REQ-CHA-020` |
| Several projects at once: the chantier | The REPL started by Emacs takes the clones of the chantier | `REQ-CHA-021` |
| Several projects at once: the chantier | A chantier is opened for issues, and each branch is linked to one; its name is on them in the GitHub project | `REQ-CHA-015`, `REQ-CHA-017` |
| Several projects at once: the chantier | The chantiers are listed, with the work each project holds and the projects in several of them | `REQ-CHA-012` |
| Several projects at once: the chantier | A task runs in every project, each one after those it depends on | `REQ-CHA-001`, `REQ-CHA-002` |
| Several projects at once: the chantier | What production would get is shown first; once approved, each application and static site goes there by its own `bb prod` | `REQ-CHA-007`, `REQ-OTL-007` |
| Several projects at once: the chantier | A version is never published from the chantier | `REQ-CHA-003` |
| Several projects at once: the chantier | What would leave is shown first; nothing leaves without approval, or with a change not committed | `REQ-CHA-004` |
| Several projects at once: the chantier | Each project is delivered by its own `bb la` as soon as those it depends on are pushed, and its branch moves after theirs; a failure only holds back those that depend on it | `REQ-CHA-005`, `REQ-OTL-007`, `auto-build:REQ-SHP-013`, `auto-build:REQ-SHP-017` |
| Several projects at once: the chantier | Once all is delivered, the sites are opened one by one in a terminal, the static sites then the applications; `ok` says the trial is good | `REQ-CHA-023` |
| Several projects at once: the chantier | At the end, the sites tried, those still to try with their address, and the failures are told apart; only a failure gives a code of failure | `REQ-CHA-024` |
| Several projects at once: the chantier | A delivery interrupted stops every program it started, undoes nothing of what is pushed, and tells where each project is | `REQ-CHA-025` |
| Several projects at once: the chantier | The socle does not leave while a project has not classified one of its rules: each would refuse it at once | `REQ-CHA-022` |
| Several projects at once: the chantier | A project left on another branch than the one of the chantier is named, and nothing is delivered | `REQ-CHA-008`, `auto-build:REQ-DEV-017` |
| Several projects at once: the chantier | The monorepo is in a chantier as a project is, and delivered after them all | `REQ-CHA-009` |
| Several projects at once: the chantier | A chantier is closed on request, and only when nothing would be lost | `REQ-CHA-006`, `REQ-CHA-014` |
| Several projects at once: the chantier | From the folder of a chantier, a command is about it, without naming it | `REQ-CHA-016` |
| Where each project is | Each step of every project, up to production, is read when asked for, and never written | `REQ-VUE-004` |
| Where each project is | Under the projects, a line for each chantier open: its projects with work, the commits to deliver or the step reached, the files not committed, and how many have no work | `REQ-VUE-007` |
| If something goes wrong | Each command can be run alone, to resume after a failure | `auto-build:REQ-SHP-005`, `auto-build:REQ-SHP-008` |
| If something goes wrong | A project that fails in a propagation keeps its former pins, and only those depending on it wait; its copy is kept | `REQ-PPG-007`, `REQ-PPG-012` |
| If something goes wrong | `bb prod` can be run alone after a failure | `auto-build:REQ-SHP-008` |
| Common rules | Work commits never leave the computer; `bb la` squashes them into one per feature | `auto-build:REQ-SHP-001`, `auto-build:REQ-SHP-002` |
| Common rules | A commit pushed on the main branch is never changed | `socle:REQ-DPT-009` |
| Common rules | Tasks have the same name in every project | `socle:REQ-LIV-010` |
| Common rules | `bb bp` passes before pushing | `auto-build:REQ-QUA-010`, `auto-build:REQ-SHP-001` |
| Common rules | "Commit validation" only runs `bb gha`: when it fails, the same command runs the same checks on the computer | `socle:REQ-DPT-001`, `auto-build:REQ-QUA-013`, `REQ-LVR-003` |
| Common rules | Pins and rules of the socle are checked | `socle:REQ-MAJ-009`, `auto-build:REQ-MNT-002`, `auto-build:REQ-MNT-003`, `auto-build:REQ-MNT-011`, `auto-build:REQ-MNT-016` |
| Common rules | Vulnerabilities are looked for | `socle:REQ-MAJ-004`, `auto-build:REQ-MNT-021`, `auto-build:REQ-MNT-028` |
| Common rules | Each rule of the socle has a line in the registry; without it, or without an open issue for a gap, the commit is refused | `socle:REQ-DPT-004`, `socle:REQ-DPT-017`, `auto-build:REQ-MNT-017`, `auto-build:REQ-MNT-018` |
| Common rules | The rules to classify are listed every Monday, and told before pushing | `auto-build:REQ-MNT-019`, `auto-build:REQ-MNT-020`, `auto-build:REQ-SHP-004` |
| Common rules | Running `bb la` is an approval for what follows, until the first failure; `bb prod` asks for a second one | `auto-build:REQ-SHP-001`, `auto-build:REQ-SHP-003`, `auto-build:REQ-SHP-006`, `auto-build:REQ-SHP-007` |
| Common rules | The results of GitHub are the reference, from a clean copy | `socle:REQ-DPT-001`, `socle:REQ-CHD-001` |
| Common rules | A branch moves by fast-forward to the validated commit; if it moved, the commit is rebased and validated again, or the propagation is to be run again | `auto-build:REQ-SHP-003`, `socle:REQ-MAJ-006`, `REQ-PPG-010`, `REQ-PPG-016` |
| Common rules | A new push stops the validation of the previous one, never a deployment | `auto-build:REQ-SOC-002` |

<br>

---

## What the page does not tell

These requirements are about delivery, but change nothing in what the page says to do. A new one goes in the table above, or here with its reason.

| Requirement | Why the page does not tell it |
| --- | --- |
| `REQ-PPG-004` | the list of the projects a propagation may push to, in `projects.edn` |
| `REQ-PPG-011` | an option to look before pushing: nothing is delivered |
| `REQ-PPG-014` | how the shared files are copied |
| `REQ-PPG-015` | an option to leave a project aside, as if it were not in the list |
| `REQ-CHA-013` | what the command refuses, leaving everything as it was |
| `REQ-CHA-018` | how a clone of a chantier gets the settings of the computer |
| `REQ-PPG-017` | speed only: the projects are read at the same time |
| `auto-build:REQ-SHP-009` | a protection of every push, that asks for nothing when no secret is there |
| `auto-build:REQ-SHP-010` | what the command tells when GitHub refuses |
| `auto-build:REQ-SHP-012` | an option for the delay the projects have to take a commit |
| `auto-build:REQ-SHP-014` | how a delivery sets the chantier apart |
| `auto-build:REQ-SHP-022` | what the command waits for when GitHub refuses for a while |
| `auto-build:REQ-SHP-026` | what a delivery that failed leaves on GitHub, deleted by the next one |
| `auto-build:REQ-SHP-025` | what the message keeps when commits are squashed: the removals agreed |
| `auto-build:REQ-SHP-020` | an option to test on the computer too, what GitHub checks anyway |
| `auto-build:REQ-PUB-001` | the arguments the command asks for |
| `auto-build:REQ-PUB-009` | how the tag reaches GitHub |
| `auto-build:REQ-PUB-010` | a protection: a version is only published by its workflow |
