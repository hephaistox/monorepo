# Hephaistox monorepo

À lire avant de travailler ici, rien n'en est répété dans ce fichier :
- commandes, projets et leurs dépendances : `README.org` ;
- ce qu'est la racine, ce que ses tâches garantissent, et pourquoi : `specs/monorepo.prd`, `specs/monorepo.sysreq` ;
- un projet : ses specs, `<projet>/specs/`, et son README. Pas de `CLAUDE.md` dans un projet.

Règles :
- Tester, pousser, livrer, propager, publier, déployer : uniquement par les commandes `bb` du monorepo et de ses
  projets (`bb tasks`). Ni script à soi, ni `git`, `gh` ou `clever` à leur place, sauf dérogation explicite de
  l'utilisateur, valable pour la seule action citée. Une commande manque ou échoue : le dire et demander, ne pas la
  contourner. Lire et chercher restent libres.
- Exception permanente : `git commit`, et les commandes `git` qui réorganisent le contenu des commits en local (`add`,
  `commit --amend`, `rebase`, `reset`, `cherry-pick`, `stash`…). Pousser le résultat passe par `bb`.
- Cloner avec une clé ssh, jamais en https, clones temporaires compris.
- Une modification du comportement d'une tâche met à jour ses exigences, ses tests et le README.
- Livrer ici : `bb claude-ship -m "…"`, qui lance `bb bp`, puis une branche, et `main` une fois sa
  chaîne verte (REQ-LVR-001).

Pièges :
- `bb pins-local` et `bb pins-latest` réécrivent tout le fichier ; `bb format` dans le projet ramène le diff aux épinglages.
- zprint échoue dans un dossier sans `.zprintrc` au-dessus de lui.
