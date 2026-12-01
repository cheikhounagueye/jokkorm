# 12 — Mode magasin : les gestes au scan

> Dans les rayons, l'archiviste n'a pas d'ordinateur. Il a un téléphone ou une douchette,
> et des étiquettes partout : sur les boîtes et sur les tablettes. Chaque geste se fait
> en quelques scans, et JokkoRM vérifie chaque scan avant d'écrire quoi que ce soit.

## Le nombre de scans fait le geste

| Geste | Scans | Ce qui change |
|---|---|---|
| **Identifier** | 1, sans effet | Rien : « qu'est-ce que je tiens ? » (boîte ou emplacement, adresse, état) |
| **Arrivée** | 1 : la boîte | La boîte est reçue en **zone tampon** ; JokkoRM garde *qui* l'a reçue et *quand* |
| **Placer** | 2 : la boîte, puis l'emplacement | La boîte est rangée (ou déplacée) ; mêmes contrôles de place que l'écran (pattern 10) |
| **Retirer** | 3 : la boîte, son emplacement, la boîte encore | La boîte quitte sa tablette, repasse en zone tampon, sa place est libérée |

Le troisième scan du retrait est une **confirmation** : sortir une boîte d'un rayon est le
geste qui fait perdre une archive quand il est fait à moitié. Le scan de l'emplacement prouve
qu'on est devant la bonne tablette.

## Les étiquettes

Une étiquette dit **qui** est la boîte ou l'emplacement, jamais **où** ni **dans quel état** : une
étiquette collée ne change plus, l'adresse et l'état se lisent au scan. JokkoRM propose
l'impression au bon moment, une personne imprime et colle ; réimprimer redonne le même code.

- **Boîte** : son code-barres `BOX-AAMMJJ-XXXXXX` (pattern 06), Code128 par défaut, QR possible.
  Libellé court et neutre (service, versement, n° de boîte), ni intitulé ni sort final (D9).
- **Emplacement** : un code `EMP-XXXXXXXX` attribué à la création de l'emplacement et **qui ne
  change jamais**, même si on renomme la travée. On peut réimprimer une étiquette sans recoller
  les autres. Planche Avery L7162 (16 par A4, 99,1 × 33,9 mm) à coller sur le chant de la tablette : QR pour le
  téléphone, Code128 pour les douchettes, code en clair et adresse lisible.
- **Fantôme de prêt** (D10) : son propre code `PRT-XXXXXXXX`, attribué à la demande de prêt, en
  Code128 et en QR ; la boîte n'y figure qu'en clair. Scanné, il est reconnu comme fantôme (qui a
  la boîte, jusqu'à quand, place gardée) et refusé par les gestes qui attendent une boîte ou un
  emplacement : au récolement, un fantôme ne compte jamais pour la boîte. Un fantôme d'un prêt
  terminé, trouvé en rayon, se signale « à retirer ».
- Le code est cherché dans les boîtes, les emplacements **et** les fantômes : on ne devine pas
  d'après le préfixe, et un code qui en désignerait plusieurs est refusé.
- Le contenu de l'étiquette est le code brut, jamais une adresse web : l'étiquette reste valable
  si le serveur change de nom.

## Règles

1. **Arrivée** : une boîte rangée n'« arrive » pas (on la retire d'abord) ; une boîte en prêt
   revient par l'enregistrement du retour, pas par une arrivée ; pointer deux fois de suite ne
   change rien et le dit. Après un retrait, la boîte peut être pointée à nouveau.
2. **Placer** : une simple *demande* de prêt laisse la boîte en rayon, on peut la déplacer ; une
   boîte *sortie* en prêt ne se déplace pas (sa fiche fantôme garde la place).
3. **Retirer** : si l'emplacement scanné n'est pas celui enregistré, le retrait est refusé et
   l'écran montre l'adresse enregistrée. Si la boîte était bien là en vrai, on corrige d'un
   geste « Placer ici » : le registre suit le terrain, jamais l'inverse en silence.
4. **Zone tampon** : toujours l'absence de position (pattern 06). L'alerte des 14 jours compte à
   partir de l'entrée dans la zone : création, arrivée pointée ou retrait, le plus récent.
5. **Traçabilité** : chaque geste entre dans la chaîne d'audit (`CONTAINER_RECEIVED`,
   `CONTAINER_PLACED` / `CONTAINER_MOVED`, `CONTAINER_REMOVED`) avec le nom de la personne ;
   un retrait prévient la GED maître, l'adresse de ses archives change.
6. **Droits** : les gestes sont réservés à l'archiviste et au responsable des archives
   (pattern 11) ; le code-barres d'une boîte ne se montre qu'au personnel des archives (pattern 08).

## Suivi du magasin (lot S1, 2026-11-26)

Un geste interrompu ne perd rien : rien n'est écrit avant le dernier scan, et l'état de chaque boîte
est calculé à partir de ce qui est déjà enregistré (boîtes, prêts, chaîne d'audit, mouvements des
dossiers). Étude « de la mise en boîte au rayon, et retour », décisions T1 et T2.

- **Huit états** testés dans l'ordre, le premier qui convient l'emporte (la somme fait le total,
  pattern 06) : détruite, en prêt (sorti), rangée, retirée (sans place, pas pointée depuis le
  retrait), arrivée à ranger, en préparation (des dossiers, jamais pointée), étiquetée. « Hors rayon,
  place gardée » viendra avec le motif au retrait (T3).
- **À terminer** : boîtes arrivées, en préparation, retirées, et prêts en retard ; la plus ancienne
  d'abord, avec qui, depuis quand, d'où, et la prochaine action. Retard en zone tampon : même calcul
  et même seuil que l'alerte des 14 jours.
- **Journal des gestes** : arrivées, placements, déplacements, retraits, formats, dossiers mis en
  boîte ou transférés (regroupés par minute et par personne), prêts ; par période, par personne, par
  geste ; export tableur. **Frise d'une boîte** : toute sa vie, avec l'état de sa chaîne d'audit ;
  le plus récent en haut, elle se lit de bas en haut. Les impressions du lot qui se suivent tiennent
  sur une ligne, **à la date de la première** (depuis quand la boîte a son étiquette), avec le nombre
  de réimpressions. Des dossiers présents sans aucun geste d'entrée (données reprises, mise en boîte
  hors de JokkoRM) ont leur ligne « entrés sans trace », date et auteur inconnus : la frise compte
  autant de dossiers que la boîte.
- **Écran** : menu Gestion › Suivi du magasin (compteur des boîtes à terminer) ; tuile « Boîtes à
  terminer » de l'accueil de l'archiviste. **Chaque tuile du parcours montre ses boîtes** (autant que
  son compteur, même calcul) : rangées par adresse, prêts par retour prévu avec la place gardée, zone
  tampon la plus ancienne d'abord ; recherche (code, libellé, adresse telle qu'affichée, emprunteur,
  personne), 50 par 50. **Toucher un titre de colonne trie** (boîte, depuis, par, où, dossiers ; état dans
  « À terminer »), le toucher encore inverse ; le tri porte sur toute la liste, pas seulement la page.
- **Téléphone** : « À terminer » (les miennes d'abord ; toucher une boîte choisit Placer, le scan reste
  la preuve) ; « Mes gestes aujourd'hui » lu sur le serveur, plus les tentatives sans effet (refus,
  « déjà pointée ») gardées sur ce téléphone seulement, hors chaîne d'audit ; Identifier dit l'état,
  le dernier geste et ce qu'il reste à faire.

API (lecture seule, archiviste, responsable, auditeur) : `GET /api/v1/physical/magasin/follow-up`,
`GET /api/v1/physical/magasin/boxes?stage=…&q=…&sort=BOX|SINCE|BY|WHERE|RECORDS&desc=…&offset=…&limit=…`,
`GET /api/v1/physical/magasin/journal?since=…&actor=…&limit=…`,
`GET /api/v1/physical/magasin/containers/{id}/follow-up`.

## Le téléphone

- Appli web installée sur l'écran d'accueil (« Magasin »), ouverte sur `/terrain`. Elle parle à
  l'instance JokkoRM d'où elle a été installée : un client sur Internet l'installe depuis la
  sienne.
- Elle marche sur un **réseau local sans Internet** : police, moteur de lecture (zxing-cpp en
  WebAssembly) et icônes sont servis par JokkoRM.
- La caméra d'un iPhone n'est ouverte qu'en **HTTPS avec un certificat de confiance** : voir
  `docs/OPERATIONS.md`, « Mode magasin sur iPhone ».
- L'écran dit toujours où on en est (étape, refus, réussite) ; les bips sont un plus, car le
  bouton silencieux de l'iPhone les coupe et Safari ne sait pas faire vibrer.
- Une douchette Bluetooth (clavier) ou la saisie à la main remplacent la caméra.
