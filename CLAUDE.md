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
- Les avis de l'utilisateur sur les règles et les choix des projets sont donnés dans la page « Règles du socle par
  projet », https://claude.ai/artifact/WB9Xvf3VztHr21wvCpopQX, qui n'écrit rien dans les dépôts. Avant de travailler
  sur une règle, et juste avant de demander un accord ou une relecture : lire ces avis (collections `decisions` et
  `propres/<projet>/avis`), les recopier avec `bb decisions --apply <fichier>`, commiter les seuls avis. Un accord donné
  sur un texte inchangé ne se redemande pas. « never reviewed », dans `bb tidy`, dit seulement qu'aucun avis n'est
  recopié.
- Une fonctionnalité n'est développée qu'une fois sa spec relue et acceptée par l'utilisateur
  (https://github.com/hephaistox/auto-socle/issues/54) : écrire d'abord la spec, seule, la lui faire lire, attendre son
  accord sur ce texte exact, recopier cet avis, puis coder. Cela vaut pour tout élément ajouté, modifié, même dans sa
  seule raison, ou retiré, dans les `.prd`, `.sysreq`, `.arch` et `.domain`. Un accord sur l'idée ne vaut pas accord sur
  le texte, et un texte modifié ensuite se fait relire à nouveau. Ne sont pas concernées : une mise à jour de
  dépendances, une correction qui remet le code en accord avec une spec inchangée.
- Un commit qui termine une issue finit par « Closes #12 », une ligne par issue : sa livraison la ferme
  (socle:REQ-DPT-019). Une issue traitée en partie est citée sans ce mot.
- Livrer ici : `bb la -m "…"`, qui lance `bb bp`, puis une branche, et `main` une fois sa
  chaîne verte (REQ-LVR-001).

Si `chantier.edn` existe à la racine, un chantier est en cours (README, « Several projects developed together ») :
- Travailler dans les clones de ce dossier, pas dans une copie ailleurs : hors d'ici, `chantier.edn` n'est pas trouvé et
  tout revient de GitHub.
- Tester depuis la racine, `bb chantier --only <projet> test`, ou `bb chantier test` pour tous ; la ligne
  « Chantier mode » dit ce qui est pris en local.
- Si `chantier.edn` nomme une branche, `:branch`, commiter sur elle dans chaque clone modifié, la créer depuis la branche
  d'arrivée si elle manque, et n'en créer aucune autre ; sinon, commiter sur la branche d'arrivée, `la` ou `main`.
- Commiter en local. Ni `bb la`, ni `bb chantier la --go`, ni `bb chantier prod --go`, ni `bb prod`, ni `bb propagate` sans demande explicite de
  l'utilisateur ; `bb chantier la`, seul, montre ce qui partirait sans rien livrer.
- Ne rien épingler pour essayer : le chantier prend déjà les clones locaux.
- D'autres sessions travaillent dans les mêmes clones : lire `git status` avant de modifier, ne pas toucher au travail
  des autres, ne commiter que ses propres fichiers.

Pièges :
- zprint échoue dans un dossier sans `.zprintrc` au-dessus de lui.
