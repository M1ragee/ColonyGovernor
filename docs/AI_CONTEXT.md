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
| `JobGovernor`, `EntityAIWorkGovernor` | Job et IA du citoyen (maintien à l'hôtel de ville ; les cycles tournent via `GovernorServerTicker`) |
| `GovernorServerTicker` | Tick serveur (`ServerTickEvent.END`) : lance `GovernorEngine.runCycle` toutes les `workIntervalSeconds` s pour chaque colonie avec Gouverneur assigné |
| `GovernorManager` | Lecture/écriture de l'état de la colonie : niveau, chômeurs, postes vacants, affectation |
| `GovernorSavedData` | Sauvegarde par colonie (clé `dimension#id`) : niveau d'autonomie, embauche native coupée |
| `GovernorConfig` | Config serveur (`defaultAutonomy`, `maxActionsPerCycle`, `proposalLifetimeSeconds`, `maxPendingProposals`, `takeOverNativeHiring`, `excludedBuildings`) |
| `GovernorCommands` | `/governor mode|status|plan|blockers|stock|housing|run|proposals|approve|reject|log|toggle|hire|fire` |
| `mixin/TownHallWindowMixin` | Bouton sur `WindowMainPage` (capture `BuildingTownHall.View` dans `<init>`, `require = 0`) ouvrant `WindowGovernor` |
| `network/GovernorNetwork`, `RequestStatePacket`, `StateResponsePacket`, `GovernorActionPacket`, `GovernorSettingsPacket`, `OpenGovernorPacket`, `RequestOpenColonyPacket` | Canal `SimpleChannel` dédié (`colonygovernor:main`, protocole `7`) ; colonie ciblée par `dimension` + `id`, permissions revérifiées serveur |
| `plan/ColonyPlan`, `plan/ColonyPlanManager`, `plan/ColonyPlanEvaluator` | Plan de colonie JSON de datapack (`data/colonygovernor/plans/default.json`), priorités de recrutement et suivi d'étapes |
| `ModGovernorItems`, `item/GovernorLedgerItem` | Item « Registre du Gouverneur » (onglet créatif, recette, liaison NBT dimension+id, ouverture à distance) |
| `client/WindowGovernor`, `client/ClientGovernorBridge`, `client/ClientGovernorEvents` | Fenêtre BlockUI, pont client isolé (mémoire de dernière colonie), `KeyMapping` (`G` par défaut) et nettoyage à la déconnexion |
| `core/GovernorEngine` | Boucle observer → décider → agir (`runCycle`, `approve`, `reject`) |
| `core/GovernorPolicy`, `GovernorAction` | Une politique **lit** l'état et renvoie des actions (avec `detailTitle`/`detailTarget`/`detailReason` pour les cartes UI) ; elle ne modifie rien dans `evaluate()` |
| `core/WorkforcePolicy` | Politique d'embauche : affecter les chômeurs aux postes vacants selon les priorités du `ColonyPlan` |
| `core/ConstructionPolicy` | Politique de construction (ADVISE & AUTO) : lance les chantiers (y compris sans joueur via `WorkOrderBuilding.create`), priorise les `IWorkOrder` et assigne les Builders libres |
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
- Vérifié au `javap` (MineColonies 1.1.1323 — v0.6) :
  - `WorkOrderBuilding.create(WorkOrderType, IBuilding)` permet de créer un `IServerWorkOrder` sans joueur ; `IWorkManager.addWorkOrder(IServerWorkOrder, boolean)` l'enregistre ; `WorkOrderBuilding.canBuild(IBuilding)` vérifie niveau et distance d'un Builder.
  - `BuildingBuilder.getManualMode()` indique si le Builder est en mode manuel (à respecter).
  - `IBuilding.canBeBuiltByBuilder(int)`, `isPendingConstruction()`, `getHandlers()` (`List<IItemHandler>`), `getOpenRequestsByRequestableType()` (`Map<TypeToken<?>, Collection<IToken<?>>>`).
  - `IRequestManager.getRequestForToken(IToken<?>)`, `getResolverForRequest(IToken<?>)`, `getPlayerResolver()`, `getRetryingRequestResolver()` ; `IRequest.getShortDisplayString()`.
- Vérifié au `javap` (MineColonies 1.1.1323 — v0.7) :
  - `ICitizenData.getHomeBuilding()`, `setHomeBuilding(IBuilding)`, `getWorkBuilding()`, `getEntity()`, `getCitizenSkillHandler()`.
  - `AbstractEntityCitizen.getCitizenExperienceHandler()` ; `LivingBuildingModule` (`IAssignsCitizen`) pour la capacité et l'affectation des logements.

**Interface**
- Les fenêtres de l'hôtel de ville (`AbstractWindowTownHall`) **n'affichent pas** les pages de modules ; seule `WindowStatsPage` lit `getModuleViews`.
  On passe donc par un bouton ajouté au mixin qui ouvre **notre propre** fenêtre BlockUI (modèles XML : `assets/minecolonies/gui/layouthuts/*.xml`).
- Les messages de MineColonies (ex. `HireFireMessage extends AbstractBuildingServerMessage`) passent par **son** canal réseau.
  Pour nos paquets : un `SimpleChannel` propre au mod.
- Vérifié au `javap` (MineColonies 1.1.1323 / BlockUI 1.0.194) :
  - `WindowMainPage(BuildingTownHall.View)` extends `AbstractWindowTownHall` extends `AbstractBuildingMainWindow<ITownHallView>`.
  - `IColonyView` expose `getDimension()` (`ResourceKey<Level>`), `getID()`, `getName()`.
  - `BOWindow(ResourceLocation)`, `open()`, `close()`, `onOpened()`, `onClosed()`.
  - `ScrollingList` expose `setDataProvider(IntSupplier, ScrollingList.IPaneUpdater)`, `refreshElementPanes()`, `setEmptyText(MutableComponent)`.
  - `ButtonImage` expose `setImage(ResourceLocation, boolean)`, `setSize(int, int)`. `Text extends AbstractTextElement`.
  - Dans un XML BlockUI, un attribut `label="cle"` sans `$(...)` est affiché littéralement (non traduit). Préférer `btn.setText(Component.translatable("cle"))` côté Java (vérifié sur `TownHallWindowMixin`).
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
- 2026-12-20 (Gemini) : correctifs P1 (v0.3.2) suite à la relecture critique du socle.
  Fichiers modifiés : `ColonyGovernorMod.java`, `GovernorManager.java`, `GovernorSavedData.java`, `GovernorCommands.java`, `core/ColonyFacade.java`, `core/GovernorEngine.java`, `core/GovernorRuntime.java`, `core/WorkforcePolicy.java`, `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Décisions :
  1. `ColonyFacade` : garde `null` sur `colony.getSettings()`, helper `gameTime(colony)` protégé contre `world == null`, `activeColonyKeys()` via `getAllColonies()`.
  2. `GovernorManager` : `getLevel()` retourne `OFF` en fallback sécurisé ; `findVacancies()` et `assignToBuilding()` filtrent `!building.isBuilt() || building.getBuildingLevel() <= 0` ; `applyNativeHiringPolicy()` ne pose le flag `nativeSuppressed` que si `setNativeAutoHiring()` a effectivement basculé ; `hireGovernor()`/`fireGovernor()` centralisés ici (§4.1) avec vérification explicite `module.getModuleMax() <= 0` avant `isFull()`.
  3. `WorkforcePolicy` : une action par bâtiment vacant (clé `building:<posLong>`) au lieu d'une action globale unique, permettant un vrai respect de `maxActionsPerCycle` et des refus/approbations granulaires.
  4. `GovernorEngine` : `budget` (AUTO) et `done` (APPROVED) ne sont comptabilisés que si `execute()` retourne `> 0` ; les propositions obsolètes approuvées sont journalisées `EXPIRED` et signalées clairement.
  5. `GovernorRuntime` : purge périodique des colonies supprimées (`pruneStale`) pour éviter toute fuite mémoire en multijoueur.
  6. `GovernorSavedData` : fallback `fromId` sur `defaultAutonomy` protégé par `GovernorConfig.SERVER_SPEC.isLoaded()`.
  7. `GovernorCommands` : `/governor mode advise` affiche immédiatement `advise_warning` si l'embauche native ou des bâtiments en `Automatic` restent actifs.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini (environnement sans Forge/jar local).
  - Vérification `researchRequirement` sur `IAssignsJob`/`WorkerBuildingModule` non ajoutée faute de signature vérifiée dans le jar (`javap` requis).
  - Propagation client du `BoolSetting.trigger()` sur l'hôtel de ville et gestion des modules individuels en `HiringMode.AUTO` (`setHiringMode` non vérifié) toujours à confirmer via `/governor status` en jeu.
  Prochaine étape recommandée : lancer `./gradlew build` + tester `/governor mode advise` et `/governor status` en jeu, puis passer à P2 (v0.4-A : `WindowGovernor` + `SimpleChannel` + mixin durci).
- 2026-12-20 (Gemini) : P4 / v0.4-C (tick serveur indépendant de l'entité) + 2 correctifs suite aux tests en jeu (`ADVISE` fonctionne via `/governor run`, mais ne se déclenchait pas tout seul).
  Fichiers créés/modifiés : `GovernorServerTicker.java` (nouveau), `ColonyGovernorMod.java`, `EntityAIWorkGovernor.java`, `GovernorManager.java`, `GovernorCommands.java`, `core/ColonyFacade.java`, `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Décisions :
  1. `GovernorServerTicker` : écoute `TickEvent.ServerTickEvent` (`Phase.END`) toutes les `workIntervalSeconds * 20` ticks, parcourt `ColonyFacade.allColonies()` (filtré sur `ServerLevel`), exécute `GovernorEngine.runCycle(colony)` pour toute colonie ayant un Gouverneur assigné (`GovernorManager.getAssignedGovernor`), même si le chunk est déchargé.
  2. XP conditionnelle : `GovernorManager.awardGovernorExperience()` utilise `ICitizenData.getEntity()` pour ne donner de l'XP que si l'entité est chargée et vivante.
  3. Zéro double exécution : l'appel à `GovernorEngine.runCycle` a été retiré de `EntityAIWorkGovernor` (l'IA garde uniquement le déplacement/présence du citoyen à l'hôtel de ville).
  4. Correctif bâtiment niveau 0 : `GovernorManager.isEligibleBuilding()` autorise désormais la Cabane de Bâtisseur niveau 0 (`isBuilderBuilding`) afin qu'elle puisse recruter un Builder pour se construire.
  5. Diagnostic : `/governor status` affiche maintenant le Gouverneur assigné (ou indique qu'il n'y en a pas) ; le texte `advise_warning` précise de laisser les bâtiments sur **Default** (et non Manual).
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini (environnement sans Forge/jar local).
  - Signature exacte de `ICitizenData.getEntity()` (supposée `Optional<AbstractEntityCitizen>`) et sécurité thread/état de `IColonyManager.getAllColonies()` côté serveur non vérifiées via `javap` sur le jar local.
  - À tester en jeu : embaucher un Gouverneur (`/governor hire`), passer en `ADVISE`, attendre `workIntervalSeconds` (15 s) sans lancer `/governor run` et vérifier que la proposition arrive automatiquement (y compris en s'éloignant de la colonie).
  Prochaine étape recommandée : valider ce build en jeu, commiter sur Git, puis attaquer P2 (v0.4-A : fenêtre `WindowGovernor` + réseau `SimpleChannel` + mixin durci).
- 2026-12-20 (Gemini) : P2 / v0.4-A (fenêtre de gestion `WindowGovernor` + réseau `SimpleChannel` + mixin durci + UX propositions).
  Fichiers créés :
  - `network/GovernorNetwork.java`, `network/RequestStatePacket.java`, `network/StateResponsePacket.java`, `network/GovernorActionPacket.java`
  - `client/WindowGovernor.java`, `client/ClientGovernorBridge.java`
  - `assets/colonygovernor/gui/window_governor.xml`
  - `assets/colonygovernor/textures/gui/{governor_bg,btn_normal,btn_active,btn_green,btn_red}.png`
  Fichiers modifiés :
  - `ColonyGovernorMod.java` (enregistrement `GovernorNetwork.register()` dans `onCommonSetup`)
  - `core/ColonyFacade.java` (ajout `colonyById(ResourceLocation, int)` via `getColonyByDimension`)
  - `core/WorkforcePolicy.java` (traduction du nom de bâtiment via `Component.translatable`)
  - `core/GovernorEngine.java` (ajout du bouton cliquable `[Reject]` à côté de `[Approve]` dans le chat)
  - `mixin/TownHallWindowMixin.java` (suppression de toute réflexion : capture `BuildingTownHall.View` sur `<init>`, `require = 0`, ouvre `WindowGovernor`)
  - `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Décisions :
  1. `TownHallWindowMixin` capture `BuildingTownHall.View` directement depuis le constructeur vérifié `WindowMainPage(BuildingTownHall.View)` au lieu d'utiliser la réflexion ou un `@Shadow` non vérifié sur la superclasse `AbstractBuildingMainWindow`.
  2. Le code client (`WindowGovernor`, `ClientGovernorBridge`) est isolé derrière `DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...)` dans `StateResponsePacket`.
  3. Toutes les actions réseau (`SET_MODE`, `APPROVE`, `REJECT`, `RUN_CYCLE`, `HIRE`, `FIRE`) revérifient `ColonyFacade.canManage(colony, player)` côté serveur puis renvoient immédiatement un `StateResponsePacket` à jour.
  4. Les noms de bâtiments dans `WorkforcePolicy` utilisent `Component.translatable(buildingName)` afin d'afficher le vrai nom traduit au lieu de la clé brute.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini.
  - Attributs XML BlockUI (`<text>`, `<buttonimage>`, `<list>`, `<box>`) et méthodes héritées `Pane.setEnabled(boolean)` / `AbstractTextElement.setText(Component)` supposés conformes à BlockUI 1.0.194 (non inspectés par `javap` sur `Pane`/`AbstractTextElement`).
  - Test serveur dédié (`Dist.DEDICATED_SERVER`) non exécuté.
  Tests en jeu restants :
  1. Ouvrir l'Hôtel de Ville, cliquer sur le bouton « Governor » → vérifier que `WindowGovernor` s'ouvre avec le bon nom, le mode surligné et les stats.
  2. Basculer entre OFF / ADVISE / AUTO depuis la fenêtre et vérifier le changement de surbrillance + statut embauche native.
  3. En ADVISE, vérifier que les propositions affichent le vrai nom du bâtiment, que Yes / No / Approve All fonctionnent, et que le journal défilant se met à jour.
  4. Tester Run Cycle, Hire, Fire et `[Reject]` dans le chat.
  Prochaine étape recommandée : compiler et tester P2 en jeu, commiter sur Git, puis attaquer P3 (v0.4-B : item « Registre du Gouverneur » + touche clavier optionnelle).
- 2026-12-20 (Gemini) : correctif v0.4-A.1 (libellés bruts sur les boutons de `WindowGovernor`).
  Retours test en jeu utilisateur sur v0.4-A : compilation OK ; ouverture, bascule de modes, propositions (Yes/No/Approve All, journal, `[Reject]`) et boutons Hire/Fire/Refresh/Close fonctionnels ; seuls les libellés de boutons affichaient les clés brutes `com.colonygovernor.gui.*`.
  Cause : les attributs XML `label="com.colonygovernor.gui.*"` de `window_governor.xml` n'étaient pas traduits par BlockUI (pas de syntaxe `$(...)` et pas de `setText` côté Java).
  Fichiers modifiés : `client/WindowGovernor.java`, `assets/colonygovernor/gui/window_governor.xml`, `docs/AI_CONTEXT.md`.
  Correctif : `label=""` dans le XML (conserve `textcolor="white"`) + `btn.setText(Component.translatable(labelKey))` côté Java dans `bindButton()` et `updateProposalRow()`.
  Hypothèses NON VÉRIFIÉES : vérification visuelle des 11 boutons en jeu après extraction.
  Prochaine étape recommandée : vérifier les libellés en jeu, commiter sur Git, puis passer à P3 (v0.4-B : item « Registre du Gouverneur » + touche clavier optionnelle).
- 2026-12-20 (Gemini) : P3 / v0.4-B (item « Registre du Gouverneur » + ouverture à distance + raccourci clavier).
  Fichiers créés :
  - `ModGovernorItems.java` (`DeferredRegister<Item>` + `DeferredRegister<CreativeModeTab>`)
  - `item/GovernorLedgerItem.java` (NBT `ColonyDimension` + `ColonyId` + `ColonyName`, infobulle, éclat enchanté quand lié, clic droit pour lier / ouvrir, Shift+clic droit dans une colonie pour relier)
  - `network/OpenGovernorPacket.java` (serveur → client : mémorise la colonie et ouvre éventuellement `WindowGovernor`)
  - `network/RequestOpenColonyPacket.java` (client → serveur : revérifie existence et `MANAGE_HUTS` avant d'ouvrir via raccourci clavier)
  - `client/ClientGovernorEvents.java` (`@Mod.EventBusSubscriber` `Dist.CLIENT` : `KeyMapping` `G`, `TickEvent.ClientTickEvent`, purge sur `ClientPlayerNetworkEvent.LoggingOut`)
  - `assets/colonygovernor/models/item/governor_ledger.json`, `assets/colonygovernor/textures/item/governor_ledger.png`
  - `data/colonygovernor/recipes/governor_ledger.json` (recette : 1 livre + 3 pépites d'or + 1 plume).
  Fichiers modifiés :
  - `ColonyGovernorMod.java` (enregistrement `ModGovernorJobs` + `ModGovernorItems`, log `v0.4-B`)
  - `network/GovernorNetwork.java` (protocole `2`, ajout `OpenGovernorPacket` et `RequestOpenColonyPacket`)
  - `client/ClientGovernorBridge.java` (mémorisation de la dernière colonie liée + repli sur l'inventaire pour un Registre lié + `clearLastColony`)
  - `client/WindowGovernor.java` (met à jour la dernière colonie mémorisée à l'ouverture et à réception du nom)
  - `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Décisions :
  1. Le serveur pilote la liaison et l'ouverture via `OpenGovernorPacket` (vérifie systématiquement l'existence de la colonie et `MANAGE_HUTS` avant d'ouvrir `WindowGovernor`).
  2. La touche clavier (`G`, `KeyConflictContext.IN_GAME`) est strictement isolée dans `client/ClientGovernorEvents` (`value = Dist.CLIENT`) et purge la colonie mémorisée à la déconnexion.
  3. Protocole réseau incrémenté à `"2"` pour éviter tout désaccord silencieux d'IDs de paquets.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini (environnement sans Forge local).
  - Test serveur dédié (`Dist.DEDICATED_SERVER`) non exécuté.
  Tests en jeu restants :
  1. Crafter le Registre du Gouverneur (ou le prendre dans l'onglet créatif « Colony Governor »).
  2. Clic droit dans la colonie → vérifier la liaison NBT, l'éclat sur l'item et l'infobulle.
  3. S'éloigner hors de la colonie → clic droit → vérifier l'ouverture de `WindowGovernor` et la gestion complète.
  4. Tester la touche `G` (y compris après relancement du jeu avec le Registre dans l'inventaire).
  5. Tester sur une colonie supprimée ou sans permission `MANAGE_HUTS` (si possible en multijoueur).
  Prochaine étape recommandée : valider v0.4-B en jeu, commiter sur Git (clôture de la v0.4 « Contrôle » !), puis lancer P5 (exploration `javap` des API MineColonies pour la v0.5 « Plan »).
- 2026-12-20 (Gemini) : v0.4-B.1 (cartes de propositions détaillées + fenêtre `WindowGovernor` compacte `308×218`).
  Retours utilisateur : dans « Pending Proposals », impossible de voir clairement quel bâtiment/bloc est visé (texte long tronqué dans `226×16`), qui est proposé et pourquoi ; fenêtre `360×246` jugée trop grande.
  Fichiers modifiés/créés :
  - `core/GovernorAction.java` (ajout `detailTitle`, `detailTarget`, `detailReason` + constructeur 5 args rétrocompatible)
  - `GovernorManager.java` (ajout `CandidatePreview`, `BuildingVacancyPlan`, `buildVacancyPlans()` en lecture seule, tri déterministe par compétence puis nom, `assignToBuilding(colony, pos, preferredNames)` pour honorer les citoyens affichés en proposition avec repli automatique)
  - `core/WorkforcePolicy.java` (propositions structurées en 3 lignes : bâtiment + niveau + coords, candidat(s) + compétence, raison claire dont cas Cabane de Bâtisseur L0 ; description texte/chat également enrichie)
  - `network/GovernorNetwork.java` (protocole passé à `"3"`)
  - `network/StateResponsePacket.java` (`ProposalView(id, title, target, reason)`, vérifié sans `getString()` serveur)
  - `client/WindowGovernor.java` (liaison des 3 lignes `proposalTitle`/`proposalWho`/`proposalWhy`, boutons compacts `OK`/`X`, couleurs contrastées `state_on`/`state_off` sur parchemin)
  - `assets/colonygovernor/gui/window_governor.xml` (`308×218`, ~24 % plus compacte, cartes `32px` à 3 lignes avec `scale="0.8"`, boutons `OK`/`X`)
  - `assets/colonygovernor/textures/gui/{governor_bg,btn_normal,btn_active,btn_green,btn_red,btn_small_green,btn_small_red}.png`
  - `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini.
  - Attribut XML `scale="0.8"` sur `<text>` dans BlockUI 1.0.194 non vérifié par `javap` sur `AbstractTextElement` (les hauteurs de ligne `9px` / boîtes `32px` restent dimensionnées pour éviter tout chevauchement même à `scale="1.0"`).
  - Rendu visuel final des textures 1:1 et des boutons `OK`/`X` à confirmer en jeu (notamment à GUI scale 2, 3 et 4).
  Prochaine étape recommandée : compiler et tester en jeu, commiter sur Git, puis lancer P5 (`javap` des API construction/ressources/entrepôt avant la v0.5 « Plan »).
- 2026-12-20 (Gemini) : v0.5-A « Plan & Priorités » (plan de colonie JSON de datapack, priorités de recrutement dans `WorkforcePolicy`, suivi du plan dans `WindowGovernor` et `/governor plan`).
  Fichiers créés :
  - `plan/ColonyPlan.java` (modèle immuable : `workforcePriorities`, `stages`, `Goal`)
  - `plan/ColonyPlanManager.java` (`SimpleJsonResourceReloadListener` sur `plans`, enregistré via `AddReloadListenerEvent`, avec plan par défaut intégré en repli)
  - `plan/ColonyPlanEvaluator.java` (évalue les étapes en lecture seule via `IBuilding.getSchematicName()`, `isBuilt()`, `getBuildingLevel()`, `IAssignsJob.getAssignedCitizen()`)
  - `src/main/resources/data/colonygovernor/plans/default.json` (5 étapes : Foundations, Basic Resources, Logistics, Food & Sustenance, Security & Growth + priorités de postes : Builder 100 > Forester 80 > Miner 75 > Warehouse/Courier 70/68 > Food 62/60 > Guard 55 > Reste 50).
  Fichiers modifiés :
  - `ColonyGovernorMod.java` (enregistrement `AddReloadListenerEvent` pour `ColonyPlanManager`, log `v0.5-A`)
  - `core/WorkforcePolicy.java` (calcul de priorité dynamique via `ColonyPlan` + bonus `+15` si le bâtiment fait partie de l'étape active + bonus `+10` pour Builder L0)
  - `GovernorCommands.java` (ajout `/governor plan`)
  - `network/GovernorNetwork.java` (protocole `"4"`), `network/StateResponsePacket.java` (ajout `planCompletedStages`, `planTotalStages`, `planStageName`, `planNextGoal`)
  - `client/WindowGovernor.java`, `assets/colonygovernor/gui/window_governor.xml` (`308×226` avec ligne `planLine` dédiée), `assets/colonygovernor/textures/gui/governor_bg.png`
  - `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini.
  - Chargement du datapack `data/colonygovernor/plans/default.json` via `SimpleJsonResourceReloadListener` et rendu visuel de `planLine` en `308×226` à confirmer en jeu.
  Prochaine étape recommandée : tester v0.5-A en jeu (`/governor plan`, priorité Builder avant Cook dans `WindowGovernor`), puis passer à v0.5-B (`ConstructionPolicy` en `ADVISE` après vérification `javap` de `IWorkManager`/`IWorkOrder`).
- 2026-12-20 (Gemini) : v0.5-B (`ConstructionPolicy` en mode `ADVISE` : lancement d'améliorations/constructions du plan + priorisation des `IWorkOrder`).
  Fichiers créés :
  - `core/ConstructionPolicy.java` (`adviseOnly() == true` : propose `requestUpgrade` pour les bâtiments `UNBUILT` de l'étape active sans `IWorkOrder`, et propose de remonter la priorité des `IWorkOrder` non réclamés selon `ColonyPlan`).
  Fichiers modifiés :
  - `core/GovernorPolicy.java` (ajout `default boolean adviseOnly() { return false; }`)
  - `core/GovernorEngine.java` (enregistrement de `ConstructionPolicy` dans `POLICIES` ; si `policy.adviseOnly()` est vrai, l'action est toujours proposée et jamais exécutée sans validation, même en mode `AUTO`)
  - `core/ColonyFacade.java` (ajout `workOrders(colony)`, `hasWorkOrderFor(colony, pos)`, `requestBuildingUpgrade(colony, pos)`, `setWorkOrderPriority(colony, id, priority)`)
  - `ColonyGovernorMod.java` (log `v0.5-B`)
  - `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini.
  - Signatures exactes de `IWorkManager.getWorkOrders()` (supposé `Map<Integer, IWorkOrder>`), `IWorkOrder.getID()`, `IWorkOrder.getLocation()`, `IWorkOrder.getPriority()`, `IWorkOrder.setPriority(int)` et `IWorkOrder.isClaimed()` à confirmer par `./gradlew build` (ou `javap` si erreur).
  - `IBuilding.requestUpgrade(Player, BlockPos)` exige un officier en ligne (`colony.getMessagePlayerEntities()`) ; à tester en jeu à l'approbation d'une proposition de construction.
  Prochaine étape recommandée : compiler et tester v0.5-B en jeu (poser une hutte de l'étape active sans lancer le build, vérifier que la proposition apparaît dans `WindowGovernor` et que `OK` crée bien le `WorkOrder`), puis commiter la v0.5 complète sur Git !
- 2026-12-20 (Gemini) : correctif v0.5-B.1 (détection des alias MineColonies `lumberjack`/`forester`, `courier`/`deliveryman`, `restaurant`/`cook`, etc.).
  Bug utilisateur : la Forester's Hut posée dans la colonie restait affichée `missing` car son `schematicName` interne dans MineColonies est `lumberjack` et non `forester`.
  Fichiers modifiés : `plan/ColonyPlan.java` (ajout `matchesBuilding(goalKey, schematicName, displayName)` avec alias séparés par `|`), `plan/ColonyPlanEvaluator.java`, `core/ConstructionPolicy.java`, `data/colonygovernor/plans/default.json`, `docs/AI_CONTEXT.md`.
- 2026-12-20 (Gemini) : correctif v0.5-B.2 (paramètre `builder` dans `IBuilding.requestUpgrade(Player, BlockPos)`).
  Bug utilisateur : à l'approbation de `Build Forester's Hut L0->L1`, MineColonies répondait que le bâtiment nécessitait une Builder's Hut L1 alors qu'il y en avait déjà une.
  Cause : le 2e paramètre de `IBuilding.requestUpgrade(Player, BlockPos)` est la position de la **Cabane de Bâtisseur** (ou `BlockPos.ZERO`), et non la position du bâtiment cible.
  Fichiers modifiés : `core/ColonyFacade.java` (ajout `findBuilderForUpgrade` qui sélectionne la Builder's Hut construite de niveau suffisant, ou `BlockPos.ZERO`), `docs/AI_CONTEXT.md`.
- 2026-12-20 (Gemini) : correctif v0.5-B.3 (audit complet du pipeline de propositions : constructions hors étape active, alias `WorkforcePolicy`, garde niveau Builder).
  Retours utilisateur : aucune proposition n'apparaissait dans certains cas après v0.5-B.2.
  Causes identifiées à l'audit :
  1. `ConstructionPolicy` ne proposait que les bâtiments de l'étape active du plan (`currentStageGoals`) : toute autre hutte posée au niveau 0 (Maison, Ferme, Entrepôt, etc.) ou hors étape active était ignorée.
  2. `WorkforcePolicy.computePriority` utilisait encore `lower.contains(key)` au lieu de `ColonyPlan.matchesBuilding`, cassant le bonus `+15` pour les clés à alias (`forester|lumberjack`, etc.).
  3. `ColonyFacade.findBuilderForUpgrade` pouvait renvoyer une Builder's Hut de niveau insuffisant pour un upgrade L2+, et `ConstructionPolicy` ne vérifiait pas `highestBuilderLevel` avant de proposer.
  Fichiers modifiés : `core/ConstructionPolicy.java`, `core/ColonyFacade.java`, `core/WorkforcePolicy.java`, `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
- 2026-12-20 (Gemini) : v0.6 « Autonomie » (chantiers autonomes sans joueur, assignation de Builder libre, suivi des requêtes bloquées et stocks d'entrepôt).
  Signatures vérifiées via `javap` utilisateur sur `minecolonies-1.20.1-1.1.1323-snapshot.jar`.
  Fichiers modifiés :
  - `core/ColonyFacade.java` :
    - `requestBuildingUpgrade()` crée désormais le chantier même sans officier en ligne via `WorkOrderBuilding.create(WorkOrderType, IBuilding)` + `IWorkManager.addWorkOrder(wo, false)`.
    - `findFreeBuilders()` (filtre `BuildingBuilder`, `isBuilt()`, `!getManualMode()`, travailleur assigné, non occupé par un `IWorkOrder` réclamé) + `assignBuilderToWorkOrder(colony, workOrderId, builderPos)` via `wo.setClaimedBy(builderPos)` et `setDirty(true)`.
    - `inspectBlockers(colony, limit)` via `getOpenRequestsByRequestableType()` + `IRequestManager.getPlayerResolver()` / `getRetryingRequestResolver()`.
    - `inspectWarehouses(colony)` via `getWareHouses()` + `IBuilding.getHandlers()`.
  - `core/ConstructionPolicy.java` :
    - `adviseOnly()` passé à `false` : en `AUTO`, lance les constructions/améliorations, priorise les `IWorkOrder` et assigne les Builders libres ; en `ADVISE`, continue de tout proposer.
    - Utilise `building.canBeBuiltByBuilder(maxBuilderLevel)` et `!building.isPendingConstruction()`.
    - Nouvelle sous-évaluation `evaluateBuilderAssignments()` qui associe un Builder libre au `IWorkOrder` non réclamé le plus prioritaire compatible (`wob.canBuild(builder)`).
  - `network/GovernorNetwork.java` (protocole `"5"`), `network/StateResponsePacket.java` (ajout `blockedRequestsCount`, `firstBlockerBuilding`, `firstBlockerItem`, `warehouseCount`, `warehouseItems`).
  - `client/WindowGovernor.java`, `assets/colonygovernor/gui/window_governor.xml` (`308×235`, ajout `blockerLine`), `assets/colonygovernor/textures/gui/governor_bg.png`.
  - `GovernorCommands.java` (ajout `/governor blockers`), `ColonyGovernorMod.java` (log `v0.6`), `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini.
  - Constantes enum `WorkOrderType.BUILD` / `WorkOrderType.UPGRADE` et comportement runtime de `WorkOrderBuilding.create` + `addWorkOrder(wo, false)` sans officier en ligne à confirmer en jeu.
  - Effet en jeu de `wo.setClaimedBy(builderPos)` sur la prise en charge effective par l'IA du Builder à observer.
- 2026-12-20 (Gemini) : correctif v0.6.1 (retrait de `isPendingConstruction()` et `canBeBuiltByBuilder()` qui bloquaient les propositions/lancements de construction).
  Bug utilisateur : après la fin de la Forester's Hut, plusieurs bâtiments L0 posés (dont la Miner's Hut de l'étape active) n'étaient ni proposés ni lancés en construction.
  Cause : l'ajout en v0.6 de `building.isPendingConstruction()` dans `ConstructionPolicy` et `ColonyFacade.requestBuildingUpgrade` (et de `canBeBuiltByBuilder`) filtrait des bâtiments L0 fraîchement posés qui n'avaient pourtant aucun `IWorkOrder` (`hasWorkOrderFor` suffit).
  Fichiers modifiés : `core/ConstructionPolicy.java` (retrait des deux filtres + isolation `runSafe` par sous-étape), `core/ColonyFacade.java` (retrait de `isPendingConstruction()`), `docs/AI_CONTEXT.md`.
- 2026-12-20 (Gemini) : v0.7 « Stocks, Cerveau & Logements » (profil du Gouverneur, suivi des stocks + tendance de production, garde avant construction, impulsion des travailleurs, optimisation domicile ↔ travail).
  Fichiers créés :
  - `core/GovernorProfile.java` (lecture `ICitizenSkillHandler` / `Intelligence` & `Knowledge` avec repli sûr ; calcul `cycleIntervalSeconds`, `actionBudget`, `stockCoverageThreshold`, `boostDurationSeconds`, `smartHousingMatching`).
  - `core/StockTracker.java` (inventaire agrégé par catégorie `WOOD`, `STONE`, `FOOD`, `METAL`, `OTHER` via `IWareHouse.getHandlers()`, estimation de tendance par fenêtre temporelle, seuils minimum avant lancement de chantier).
  - `core/HousingPolicy.java` (optimisation des distances domicile ↔ travail via `ICitizenData.setHomeBuilding` / `LivingBuildingModule` ; `adviseOnly() == true`).
  - `core/ProductionBoostPolicy.java` (impulsion temporaire Speed sur l'entité du travailleur d'un bâtiment en pénurie liée au plan ou aux bloqueurs ; `adviseOnly() == true`).
  Fichiers modifiés :
  - `core/ConstructionPolicy.java` (garde de stock minimum avant lancement de chantier `StockTracker.hasMinimumStockForBuild`).
  - `core/GovernorEngine.java` (enregistrement de `HousingPolicy` et `ProductionBoostPolicy` ; budget dynamique selon `GovernorProfile` ; gain d'XP léger sur l'entité du Gouverneur après exécution).
  - `core/ColonyFacade.java` (helpers `housingStats`, `rehomeSuggestions`, `applyRehome`, `boostWorkerForBuilding`, `rewardGovernorXp`).
  - `network/GovernorNetwork.java` (protocole `"6"`).
  - `GovernorCommands.java` (ajout `/governor stock` et `/governor housing`), `ColonyGovernorMod.java` (log `v0.7`), `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
  Hypothèses NON VÉRIFIÉES (compilation + jeu à faire côté utilisateur) :
  - Compilation `./gradlew build` non exécutée par Gemini.
  - Effet de `ICitizenData.setHomeBuilding(IBuilding)` sur la mise à jour de `LivingBuildingModule` et le réveil des citoyens à tester en jeu.
- 2026-12-21 (Gemini) : v0.8 « Interface à 5 onglets, Coaching Passif, Anti-Spam & FR ».
  Fichiers créés :
  - `core/NotificationInbox.java` (boîte de réception par colonie + modes chat `OFF / ONCE / NORMAL` avec déduplication par sujet).
  - `core/PassiveCoachingManager.java` (coaching passif permanent des compétences par profession à chaque cycle, sans clic manuel ni spam chat).
  - `network/GovernorSettingsPacket.java` (`TOGGLE_COACHING`, `CYCLE_NOTIFY_MODE`, `MARK_INBOX_READ`, `CLEAR_INBOX`).
  - `assets/colonygovernor/lang/fr_fr.json` (traduction française complète).
  - `assets/colonygovernor/textures/gui/tab_normal.png`, `tab_active.png` (marque-pages latéraux DA MineColonies).
  Fichiers modifiés :
  - `core/GovernorEngine.java` (remplace `ProductionBoostPolicy` par `PassiveCoachingManager.applyPassiveCoaching`, route les notifs via `NotificationInbox.push`).
  - `network/GovernorNetwork.java` (protocole `"7"`, enregistrement `GovernorSettingsPacket`), `network/StateResponsePacket.java` (données complètes des 5 onglets).
  - `client/WindowGovernor.java`, `assets/colonygovernor/gui/window_governor.xml` (`336×238`, 5 onglets : Général, Plan & Propositions, Stocks & Logistique, Citoyens & Coaching, Journal & Messages), `assets/colonygovernor/textures/gui/governor_bg.png`.
  - `ColonyGovernorMod.java` (log `v0.8` + reset `NotificationInbox` / `PassiveCoachingManager` au `ServerStoppedEvent`), `assets/colonygovernor/lang/en_us.json`, `docs/AI_CONTEXT.md`.
