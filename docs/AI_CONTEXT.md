# ColonyGovernor — contexte partagé pour les IA (Claude, Gemini)

Fichier de référence unique. **À lire en entier avant toute modification.** À mettre à jour à chaque session
(section « Journal de passation » en bas). Si un fait ici contredit ce que tu crois savoir de MineColonies,
ce fichier prime : tout y est vérifié sur le jar fourni.

## 1. Projet

- Mod Forge pour Minecraft **1.20.1**, Forge **47.4.20**, Java 17, mappings **official**, mod id `colonygovernor`.
- Addon de **MineColonies** (jar de référence : `Libs/minecolonies-1.20.1-1.1.1323-snapshot.jar`, un *snapshot* : son API bouge).
- Idée : un citoyen « Gouverneur » (job ajouté à l'hôtel de ville) qui observe la colonie et agit, avec trois niveaux
  d'autonomie par colonie : **OFF**, **ADVISE** (propose, le joueur valide), **AUTO**.
- Objectif long terme : gouverner et développer la colonie seul (affectations, ordre de construction, logistique).

## 2. Carte du code (`src/main/java/com/mirage/colonygovernor/`)

| Fichier | Rôle |
|---|---|
| `ColonyGovernorMod` | Entrée du mod, enregistrements, `ServerStoppedEvent` → `GovernorRuntime.clear()` |
| `ModGovernorJobs` | Job `governor`, module de bâtiment (ajouté à l'hôtel de ville après coup), sons, compétences |
| `JobGovernor`, `EntityAIWorkGovernor` | Job et IA du citoyen ; l'IA appelle `GovernorEngine.runCycle` |
| `GovernorManager` | Lecture/écriture de l'état de la colonie : niveau, chômeurs, postes vacants, affectation |
| `GovernorSavedData` | Sauvegarde par colonie (clé `dimension#id`) : niveau d'autonomie, embauche native coupée |
| `GovernorConfig` | Config serveur (`defaultAutonomy`, `maxActionsPerCycle`, `proposalLifetimeSeconds`, `maxPendingProposals`, `takeOverNativeHiring`, `excludedBuildings`) |
| `GovernorCommands` | `/governor mode|status|run|proposals|approve|reject|log|toggle|hire|fire` |
| `mixin/TownHallWindowMixin` | Bouton sur la page principale de l'hôtel de ville (ouvre `WindowHireWorker`) |
| `core/GovernorEngine` | Boucle observer → décider → agir (`runCycle`, `approve`, `reject`) |
| `core/GovernorPolicy`, `GovernorAction` | Une politique **lit** l'état et renvoie des actions ; elle ne modifie rien dans `evaluate()` |
| `core/WorkforcePolicy` | Première politique : affecter les chômeurs aux postes vacants |
| `core/ColonyState`, `ColonyRuntime`, `GovernorRuntime` | Instantané de la colonie ; propositions et journal (transitoires, non sauvegardés) |
| `core/ColonyFacade` | **Seul point d'accès** à MineColonies pour état, permissions, messages, embauche native |
| `core/AutonomyLevel` | OFF / ADVISE / AUTO |

Pour ajouter une fonction : créer une `GovernorPolicy` et l'ajouter à `POLICIES` dans `GovernorEngine`.

## 3. Faits vérifiés sur MineColonies 1.1.1323 (ne pas redécouvrir, ne pas contredire sans preuve)

**Embauche**
- MineColonies embauche **seul** : `WorkerBuildingModule.onColonyTick` → `BuildingUtils.canAutoHire(building, hiringMode, jobEntry)`.
  Vrai si (`HiringMode.DEFAULT` et réglage de colonie `BuildingTownHall.AUTO_HIRING_MODE`, libellé « Auto Worker Hiring ») ou `HiringMode.AUTO`.
  Un module peut aussi exiger une recherche (`researchRequirement`). Conséquence : en ADVISE, si l'embauche native est active,
  les postes sont remplis avant le Gouverneur et il ne propose rien → `takeOverNativeHiring` coupe le réglage en ADVISE.
- `HiringMode` : `DEFAULT, AUTO, MANUAL, LOCKED`. Le Gouverneur ne touche jamais aux modules `MANUAL` ou `LOCKED`.
- `IAssignsCitizen` : `getModuleMax()`, `getAssignedCitizen()`, `isFull()`, `assignCitizen()`, `removeCitizen()`, `getHiringMode()`.
- `BoolSetting.trigger()` inverse la valeur sans marquer dirty ; `ICommonSettingsModule.trigger(key)` est vide.
  `updateSetting(key, setting, ServerPlayer)` exige un joueur. On bascule donc `BoolSetting.trigger()` puis `markDirty()` sur le module.

**Pièges qui ont déjà fait planter**
- `Skill.Intelligence` renvoie `null` pour `getComplimentary()` et `getAdverse()` → NPE dans `CitizenWindowUtils.updateJobPage`
  (images `comp1img`/`comp2img`). **Ne jamais l'utiliser comme compétence principale ou secondaire.** Les 10 autres sont valides.
  Le Gouverneur utilise `Knowledge` (principale) et `Adaptability` (secondaire).
- Les sons des citoyens : `ModSoundEvents.CITIZEN_SOUND_EVENTS` est une map `HashMap` publique indexée par **le path du job**
  (`JobEntry.getKey().getPath()`), remplie une seule fois pour les jobs de MineColonies. Sans entrée `governor` → NPE dans
  `SoundUtils.playSoundAtCitizenWith` dès qu'un joueur touche un Gouverneur. `ModGovernorJobs.registerCitizenSounds()` réutilise `unemployed`.

**API utile**
- Colonies : les ids sont **par dimension** (`IColonyManager.getColonyByDimension(id, dim)`) ; clé du mod = `dimension#id`.
  `IColonyManager.getAllColonies()` / `getColonies(Level)` existent.
- `IColony` : `getOverallHappiness()`, `isColonyUnderAttack()`, `getCitizenManager().getCurrentCitizenCount()/getMaxCitizens()`,
  `getMessagePlayerEntities()`, `getDimension()`, `getPermissions().hasPermission(player, Action.MANAGE_HUTS)` (**pas** de `Action.HIRE_FIRE`),
  `getServerBuildingManager().getBuildings()/getWareHouses()/getTownHall()`, `getWorkManager()`, `getRequestManager()`, `getResearchManager()`.
- Construction : `IWorkManager` (`addWorkOrder`, `getWorkOrders`, `getUnassignedWorkOrder`, `getOrderedList`), `IWorkOrder` (`getPriority/setPriority`,
  `isClaimed`, `getClaimedBy/setClaimedBy(BlockPos)`, `getTargetLevel`, `getWorkOrderType`), `IBuilding.isBuilt()`,
  `requestUpgrade(Player, BlockPos)` (**exige un joueur**), `requestRepair(BlockPos)`.
- `IRegisteredStructureManager` : `addNewBuilding`, `canPlaceAt(Block, BlockPos, Player)`.

**Interface**
- Les fenêtres de l'hôtel de ville (`AbstractWindowTownHall`) **n'affichent pas** les pages de modules ; seule `WindowStatsPage` lit `getModuleViews`.
  On passe donc par un bouton ajouté au mixin qui ouvre **notre propre** fenêtre BlockUI (modèles XML : `assets/minecolonies/gui/layouthuts/*.xml`).
- Les messages de MineColonies (ex. `HireFireMessage extends AbstractBuildingServerMessage`) passent par **son** canal réseau.
  Pour nos paquets : un `SimpleChannel` propre au mod.
- Les `ModuleProducer` ont un ID runtime attribué dans l'ordre de création, qui doit coïncider entre client et serveur
  → **ne pas ajouter de nouveaux modules de bâtiment** si on peut l'éviter ; dépendance `minecolonies` avec `ordering="AFTER"` dans `mods.toml`.

## 4. Règles de code

1. Tous les appels à MineColonies passent par `ColonyFacade` (ou `GovernorManager` pour le bâtiment/les affectations).
2. Une `GovernorPolicy` n'écrit jamais dans la colonie dans `evaluate()` ; seule l'`executor` de l'action le fait.
3. Rien de lourd par tick : le moteur tourne par cycle (secondes), pas par tick.
4. Tout texte visible passe par une clé de traduction `com.colonygovernor.*` dans `lang/en_us.json`.
5. Code client uniquement (fenêtres, touches, écrans) dans des classes séparées, jamais référencées côté serveur dédié.
6. Les mixins : `remap = false`, `require = 0` visé, jamais de dépendance à un champ par réflexion si un `@Shadow` suffit.
7. Ne pas inventer de signature : vérifier dans le jar (`javap -p -cp <jar> <classe>`) et noter ici ce qui est vérifié.
8. Livrer des fichiers complets (pas de fragments), limiter chaque changement à une fonctionnalité, ne pas renommer ni déplacer sans raison.

## 5. État et feuille de route

- v0.1–0.2 : job Gouverneur, affectation automatique, bouton hôtel de ville.
- v0.3 (socle) : modes OFF/ADVISE/AUTO, propositions approuvables, journal, config, commandes, permissions, sauvegarde par dimension.
- v0.3.1 (correctif) : coupure de l'embauche native en ADVISE, diagnostic dans `/governor status`.
- **v0.4 « Contrôle »** : fenêtre de gestion + paquets (`SimpleChannel`, colonie ciblée par id, permission revérifiée côté serveur) ;
  outil à distance (item lié à une colonie, NBT dimension+id) ; tick serveur indépendant de l'entité (`getAllColonies()`) ; mixin durci.
- **v0.5 « Plan »** : plan de colonie en JSON de datapack (étapes → objectifs : bâtiment X niveau N construit/employé, stock Y),
  `ConstructionPolicy` en ADVISE, priorités de postes (Builder d'abord), prérequis visibles dans la fenêtre, kit de départ configurable.
- **v0.6 « Autonomie »** : création d'ordres de construction et assignation du Builder en AUTO, requêtes bloquées, vérification de stock.
- À valider avant v0.5 : lecture de la liste de ressources d'un bâtiment ; création d'un ordre sans joueur ; effet de `setClaimedBy` ;
  vraies dépendances entre huttes.

## 6. Limites et répartition des rôles

- Claude (chat) **ne peut pas compiler** contre Forge/Minecraft : son code est vérifié par syntaxe et par lecture du jar, jamais exécuté.
- L'IDE / Gemini a le vrai build : c'est là que se font `./gradlew build` et `runClient`, et que les erreurs de compilation sont corrigées.
- Les faits d'API se vérifient dans le jar ; toute découverte est ajoutée à la section 3.

## 7. Protocole de coopération

- Un seul auteur à la fois par fichier ; commit git entre chaque passage d'une IA à l'autre.
- Chaque session se termine par une entrée dans le journal ci-dessous : fichiers touchés, décisions, hypothèses **non vérifiées**, problèmes ouverts.
- En cas de désaccord entre IA : trancher par une vérification dans le jar ou un test en jeu, pas par l'autorité.

## 8. Journal de passation

- 2026-12-20 (Claude) : socle v0.3 livré (non compilé par Claude). Bug utilisateur : ADVISE ne proposait rien et des citoyens étaient embauchés.
  Cause établie dans le jar : embauche native de MineColonies (`WorkerBuildingModule.onColonyTick` / `BuildingUtils.canAutoHire`).
  Correctif v0.3.1 : `takeOverNativeHiring`, `ColonyFacade.set/isNativeAutoHiring`, avertissement dans `/governor status`.
  Non vérifié en jeu : la bascule du réglage se propage-t-elle bien à l'affichage client de l'hôtel de ville ?
