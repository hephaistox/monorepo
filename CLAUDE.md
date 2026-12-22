# Hephaistox monorepo

« Le monorepo » est ce dépôt, la racine : des tâches `bb` qui relient des projets. Chaque sous-dossier est **un dépôt git
à part**, ignoré par celui-ci : une modification qui en touche plusieurs demande une branche, un commit et un push dans
chacun.

À lire selon le besoin :
- commandes, projets et leurs dépendances : `README.org` ;
- ce que les tâches garantissent, et pourquoi : `specs/monorepo.prd`, `specs/monorepo.sysreq` ;
- un projet : ses specs, `<projet>/specs/`, et son README. Pas de `CLAUDE.md` dans un projet.

Règles :
- Cloner avec une clé ssh, jamais en https, clones temporaires compris.
- Une modification du comportement d'une tâche met à jour ses exigences, ses tests et le README.
- Avant de pousser ici : `bb format`, `bb lint`, `bb test`, `bb socle-check`.

Pièges :
- `auto-build` est déclaré dans le `bb.edn` de chaque projet, pas dans son `deps.edn` : il n'apparaît pas dans le graphe
  des `deps.edn`.
- La racine prend `auto_build` en local, exprès : ne pas l'épingler (REQ-OTL-001).
- `bb local` et `bb latest` réécrivent tout le fichier ; `bb format` dans le projet ramène le diff aux épinglages.
- `landing` reçoit ses commits sur `la`, pas sur `main`.
- zprint échoue dans un dossier sans `.zprintrc` au-dessus de lui.
