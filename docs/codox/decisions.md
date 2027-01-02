# Reviewing the decisions

The socle sets rules for every project, and each project says how it applies them. `bb decisions` puts all of this side by side, so the decisions can be reviewed one by one, and writes the opinions of that review back in the specs.

**The specs are the only source.** What is reviewed is read from them, and the opinions go back into them. Everything else can be made again at any time.

## The steps

1. **Read**: `bb decisions` writes two files in `target/decisions`: in the directory of a chantier, what it changes; at the root of the monorepo, everything that is published, and beside it what every chantier open changes. `bb chantier open`, `add` and `close`, and `bb la --go` in a chantier, do the latter by themselves once they succeed.
2. **Judge**: a review page shows them, and exports the opinions as JSON. That page is not in this repository.
3. **Write back**: in the chantier, `bb decisions --apply <file>` has each project write its opinions beside the decisions they judge, by its own `bb socle --opinions`. A text corrected in the review is written in the spec first, agreed on as written.
4. **Deliver**: nothing is committed. Look at the changes with git, commit them, then deliver, [as any change](livraison.html#reviewing-the-rules-before-delivering).

> These files describe private projects. They stay in `target`, ignored by git: never commit nor publish them, nor a page made from them.

## Where the data comes from

Where the command runs tells what is read:

| Run | Projects read | As they are |
|---|---|---|
| at the root of the monorepo | every one of `bb projects`, the monorepo included | on GitHub, on the branch they arrive on: `la` for an application or a static site, `main` for the others |
| in a chantier | its clones | in their directory, committed or not; nothing is changed there |

| What | Read in |
|---|---|
| The rules: subject, statement, reason | the socle: its clone in the chantier when there is one, else its `main` on GitHub |
| How a project applies a rule: status, reason, proof | its `specs/socle.edn` |
| The issue following a gap | GitHub |
| The decisions of the project itself | its `.sysreq`, `.prd`, `.arch` and `.domain` files |

## Reviewing a chantier

Only what the chantier changes is shown, compared with the branch each clone left: what it adds, what it modifies, with the former text in `avant`, and what it removes. When the socle is in the chantier, its rules are among them, as decisions of `auto-socle`.

**Each is to be agreed on**, marked `en-cours`, until there is an agreement on that very text. An agreement on a removal is told by a line in the message of a commit: `Retrait accepté : REQ-VUE-003 2027-01-01 0123456789ab`. `--apply` gives the line, and writes it nowhere.

**An element changed in several chantiers** is told in the review of each, with the name of the others, in `aussi`: settle it before agreeing on either text.

The command tells the branch of each project, and the state of its specs, also in `etats` in `decisions.json`:

| State | In the file | Meaning |
|---|---|---|
| not committed | `non` | some specs, or the registry, are changed or new in the directory |
| not pushed | `commit` | commits change them that the branch of arrival does not have |
| pushed | `pousse` | they are as published |

It also names the projects that lack commits published since: rebase them to read those.

| File written | Content |
|---|---|
| `decisions.json` | every rule of the socle, with how each project it applies to applies it |
| `propres.json` | the decisions of each project, those its specs present as a choice being marked |

At the root, these are written too, all at once for the review page to miss no chantier:

| File written | Content |
|---|---|
| `chantier-<name>-decisions.json`, `chantier-<name>-propres.json` | the same two files for each chantier open, even one that changes no spec |
| `chantiers.json` | the names of the chantiers open: those with a directory in `chantiers` |

The files of a chantier closed since are removed. When one chantier can't be read, nothing is written. `genere`, in each `decisions.json`, is the time it was read.

In a chantier, both only have what it changes. To make the review up to date, run `bb decisions` again. `bb decisions <file>` writes elsewhere, `propres.json` going in the same directory.

## How an opinion comes back

An opinion is an agreement or a refusal, with its date and a comment if any.

| Decision judged | Where the opinion is written |
|---|---|
| A rule of the socle | `:avis`, in the entry of the rule in `specs/socle.edn`. An agreement goes in every project judged; a refusal in those it names, or in all of them when it names none |
| A decision of a project | a comment just above it, in its own file: `// avis : accord 2026-12-26 0123456789ab — comment` |

Opinions are written in the clones of the chantier, the ones that were read; those on other projects, or on the text of another chantier, are left to it, and told. To write one on a text already published, have its project in a chantier. A new opinion replaces the former one.

The file given to `--apply` holds one object per opinion:

| Field | Meaning |
|---|---|
| `id` | the rule judged, `REQ-CHD-001` for example |
| `data.v` | `accord` or `refus` |
| `data.le`, `data.c` | the date, the comment |
| `data.lu` | for each project, the fingerprint of what was read, `h` in the files |
| `data.non` | the projects a refusal is about |
| `data.d` | for a decision of a project only: the project `p`, the file `f` and the `id` of the decision |
| `data.corrige` | for a decision of a project, with `accord` only: the texts corrected, a list of `{"avant": …, "apres": …}` |

**A corrected text** is a statement, a reason or an acceptance criterion. `avant` is the whole former text, without the quotes, on one line; `apres` the new one, which can't hold a `"`: use « ». It is written in the place of the former one, and the agreement holds for the new text, so nobody reads it again. Nothing is committed. The spec is left as it was, and the command fails, when its text changed since it was read, when specy refuses the new one, or when the agreement can't be written. A rule of the socle is corrected once, in the specs of auto-socle.

## When an opinion is out of date

An opinion holds for the text that was read. It carries its fingerprint, so a change shows:

- **the rule changes**, in the socle;
- **the way it is applied changes**: its status, its reason, the issue following it, or the requirement setting it aside;
- **the text of the decision changes**, for a decision of a project.

A rule that is held is judged on its reason. When only its proof changes, the opinion still holds; without a reason, it is judged on its proof.

`--apply` never writes an opinion on something that changed: it leaves the entry as it is, names the decision and the project, writes the others, and fails. Run `bb decisions` again, and judge that decision again.

## When the code contradicts a rule

An opinion is about the rule and how it is applied, not about the code. An agent reads the code, in the cloud, one for each project:

| Question | Answer |
|---|---|
| When it starts | when code arrives on `la` for an application or a static site, on `main` for a library or a tool |
| What it reads | this project only, and the rules the change can touch: a proof naming a changed file, a classification changed, a finding still open |
| Where its findings go | the audit issue of the project, and the review page, under « Contredites par le code » |
| What it changes | nothing else: neither the code, nor the specs, nor the registry |

Nothing is asked from whoever reviews: a finding is corrected in a chantier, and the agent ticks it at the next arrival of code.

The agents are in [the scheduled tasks](https://claude.ai/code/routines), named « Audit <project> ». They all follow `tools/audit/consigne.md` and run `tools/audit/audit.py`, which they read beside the page, as `audit-consigne.md` and `audit.py.txt`: once one is changed here, send it there too.

## What holds these rules

The requirements REQ-DEC-001 to REQ-DEC-006 and REQ-DEC-008 to REQ-DEC-010, and REQ-DEC-013 to REQ-DEC-019, in the system requirements of the monorepo.
