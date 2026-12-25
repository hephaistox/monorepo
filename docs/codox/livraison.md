# Du commit local à la production

Le parcours d'un commit dépend du projet. Les sections suivent l'ordre chronologique : l'outillage, les bibliothèques, les sites statiques, puis les applications. Les mises à jour automatiques, communes à presque tous les projets, viennent à la fin.

**Cette page fait foi pour tous les projets.** [Un tableau](livraison-exigences.html) relie chaque règle aux exigences qui la portent.

**Lire un diagramme.** Il y en a un par section. On le lit de haut en bas.

- **Trois colonnes disent qui agit** : vous, Claude, GitHub. Vous pouvez aussi lancer les commandes de Claude.
- **La zone grise suit les commits.** Une lettre est un commit : si elle ne change pas, le commit id non plus. Les petits ronds numérotés sont les commits de travail. À l'étape 3, ils sont réunis en un commit propre, A.
- **Un trait pointillé ouvre un cas particulier.** Tout ce qui est au-dessus du premier trait vaut pour tous les projets de la section.

## Les règles communes

**Les commits :**

- **Sur le poste**, on commite au fil de l'eau. Ces commits de travail ne quittent jamais le poste.
- **Au moment de pousser**, `bb claude-ship` les réunit en un seul commit par fonctionnalité.
- **Une fois poussé sur la branche principale**, un commit n'est plus modifié. Une correction est un nouveau commit.

**Les tests portent le même nom dans tous les projets.** Seul leur contenu change :

| Tâche | Où | Ce qu'elle fait |
| --- | --- | --- |
| `bb try` | sur le poste, étape 2 | lance ce qu'on essaie à la main |
| `bb bp` | sur le poste, dans `bb claude-ship` | tests rapides : `bb format`, `bb lint`, `bb test` |
| `bb gha` | GitHub, « Commit validation » | exactement ce que fait le workflow : il ne lance que cette tâche |
| `bb deps-check` | GitHub, « Dependencies up to date » ; pour l'outillage, aussi dans `bb gha` | versions épinglées, règles du socle toutes traitées |
| `bb vulns` | GitHub, « Vulnerabilities » ; pour le monorepo, aussi dans `bb gha` | failles des dépendances, des outils et des étapes tierces |

**Un nouveau test s'ajoute dans le `bb gha` du projet**, jamais dans le workflow. On peut donc refaire sur le poste, à l'identique, ce que fait GitHub.

**Pourquoi tester sur le poste avant GitHub.** `bb bp` évite de pousser une erreur visible en local, car un commit poussé en échec reste dans l'historique et d'autres projets peuvent le prendre. GitHub fait tous les tests, dont les plus longs. Ses résultats font foi, car il part d'une copie propre.

**Tous les projets classent les règles du [socle](https://github.com/hephaistox/auto-socle)**, le socle compris. Le fichier `specs/socle.edn` de chaque projet a une ligne par règle. C'est elle qui dit si un commit passe :

| Dans `specs/socle.edn` | Sur GitHub |
| --- | --- |
| règle tenue | accepté |
| dérogation, avec sa raison et l’exigence du projet qui la pose | accepté |
| règle sans objet, avec sa raison | accepté |
| écart, avec une issue ouverte | accepté, avec un avertissement |
| écart sans issue ouverte | **refusé** |
| règle du socle sans ligne | **refusé** |

Le contrôle a lieu à trois moments :

1. **Quand le socle change** : chaque lundi, une issue liste dans chaque projet les règles à classer. `bb socle` donne la ligne à écrire.
2. **Avant de pousser** : `bb claude-ship` affiche en avertissement les écarts et les règles non traitées.
3. **Sur GitHub** : `bb deps-check` refuse le commit s'il reste une règle non traitée.

**Deux moments où une personne décide :**

- **Lancer `bb claude-ship`**, ou demander à Claude de la lancer, vaut accord pour la suite. Elle enchaîne les étapes sans redemander et s'arrête au premier test en échec.
- **Lancer `bb claude-promote`** demande un second accord pour les bibliothèques et les applications. Pour une bibliothèque, Claude ne connaît que les consommateurs d'Hephaistox, pas les consommateurs externes ni les autres essais. Pour une application, on essaie d'abord le site sur `la`, l'environnement d'essai.

Un nouveau push arrête la validation du précédent. Il n'arrête jamais un déploiement.

**Le fast-forward : avancer une branche sans créer de commit.** `main` pointait sur le commit d'avant ; elle pointe maintenant sur A, le commit déjà validé sur sa branche. Il n'y a ni fusion ni rebase, donc le commit id ne change pas et rien n'est à retester.

**Vous n'avez pas de commande à lancer pour cela** : les commandes du parcours le font, une fois les contrôles réussis.

| Qui avance la branche | Ce qui est lancé |
| --- | --- |
| `bb claude-ship`, `bb claude-propagate` | `git push origin <commit id>:refs/heads/main` (`la` pour une application) |
| Les robots, sur GitHub | l'API de GitHub, `force=false` |

**GitHub refuse si la branche a bougé entre-temps**, car ce push n'est jamais forcé. `bb claude-ship` et les robots rebasent alors le commit, dont l'id change, et le font revalider. `bb claude-propagate` s'arrête pour ce projet, et se relance.

## 1. Outillage : arriver sur main, c'est livrer

**On privilégie un `main` toujours sain.** Les autres projets se servent directement du monorepo et du socle : une erreur les toucherait aussitôt.

**Ce qu'on accepte :** passer par une branche et attendre la validation. La documentation se construit après, sans bloquer le travail.

**Ce qui protège les projets :** GitHub refuse sur `main` un commit non validé. Le commit validé y arrive tel quel, sans rebase.

![Outillage : le parcours d'un commit, du poste à main](livraison-outillage.svg)

**La commande :** `bb claude-ship -m "…"` fait les étapes 3 à 5.

**La documentation de l'outillage est publiée à chaque changement de `main`** par `bb docs` : le code et les spécifications.

**Projets concernés :** monorepo, auto-socle, vigie.

## 2. Bibliothèques : jusqu'à la version publiée

**On privilégie la vitesse d'intégration, sans rien d'invalide sur `main`.** Le commit part sur une branche `ship/`, y est testé, puis `main` avance dessus. C'est un fast-forward : le commit id ne change pas, et rien n'est à retester.

**Les projets qui utilisent la bibliothèque n'attendent pas ses tests.** `bb claude-propagate` épingle le commit dès sa branche, et tous les projets sont testés en même temps. Un projet n'avance qu'après ses dépendances.

**Pourquoi `main` :**

- **Les consommateurs regardent là.** La mise à jour de chaque semaine part de `main`.
- **Un commit id y reste valable.** GitHub refuse de réécrire `main`.
- **Le commit essayé est celui qu'on publie.** Aucun rebase ne change son commit id.

Pour un changement risqué, `bb claude-propagate auto_core --branch ma-branche` teste d'abord la branche sur le poste. Elle ne part sur GitHub que si les tests réussissent.

**Si un test échoue :** le commit reste sur sa branche, et ceux des projets qui en dépendent aussi. `main` ne bouge pas.

**Si `main` a bougé entre-temps :** le commit est rebasé, son commit id change, et les tests sont refaits.

**Ce qui protège les utilisateurs :** une version ne part que d'un commit validé.

**Commit id, puis tag.** Pendant la RC, les projets d'Hephaistox épinglent le commit id de la bibliothèque (`:git/sha`). La version finale attend que ce commit id soit épinglé et validé sur la branche `main` de tous les consommateurs, bibliothèques et applications. Le tag final est alors posé sur ce même commit. Les utilisateurs externes suivent le tag.

![Bibliothèques : le parcours d'un commit, du poste à la version finale](livraison-bibliotheques.svg)

**La commande :** `bb claude-ship 1.2.3 -m "…"` fait les étapes 3 à 9, jusqu'à la version finale. Elle demande toujours un accord avant la 8, même si aucune application n'utilise la bibliothèque. Cet accord vaut aussi pour la 9. Sans numéro de version, elle s'arrête après la 4.

**Les commandes qu'elle enchaîne.** Chacune peut aussi se lancer seule, pour reprendre après un échec :

- `bb claude-release 1.2.3-rc.1 -m "…"` : étape 5.
- `bb claude-propagate auto_core`, depuis le monorepo : étapes 6 et 7. Elle pousse tous les consommateurs sur une branche, sans attendre, puis avance chacun une fois ses tests réussis et ses dépendances avancées : `main` pour une bibliothèque, `la` par une pull request pour une application.
- `bb claude-promote`, dans chaque application : étape 8.
- `bb claude-release 1.2.3 -m "…"` : étape 9, quand tous les consommateurs sont validés sur `main`.

**Projets concernés :** auto-build, auto-core, auto-opti, auto-web, auto-sim, auto-network-design. Ce dernier s'arrête à l'étape 4, sans version.

## 3. Sites statiques : arriver sur main met en ligne

**On privilégie la simplicité.** Une branche, des tests, la mise en ligne.

**Ce qu'on accepte :** il n'y a pas de site d'essai hébergé. Le test local en tient lieu.

**Ce qui protège les visiteurs :** seule la copie du site acceptée par les tests de ce commit, le jour même, est envoyée. S'il n'y en a pas, elle est refaite et testée avant l'envoi. Si un test échoue, l'ancienne version reste en ligne.

![Sites statiques : le parcours d'un commit, du poste au site en ligne](livraison-sites-statiques.svg)

**La commande :** `bb claude-ship -m "…"` fait toutes les étapes à partir de la 3, jusqu'à la mise en ligne. `bb claude-promote`, qu'elle enchaîne à l'étape 5, peut aussi se lancer seule après un échec.

**Projets concernés :** escaliers-blues, himalaya.

## 4. Applications : jusqu'à la production, par la

**On privilégie la sûreté de la production.** Une fonctionnalité passe par quatre endroits : le poste, sa feature branch, `la`, puis `main`. `la` et `main` ne reçoivent que des commits validés, car tout ce qui arrive sur `main` est mis en ligne.

**Ce qu'on accepte :** deux étapes de plus, la pull request et la promotion.

**Tant que la pull request est ouverte, on travaille sur la feature branch.** Si un test échoue, on corrige, on relance `bb claude-ship`, et la pull request est mise à jour. Une fois sur `la`, le commit ne change plus : `la`, puis `main`, avancent jusqu'à lui.

**Ce qui protège les visiteurs :** la promotion refuse un commit dont un contrôle exigé a échoué, ou qui ne tourne pas en bonne santé sur `la`. Elle vérifie aussi les réglages de production.

![Applications : le parcours d'un commit, du poste à la production](livraison-applications.svg)

**Les commandes :**

- `bb claude-ship -m "…"` : étapes 3 à 5. Elle ouvre la pull request, attend les tests et avance `la`. Elle s'arrête là, pour l'essai.
- `bb claude-promote` : étape 7, après accord. La mise en production et le test en production suivent, sans autre commande.

**Projets concernés :** landing, box63, agora.

## 5. Mises à jour automatiques

**On privilégie des projets à jour sans y passer du temps.** Les robots proposent, vérifient et intègrent seuls.

**Ce qu'on accepte :** une mise à jour peut arriver sans relecture. La confiance repose sur les tests.

**Ce qui protège les projets :** une nouvelle version attend 7 jours, sauf correctif de sécurité. Rien n'est intégré si un contrôle échoue.

**Le commit validé est celui qui arrive.** Le robot avance la branche principale sur le commit validé (fast-forward). Si cette branche a bougé entre-temps, il rebase la mise à jour et la fait revalider.

![Mises à jour automatiques : de la proposition à l'intégration](livraison-mises-a-jour.svg)

La branche principale est `la` pour les applications, `main` pour les autres projets.

| Quand | Qui | Ce qui se passe |
| --- | --- | --- |
| Lundi, 5 h UTC | « Dependencies » | met à jour auto-build et les dépendances, ouvre une pull request, la vérifie, puis avance la branche principale sur ce même commit |
| Selon Dependabot | « Dependabot merge » | avance la branche principale sur la proposition, une fois tous les contrôles du projet réussis |
| Chaque jour, 4 h UTC | « Vulnerabilities » | cherche les failles ; si une dépendance livrée ou un outil en a une, lance « Dependencies » en correctif ; pour une étape tierce, une issue donne la ligne à écrire |
| Lundi, 6 h UTC | « Dependencies up to date » | contrôle l'épinglage et tient l'issue des règles du socle à classer |
