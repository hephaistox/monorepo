# Reviewing the decisions

The socle sets rules for every project, and each project says how it applies them. `bb decisions` puts all of this side by side, so the decisions can be reviewed one by one, and writes the opinions of that review back in the specs.

**The specs are the only source.** What is reviewed is read from them, and the opinions go back into them. Everything else can be made again at any time.

## The steps

1. **Read**: `bb decisions` writes two files in `target/decisions`.
2. **Judge**: a review page shows them, and exports the opinions as JSON. That page is not in this repository.
3. **Write back**: `bb decisions --apply <file>` has each project write its opinions beside the decisions they judge, by its own `bb socle --opinions`.
4. **Deliver**: nothing is committed. Look at the changes with git, commit them, then deliver, [as any change](livraison.html#reviewing-the-rules-before-delivering).

> The two files describe private projects. They stay in `target`, ignored by git: never commit nor publish them, nor a page made from them.

## Where the data comes from

The projects are the monorepo itself and every git repository in its directory that has a `specs/socle.edn`.

| What | Read in |
|---|---|
| The rules: subject, statement, reason | the `main` branch of the socle on GitHub, by default |
| How a project applies a rule: status, reason, proof | its `specs/socle.edn` |
| The issue following a gap | GitHub |
| The decisions of the project itself | its `.sysreq`, `.prd`, `.arch` and `.domain` files |

**By default, only published work is read**: for each project, `main` on GitHub, or `la` when it has everything `main` has. A commit not pushed, or on another branch, is not seen.

**During a chantier**, when `chantier.edn` is at the root, its projects and its socle are read on the branch checked out in their directory, where it holds commits not published yet: what is in progress is reviewed before it is delivered. The other projects are read as published. The command names both, and `decisions.json` marks the first ones with `local?`. A change not committed is not seen.

**To review texts before delivering them**, `bb decisions --branch <name>` reads that local branch, in the socle and in each project where it holds work not published yet. The others are read as published: the branch was never there, or it was delivered. The command names both, and tells when the branch lacks commits published since.

| File written | Content |
|---|---|
| `decisions.json` | every rule of the socle, with how each project it applies to applies it |
| `propres.json` | the decisions of each project, those its specs present as a choice being marked |

To make the review up to date, run `bb decisions` again. `bb decisions <file>` writes elsewhere, `propres.json` going in the same directory.

## How an opinion comes back

An opinion is an agreement or a refusal, with its date and a comment if any.

| Decision judged | Where the opinion is written |
|---|---|
| A rule of the socle | `:avis`, in the entry of the rule in `specs/socle.edn`. An agreement goes in every project judged; a refusal in those it names, or in all of them when it names none |
| A decision of a project | a comment just above it, in its own file: `// avis : accord 2026-12-26 0123456789ab — comment` |

Opinions are written in the files as they are on your computer, on the branch checked out: after a review made with `--branch`, check that branch out first, and give the same `--branch` to `--apply`. During a chantier, without `--branch`, there is nothing to do: the branch read is the one checked out. Commit the opinions for the next `bb decisions` to see them. A new opinion replaces the former one.

The file given to `--apply` holds one object per opinion:

| Field | Meaning |
|---|---|
| `id` | the rule judged, `REQ-CHD-001` for example |
| `data.v` | `accord` or `refus` |
| `data.le`, `data.c` | the date, the comment |
| `data.lu` | for each project, the fingerprint of what was read, `h` in the files |
| `data.non` | the projects a refusal is about |
| `data.d` | for a decision of a project only: the project `p`, the file `f` and the `id` of the decision |

## When an opinion is out of date

An opinion holds for the text that was read. It carries its fingerprint, so a change shows:

- **the rule changes**, in the socle;
- **the way it is applied changes**: its status, its reason, the issue following it, or the requirement setting it aside;
- **the text of the decision changes**, for a decision of a project.

A rule that is held is judged on its reason. When only its proof changes, the opinion still holds; without a reason, it is judged on its proof.

`--apply` never writes an opinion on something that changed: it leaves the entry as it is, names the decision and the project, writes the others, and fails. Run `bb decisions` again, and judge that decision again.

## What holds these rules

The requirements REQ-DEC-001 to REQ-DEC-008, in the system requirements of the monorepo.
