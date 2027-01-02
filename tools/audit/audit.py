"""Ce que l'agent d'audit fait sans juger (REQ-DEC-018, REQ-DEC-019) : choisir les règles à relire, puis écrire ses verdicts.

  python3 audit.py choisir <projet> <branche>   écrit travail.json, les règles que le changement peut toucher
  python3 audit.py ecrire <projet>              lit verdicts.json, écrit sortie/audit-<projet>.json

AUDIT_TRAVAIL : son dossier, où page/audit-<projet>.json est le résultat en ligne. AUDIT_DEPOTS : celui des clones."""
import datetime
import json
import os
import re
import subprocess
import sys

TRAVAIL = os.environ.get("AUDIT_TRAVAIL", "/home/user/audit-tmp")
DEPOTS = os.environ.get("AUDIT_DEPOTS", "/home/user")
VERDICTS = ("ok", "faux", "preuve", "invérifiable")
REGISTRE = "specs/socle.edn"


def lire(fichier):
    with open(f"{TRAVAIL}/{fichier}", encoding="utf-8") as f:
        return json.load(f)


def ecrire(fichier, valeur):
    chemin = f"{TRAVAIL}/{fichier}"
    os.makedirs(os.path.dirname(chemin), exist_ok=True)
    with open(chemin, "w", encoding="utf-8") as f:
        json.dump(valeur, f, ensure_ascii=False, indent=1)


def git(projet, *args):
    return subprocess.run(
        ["git", "-C", f"{DEPOTS}/{projet}", *args], capture_output=True, text=True, check=True
    ).stdout


def classements(texte):
    """{règle: son entrée du registre}."""
    morceaux = re.split(r'^\s*\{?"(REQ-[A-Z]+-\d+)"\s*$', texte, flags=re.M)
    return {r: " ".join(e.split()) for r, e in zip(morceaux[1::2], morceaux[2::2])}


def declare(entree):
    """Ce que le projet déclare. La raison d'une règle tenue redit la règle : la reformuler ne change rien à vérifier."""
    s = statut(entree)
    noms = ("preuve", "detail", "par") + (() if s == "tenue" else ("raison",))
    return (s, *(champ(entree, n) for n in noms))


def champ(entree, nom):
    trouve = re.search(rf':{nom}\s+"((?:[^"\\]|\\.)*)"', entree)
    return re.sub(r"\\(.)", r"\1", trouve[1]) if trouve else ""


def statut(entree):
    trouve = re.search(r":statut\s+:([\w-]+)", entree)
    return trouve[1] if trouve else ""


def texte(entree):
    """Le classement tel que la page le montre : un constat ne vaut que pour lui."""
    return {"s": statut(entree), "t": champ(entree, "raison") or champ(entree, "preuve")}


def enonces():
    """{règle: son texte dans le socle}, lu sur main : les clones du cloud sont en retard."""
    textes = {}
    for fichier in git("auto-socle", "ls-tree", "--name-only", "origin/main").splitlines():
        if fichier.endswith(".sysreq"):
            contenu = git("auto-socle", "show", f"origin/main:{fichier}")
            morceaux = re.split(r'^  (REQ-[A-Z]+-\d+) (?=")', contenu, flags=re.M)
            textes.update(zip(morceaux[1::2], (m.strip() for m in morceaux[2::2])))
    return textes


def choisir(projet, branche):
    page = lire(f"page/audit-{projet}.json")
    for depot in {projet, "auto-socle"}:
        git(depot, "fetch", "-q", "origin", "+refs/heads/*:refs/remotes/origin/*")
    sha = git(projet, "rev-parse", f"origin/{branche}").strip()
    # Un commit réécrit n'est plus sur une branche, mais GitHub le donne encore.
    git(projet, "fetch", "-q", "origin", page["lu"])
    avant = classements(git(projet, "show", f"{page['lu']}:{REGISTRE}"))
    entrees = classements(git(projet, "show", f"{sha}:{REGISTRE}"))
    modifies = [
        f for f in git(projet, "diff", "--name-only", page["lu"], sha).splitlines() if f != REGISTRE
    ]
    textes, constats, travail = enonces(), page["constats"], []
    for regle, entree in entrees.items():
        if statut(entree) == "ecart":
            continue
        ancien = constats.get(regle)
        if ancien and ancien["v"] in ("faux", "preuve"):
            pourquoi = "constat encore ouvert"
        elif regle not in avant or declare(avant[regle]) != declare(entree):
            pourquoi = "classement modifié"
        elif cites := [f for f in modifies if cite(entree, f)]:
            pourquoi = "preuve modifiée : " + ", ".join(cites)
        else:
            continue
        travail.append(
            {"id": regle, "pourquoi": pourquoi, "regle": textes.get(regle, ""), "classement": declare(entree), "avant": ancien}
        )
    ecrire("travail.json", travail)
    ecrire("etat.json", {"sha": sha, "branche": branche})
    print(f"{projet} {sha[:9]} : {len(modifies)} fichiers modifiés, {len(travail)} règles à relire")


def cite(entree, fichier):
    """Le chemin, ou le nom du fichier seul, comme un mot entier."""
    return any(
        re.search(rf"(?<![\w./-]){re.escape(nom)}(?![\w-])", entree) for nom in (fichier, os.path.basename(fichier))
    )


def ecrire_verdicts(projet):
    page, etat = lire(f"page/audit-{projet}.json"), lire("etat.json")
    attendus = {t["id"] for t in lire("travail.json")}
    verdicts = {v["id"]: v for v in lire("verdicts.json")}
    if attendus != set(verdicts):
        sys.exit(f"Verdicts manquants ou en trop : {sorted(attendus ^ set(verdicts))}")
    entrees = classements(git(projet, "show", f"{etat['sha']}:{REGISTRE}"))
    anciens = page["constats"]
    constats = {r: c for r, c in anciens.items() if r in entrees and statut(entrees[r]) != "ecart"}
    for regle, verdict in verdicts.items():
        v, c = verdict["v"], verdict.get("c", "").strip()
        if v not in VERDICTS or (v != "ok" and not c):
            sys.exit(f"Verdict inexact : {verdict}")
        constats[regle] = {"v": v, "c": "" if v == "ok" else c, **texte(entrees[regle])}
    ecrire(
        f"sortie/audit-{projet}.json",
        {**page, "le": str(datetime.date.today()), "lu": etat["sha"], "constats": constats},
    )
    faux = lambda ou: {r for r, c in ou.items() if c["v"] == "faux"}
    print("Nouveaux constats, à ajouter à l'issue :", sorted(faux(constats) - faux(anciens)))
    print("Constats levés, à cocher dans l'issue :", sorted(faux(anciens) - faux(constats)))
    print("Constats encore ouverts :", sorted(faux(constats) & faux(anciens)))


if __name__ == "__main__":
    {"choisir": choisir, "ecrire": ecrire_verdicts}[sys.argv[1]](*sys.argv[2:])
