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
  `propres/<projet>/avis`), les recopier, dans le chantier, avec `bb decisions --apply <fichier>`, commiter les seuls avis. Un accord donné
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

Tout travail se fait dans un chantier, `chantiers/<nom>` (README, « Several projects developed together »), celui sur le
monorepo aussi ; la racine ne sert qu'à lancer les commandes. Dans un chantier :
- Ne pas en sortir : ne rien modifier, commiter, livrer ni supprimer dans un autre chantier, à la racine ou dans un autre
  dossier. Lire ailleurs reste permis. Un travail qui relève d'un autre chantier, ou qui n'en a pas : le dire à
  l'utilisateur, sans le faire.
- Travailler seulement dans ses clones, et y commiter sur sa branche, qui porte son nom ; n'en créer aucune autre.
- Lancer `bb status`, `bb test`, `bb deps-check`, `bb la` depuis son dossier : elles portent sur tous ses projets, ou sur
  ceux de `--only <projet>`. La ligne « Chantier mode » dit ce qui est pris en local.
- Commiter en local. Ni `bb la --go`, ni `bb prod --go`, ni `bb la` ou `bb prod` dans un projet, ni `bb propagate` sans
  demande explicite de l'utilisateur ; `bb la`, seul, dans le dossier du chantier, montre ce qui partirait sans rien livrer.
- Ne rien épingler pour essayer : le chantier prend déjà ses clones.
- Un projet qui manque s'ajoute par `bb add <projet>`.
- Le but, les limites et les décisions du chantier sont dans ses issues GitHub : les y lire, et les y écrire.
- Faire relire ses specs : `bb decisions` à la racine ; ouvrir, compléter, livrer ou fermer un chantier la lance seul. Puis mettre
  à jour la page avec tous les fichiers de `target/decisions`, sous leurs noms, en retirant ceux des chantiers fermés. Ils sont
  refaits en entier, pour tous les chantiers : ne pas les modifier à la main.
- Un chantier se livre une seule fois, en entier, puis se ferme. Reprendre une livraison qui a échoué est la même livraison ;
  une correction trouvée ensuite a son propre chantier.
- `bb close` supprime le chantier, seulement à la demande de l'utilisateur ; mettre alors la page à jour.

Pièges :
- zprint échoue dans un dossier sans `.zprintrc` au-dessus de lui.
