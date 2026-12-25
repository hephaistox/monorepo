# Du commit local à la production : les exigences

La page [Du commit local à la production](livraison.html) fait foi pour tous les projets : `socle:REQ-LIV-010` impose à chacun le parcours de sa nature. Si une exigence la contredit, c'est l'exigence qui est à corriger.

Ce tableau relie chaque règle de la page aux exigences qui la portent. `bb delivery-check` refuse une section de la page sans exigence, et une exigence qui n'existe pas.

- **`socle:`** : les règles communes à tous les projets, dans [auto-socle](https://hephaistox.github.io/auto-socle/).
- **`auto-build:`** : les commandes et les workflows partagés, dans [auto-build](https://github.com/hephaistox/auto-build/blob/main/specs/auto_build.sysreq).
- **sans préfixe** : la propagation et cette page, dans [le monorepo](monorepo-sysreq.html).

| Section | Règle | Exigences |
| --- | --- | --- |
| Les règles communes | Les commits de travail ne quittent pas le poste ; `bb claude-ship` les réunit en un seul par fonctionnalité | `auto-build:REQ-SHP-001`, `auto-build:REQ-SHP-002` |
| Les règles communes | Un commit poussé sur la branche principale n'est plus modifié | `socle:REQ-DPT-009` |
| Les règles communes | Les tâches portent le même nom dans tous les projets | `socle:REQ-LIV-010` |
| Les règles communes | `bb bp` passe avant de pousser | `auto-build:REQ-QUA-010`, `auto-build:REQ-SHP-001` |
| Les règles communes | « Commit validation » ne lance que `bb gha` : en cas d'échec, la même commande refait les mêmes contrôles sur le poste | `socle:REQ-DPT-015`, `auto-build:REQ-QUA-013` |
| Les règles communes | Épinglages et règles du socle contrôlés | `socle:REQ-MAJ-009`, `auto-build:REQ-MNT-002`, `auto-build:REQ-MNT-003`, `auto-build:REQ-MNT-011`, `auto-build:REQ-MNT-016` |
| Les règles communes | Failles cherchées | `socle:REQ-MAJ-004`, `auto-build:REQ-MNT-021`, `auto-build:REQ-MNT-028` |
| Les règles communes | Chaque règle du socle a une ligne au registre ; sans elle, ou sans issue ouverte pour un écart, le commit est refusé | `socle:REQ-DPT-004`, `socle:REQ-DPT-017`, `auto-build:REQ-MNT-017`, `auto-build:REQ-MNT-018` |
| Les règles communes | Les règles à classer sont listées chaque lundi, et dites avant de pousser | `auto-build:REQ-MNT-019`, `auto-build:REQ-MNT-020`, `auto-build:REQ-SHP-004` |
| Les règles communes | Lancer `bb claude-ship` vaut accord pour la suite, jusqu'au premier échec ; `bb claude-promote` en demande un second | `auto-build:REQ-SHP-001`, `auto-build:REQ-SHP-003`, `auto-build:REQ-SHP-006`, `auto-build:REQ-SHP-007` |
| Les règles communes | Les résultats de GitHub font foi, à partir d'une copie propre | `socle:REQ-DPT-001`, `socle:REQ-CHD-001` |
| Les règles communes | Une branche avance par fast-forward sur le commit validé ; si elle a bougé, il est rebasé et revalidé, ou la propagation est à relancer | `auto-build:REQ-SHP-003`, `socle:REQ-MAJ-006`, `REQ-PPG-010`, `REQ-PPG-016` |
| Les règles communes | Un nouveau push arrête la validation du précédent, jamais un déploiement | `auto-build:REQ-SOC-002` |
| 1. Outillage : arriver sur main, c'est livrer | Un commit est validé sur une branche avant d'arriver, tel quel, sur `main` | `socle:REQ-DPT-010`, `socle:REQ-CHD-002`, `socle:REQ-CHD-015`, `auto-build:REQ-SHP-003` |
| 1. Outillage : arriver sur main, c'est livrer | GitHub refuse sur `main` un commit non validé | `socle:REQ-DPT-009` |
| 1. Outillage : arriver sur main, c'est livrer | La documentation est publiée à chaque changement de `main` | `socle:REQ-LIV-005`, `socle:REQ-LIV-006`, `REQ-DOC-001` |
| 2. Bibliothèques : jusqu'à la version publiée | Une modification est validée sur une branche, puis `main` avance sur ce même commit | `auto-build:REQ-SHP-003`, `auto-build:REQ-MNT-031`, `socle:REQ-DPT-001` |
| 2. Bibliothèques : jusqu'à la version publiée | Les consommateurs épinglent le commit dès sa branche ; chacun n'avance qu'après ses dépendances | `auto-build:REQ-MNT-032`, `REQ-PPG-016` |
| 2. Bibliothèques : jusqu'à la version publiée | Un candidat ne part que d'un commit validé, et rien ne le bloque dans le dépôt | `socle:REQ-BIB-008`, `auto-build:REQ-PUB-002`, `auto-build:REQ-PUB-011`, `auto-build:REQ-SHP-005` |
| 2. Bibliothèques : jusqu'à la version publiée | La documentation est publiée avec le candidat | `socle:REQ-BIB-012`, `auto-build:REQ-DOC-010` |
| 2. Bibliothèques : jusqu'à la version publiée | Chaque consommateur est épinglé sur le commit et testé, une adaptation étant testée avant d'être poussée | `socle:REQ-BIB-006`, `REQ-PPG-001`, `REQ-PPG-002`, `REQ-PPG-005`, `REQ-PPG-006`, `REQ-PPG-008`, `REQ-PPG-013` |
| 2. Bibliothèques : jusqu'à la version publiée | La version finale attend que tous les consommateurs aient validé ce commit sur leur `main` | `socle:REQ-BIB-009`, `socle:REQ-BIB-016`, `auto-build:REQ-PUB-012`, `auto-build:REQ-PUB-013` |
| 2. Bibliothèques : jusqu'à la version publiée | Le tag final est posé sur le commit essayé, et ne change plus | `socle:REQ-BIB-010`, `socle:REQ-BIB-011`, `auto-build:REQ-PUB-008`, `auto-build:REQ-PUB-012` |
| 2. Bibliothèques : jusqu'à la version publiée | Un accord est toujours demandé, une fois le candidat essayé partout ; il vaut pour la mise en production des applications et pour la version finale | `auto-build:REQ-SHP-007` |
| 2. Bibliothèques : jusqu'à la version publiée | Chaque commande se lance seule, pour reprendre après un échec | `auto-build:REQ-SHP-005`, `auto-build:REQ-SHP-008` |
| 3. Sites statiques : arriver sur main met en ligne | Un commit validé sur sa branche arrive sur `main`, et la mise en ligne suit sans autre accord | `auto-build:REQ-SHP-003`, `auto-build:REQ-SHP-006` |
| 3. Sites statiques : arriver sur main met en ligne | Seule la copie testée le jour même est envoyée, sinon elle est refaite et testée ; en échec, l'ancienne version reste en ligne | `socle:REQ-CHD-002` |
| 3. Sites statiques : arriver sur main met en ligne | Un test vérifie que le site en ligne a la bonne version | `socle:REQ-CHD-017` |
| 3. Sites statiques : arriver sur main met en ligne | `bb claude-promote` se lance seule après un échec | `auto-build:REQ-SHP-008` |
| 4. Applications : jusqu'à la production, par la | Une pull request, puis `la`, puis `main`, sur le même commit | `socle:REQ-CHD-007`, `socle:REQ-CHD-008`, `socle:REQ-CHD-009`, `auto-build:REQ-SHP-006` |
| 4. Applications : jusqu'à la production, par la | La promotion attend un accord, après l'essai sur `la` | `socle:REQ-CHD-015`, `auto-build:REQ-SHP-006` |
| 4. Applications : jusqu'à la production, par la | La promotion refuse un commit non validé ou en mauvaise santé sur `la`, et vérifie les réglages de production | `socle:REQ-CHD-002`, `socle:REQ-CHD-013`, `socle:REQ-TST-007`, `auto-build:REQ-SHP-006` |
| 4. Applications : jusqu'à la production, par la | Un test vérifie que la production a la bonne version | `socle:REQ-CHD-017` |
| 5. Mises à jour automatiques | Les robots proposent chaque semaine, et intègrent seuls une fois tous les contrôles du projet réussis | `auto-build:REQ-MNT-005`, `auto-build:REQ-MNT-012`, `socle:REQ-MAJ-001`, `socle:REQ-MAJ-002`, `socle:REQ-MAJ-005`, `socle:REQ-MAJ-006`, `auto-build:REQ-SOC-002` |
| 5. Mises à jour automatiques | Une version attend 7 jours, sauf correctif de sécurité | `socle:REQ-MAJ-007`, `auto-build:REQ-MNT-022` |
| 5. Mises à jour automatiques | Le commit validé est celui qui arrive ; si la branche a bougé, la mise à jour est rebasée et revalidée | `socle:REQ-MAJ-006`, `socle:REQ-MAJ-010`, `REQ-LVR-002` |
| 5. Mises à jour automatiques | Chaque jour, une faille lance son correctif, ou une issue donne la ligne à écrire | `socle:REQ-MAJ-003`, `auto-build:REQ-MNT-021`, `auto-build:REQ-MNT-027`, `REQ-OTL-004` |
