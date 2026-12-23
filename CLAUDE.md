# Hephaistox monorepo

À lire avant de travailler ici, rien n'en est répété dans ce fichier :
- commandes, projets et leurs dépendances : `README.org` ;
- ce qu'est la racine, ce que ses tâches garantissent, et pourquoi : `specs/monorepo.prd`, `specs/monorepo.sysreq` ;
- un projet : ses specs, `<projet>/specs/`, et son README. Pas de `CLAUDE.md` dans un projet.

Règles :
- Cloner avec une clé ssh, jamais en https, clones temporaires compris.
- Une modification du comportement d'une tâche met à jour ses exigences, ses tests et le README.
- Avant de pousser ici : `bb format`, `bb lint`, `bb test`, `bb socle-check` ; puis une branche, et `main` une fois sa
  chaîne verte (REQ-LVR-001).

Pièges :
- `bb local` et `bb latest` réécrivent tout le fichier ; `bb format` dans le projet ramène le diff aux épinglages.
- zprint échoue dans un dossier sans `.zprintrc` au-dessus de lui.
