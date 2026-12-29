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
| `network/GovernorNetwork`, `RequestStatePacket`, `StateResponsePacket`, `GovernorActionPacket`, `GovernorSettingsPacket`, `OpenGovernorPacket`, `RequestOpenColonyPacket` | Canal `SimpleChannel` dédié (`colonygovernor:main`, protocole `11`) ; colonie ciblée par `dimension` + `id`, permissions revérifiées serveur |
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
- 2026-12-21 (Gemini) : v0.9 « Architecte, Coaching +Stats, Fiche Métier, Diagnostics, Talents, Surveillance Vitale & Localiser ».
  Signatures vérifiées au `javap` utilisateur sur `minecolonies-1.20.1-1.1.1323-snapshot.jar` :
  - `ICitizenSkillHandler` (`getLevel`, `incrementLevel`, `addXpToSkill`), `Skill` (11 constantes), `IJob` (`isGuard`, `getWorkModule`, `assignTo`), `IRegisteredStructureManager` (`addNewBuilding`, `canPlaceAt`).
  - `JobWindowCitizen(ICitizenDataView)` extends `AbstractWindowCitizen` (`protected final IColonyView colony; protected final ICitizenDataView citizen;`).
  Fichiers créés :
  - `mixin/JobWindowCitizenMixin.java`, `client/ClientCoachingCache.java` (affiche le bonus de stats + XP directement sur la fiche métier native du travailleur, synchronisé via `StateResponsePacket`).
  - `core/ColonyDiagnostics.java` (diagnostics Couriers, Builders, Vitals et bloqueurs localisés + alertes anti-spam).
  - `core/ArchitectPolicy.java` (escalade niveau Builder L1→L5 + auto-placement des huttes manquantes du Plan sur terrain plat libre avec aperçu des coordonnées et switch `Auto-Pose`).
  - `core/TalentSwapPolicy.java` (échange intelligent de talents comparant les vraies stats de base hors bonus temporaire ; `adviseOnly() == true`).
  - `core/VitalSurveillancePolicy.java` (priorité urgente 10 sur Restaurant/Ferme/Hôpital/Gardes en cas d'alerte vitale).
  - `network/LocateTargetPacket.java` (Glowing 15s + balise particules + coordonnées exactes pour citoyens et bâtiments).
  - `assets/colonygovernor/textures/gui/btn_townhall_governor.png`, `btn_locate.png`.
  Fichiers modifiés :
  - `colonygovernor.mixins.json` (ajout `JobWindowCitizenMixin`), `mixin/TownHallWindowMixin.java` (refonte DA parchemin/sceau doré + encre brun foncé `#2B1D0E`).
  - `core/PassiveCoachingManager.java` (Option 2 : bonus direct `+1` à `+10` via `incrementLevel` + XP ciblé `addXpToSkill` + retrait propre au changement de poste/désactivation/`ServerStoppingEvent`).
  - `core/StockTracker.java` (entrepôts uniquement, détection par tags Minecraft/Forge avec `EARTH` & `FUEL` + top 10 ressources primaires individuelles et tendances/min).
  - `core/GovernorEngine.java`, `ColonyGovernorMod.java` (log `v0.9` + `ServerStoppingEvent` → `revertAllColonies()`), `network/GovernorNetwork.java` (protocole `"8"`), `network/GovernorSettingsPacket.java` (`TOGGLE_AUTO_PLACE`), `network/StateResponsePacket.java`, `client/WindowGovernor.java`, `assets/colonygovernor/gui/window_governor.xml`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : v0.9.1 « Vrai Architecte Blueprint, Plaintes Bonheur, Chaînes d'Artisans, Outils Facilitateurs, Quêtes de Réquisition & Stats Citoyen Sync ».
  Signatures vérifiées au `javap` utilisateur sur `minecolonies-1.20.1-1.1.1323-snapshot.jar` + `structurize-1.20.1-1.0.826.jar` :
  - `ICivilianData.markDirty(int)`, `MainWindowCitizen.onOpened()`, `CitizenWindowUtils.updateJobPage(ICitizenDataView, JobWindowCitizen, IColonyView)`.
  - `ICitizenHappinessHandler` (`getModifier`), `IHappinessModifier.getFactor(ICitizenData)`, `HappinessConstants` (`SECURITY`, `HOMELESSNESS`, `HEALTH`, `FOOD`).
  - `IColony.isCoordInColony(Level, BlockPos)`, `IColony.getStructurePack()`, `IBuilding.isGuardBuildingNear()`, `IBuilding.calculateCorners()`, `IBuildingContainer.getTileEntity()`.
  - `AbstractTileEntityColonyBuilding` (`setStructurePack`, `setBlueprintPath`, `setSchematicName`, `setMirror`, `getSchematicCorners`, `setSchematicCorners`).
  - `StructurePacks` (`hasPack`, `getStructurePack`, `findBlueprint`, `getBlueprint`), `StructurePackMeta.getSubPath(Path)`, `Blueprint` (`getSizeX/Y/Z`, `getPrimaryBlockOffset`, `getName`).
  Fichiers créés :
  - `core/GovernorTools.java` (détection des outils Clipboard / Resource Scroll / Build Tool en facilitateurs non bloquants + helpers survie `countItem`/`consumeItem`/`depositItem`).
  - `core/BlueprintArchitect.java` (résolution dynamique du vrai Blueprint Structurize dans le Structure Pack actif, vrais noms traduits de blocs MineColonies, vérification stricte `isCoordInColony` des 4 coins + collisions 3D sur `getSchematicCorners()` + marge 4 blocs, pose survie avec liaison pack/blueprint/corners et lancement réel du chantier).
  - `core/ProductionChainAnalyzer.java` (résolution dynamique des requêtes bloquées via registre Forge & tags vers les artisans manquants : Forgeron, Scierie, Tailleur de pierre, Fonderie, Archerie, Cuisine).
  - `core/GovernorQuestManager.java` & `network/DeliverQuestPacket.java` (quêtes de réquisition dynamiques avec auto-complétion via Entrepôt/Hôtel de Ville ou bouton « Livrer » en 1 clic donnant +15 XP au Gouverneur).
  - `mixin/MainWindowCitizenMixin.java`, `mixin/CitizenWindowUtilsMixin.java`, `textures/gui/btn_deliver.png`.
  Fichiers modifiés :
  - `core/PassiveCoachingManager.java` (ajout `citizen.markDirty(0)` pour synchronisation immédiate des stats boostées côté client).
  - `core/ColonyDiagnostics.java` (ajout `HappinessComplaints` + couverture garde réelle `isGuardBuildingNear`).
  - `core/ArchitectPolicy.java` (piloté dynamiquement par Plaintes Bonheur + Chaînes d'Artisans + Plan, via `BlueprintArchitect` et `GovernorQuestManager`).
  - `core/GovernorEngine.java`, `ColonyGovernorMod.java` (log `v0.9.1`), `colonygovernor.mixins.json`, `mixin/JobWindowCitizenMixin.java`, `network/GovernorNetwork.java` (protocole `"9"`), `network/StateResponsePacket.java`, `client/WindowGovernor.java`, `gui/window_governor.xml`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : correctif v0.9.2 (vrai BlueprintPath vérifié + ISchematicProvider + Arbre de recherche Université + nettoyage huttes fantômes).
  Cause du crash `StringIndexOutOfBoundsException: begin 0, end -1, length 0` dans `WorkOrderBuilding.create(WorkOrderBuilding.java:65)` établie par `javap -c` :
  `WorkOrderBuilding.create` appelle `IBuilding.getBlueprintPath()` et manipule `".blueprint"`. En v0.9.1, seul le `TileEntity` recevait le chemin (et `blueprintPath` pouvait être `""` si le nom de fichier différait dans le pack).
  Signatures vérifiées au `javap` :
  - `ISchematicProvider` (`setStructurePack(String)`, `setBlueprintPath(String)`, `setIsMirrored(boolean)`, `setCorners(BlockPos, BlockPos)`, `markDirty()`).
  - `IResearchManager.getResearchEffectIdFrom(Block)`, `IResearchEffectManager.getEffectStrength(ResourceLocation)`, `IGlobalResearchTree.getInstance().hasResearchEffect(ResourceLocation)`.
  - `Blueprint` (`getBlockState(BlockPos)` / `m_8055_`, `getPrimaryBlockOffset()`, `getFilePath()`, `getFileName()`), `StructurePacks.findBlueprint(String, Predicate<Blueprint>)`.
  Fichiers modifiés :
  - `core/BlueprintArchitect.java` (scan dynamique du pack par bloc primaire de hutte, auto-vérification `StructurePacks.getBlueprint(pack, path) != null`, liaison complète sur `ISchematicProvider` + rollback propre en cas d'échec, `isUnlockedByResearch`, `cleanupGhostHuts` qui retire proprement les anciennes huttes L0 sans `.blueprint` et rend le bloc au stock).
  - `core/ProductionChainAnalyzer.java` (fix regex `\d`/`\s` + indicateur `lockedByResearch`).
  - `core/ArchitectPolicy.java` (filtre strict sur l'arbre de recherche Université + proposition automatique de l'Université quand un bâtiment utile est verrouillé).
  - `core/GovernorQuestManager.java` (interdit et purge toute quête de bloc de hutte verrouillé par recherche).
  - `core/GovernorEngine.java`, `ColonyGovernorMod.java`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : correctif v0.9.3 (équilibrage multi-Bâtisseurs + réaction automatique aux Couriers/Builders surchargés).
  Signatures vérifiées au `javap` sur `AbstractBuildingStructureBuilder` : `hasWorkOrder()`, `getWorkOrder()`.
  Causes identifiées :
  1. `ColonyFacade.findBuilderForUpgrade()` choisissait toujours le premier Builder de niveau suffisant sans vérifier s'il était occupé, empilant tous les `WorkOrder` sur le même Builder pendant que le second restait inactif.
  2. `ArchitectPolicy.collectDynamicNeeds()` n'exploitait pas encore `ColonyDiagnostics.inspectCouriers()` ni `inspectBuilders()` pour proposer une nouvelle Courier's Hut / un upgrade Entrepôt / une nouvelle Builder's Hut.
  Fichiers modifiés :
  - `core/ColonyFacade.java` (`findBuilderForUpgrade` sélectionne uniquement un Builder libre le plus proche ou retourne `BlockPos.ZERO` ; `findFreeBuilders` vérifie aussi `!builder.hasWorkOrder()` ; ajout `findQueuedWorkOrdersOnBusyBuilders` et `reassignBuilderToWorkOrder` sans jamais interrompre un chantier en cours).
  - `core/ConstructionPolicy.java` (choix du Builder libre le plus proche compatible + rééquilibrage des `WorkOrder` empilés en file d'attente vers tout Builder libre).
  - `core/ArchitectPolicy.java` (propose automatiquement une nouvelle Courier's Hut si capacité Entrepôt disponible, sinon un upgrade Entrepôt ou Courier's Hut ; propose une Builder's Hut supplémentaire si la file est saturée).
  - `ColonyGovernorMod.java`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : **v1.0.0** « Gouverneur Intendant-Architecte Complet » (protocole `11`).
  Signatures vérifiées au `javap` utilisateur :
  - `ChunkDataHelper` (`claimBuildingChunks(IColony, boolean, BlockPos, int, Tuple<BlockPos, BlockPos>)`, `claimColonyChunks(Level, boolean, int, BlockPos)`, `canClaimChunksInRange(Level, BlockPos, int)`).
  - `IBuilding` (`createPickupRequest(int, boolean)`, `getHandlers()`, `getModules()`, `requiresResourceForBuilding(ItemStack)` via `AbstractBuildingStructureBuilder`).
  - `AbstractBuildingStructureBuilder.getNeededResources()` (`Map<String, BuildingBuilderResource>` : `getName`, `getAvailable`, `getMissingFromPlayer`, `getAmountInDelivery`).
  - `IInteractionResponseHandler` (`getInquiry`, `isValid`, `getPriority`, `getId`, `getType`).
  - `ICraftingBuildingModule` (`isRecipeCompatible`, `getFirstRecipe`, `canRecipeBeAdded`, `addRecipe`, `getId`), `IColonyManager.getCompatibilityManager()`, `IColonyManager.getRecipeManager()`, `IRecipeStorage`, `IGenericRecipe`.
  Fichiers ajoutés :
  - `core/OverloadBoostManager.java` (boost auto Speed + Haste sur Builders quand Couriers/Builders surchargés ou colonie attaquée, durée/niveau indexés sur INT+KNO).
  - `core/RoadBuilder.java` (pathfinding A* borné en surface posant des chemins naturels `Blocks.DIRT_PATH`, préférence pour les chemins existants, évite eau/lave/falaises/bâtiments/cultures).
  - `core/CitizenPulseMonitor.java` (lecture de toutes les interactions/bulles citoyens via lookup réflectif caché, modificateurs de bonheur `VALID_HAPPINESS_MODIFIERS` et saturation des racks).
  - `core/StockReliefPolicy.java` (requête `createPickupRequest(10, true)` + transfert critique du surplus inutilisé vers l'Entrepôt sans toucher aux matériaux requis).
  - `core/ResourceScrollReader.java` (lecture réelle façon Resource Scroll sur `BuildingBuilder.getNeededResources()`, réquisitions exactes avec l'outil).
  - `core/RecipeTeachingManager.java` & `core/RecipeTeachingPolicy.java` (détection de recettes Crafting/Smelting/MineColonies et apprentissage via `ICraftingBuildingModule.addRecipe(token)` avec adaptateur réflectif caché pour `RecipeStorage.builder` / `IRecipeManager` ; propose l'upgrade de l'artisan si slots pleins).
  - `network/GovernorV1SettingsPacket.java` (`TOGGLE_AUTO_PATHS`, `TOGGLE_AUTO_CLAIM`, `BUILD_PATHS_NOW`).
  Fichiers modifiés :
  - `GovernorConfig.java` (section `v1` : `maxCoachingBonus=25`, `enableOverloadBoost`, `autoClaimChunks`, `maxAutoClaimDistanceChunks=8`, `autoBuildPaths`, `pathWidth=2`, `enableAutoRecipeTeaching`, `enableStockRelief`, `rackSaturationPercent=75`).
  - `GovernorSavedData.java` (persistance complète par colonie : `coachingEnabled`, `autoPlaceEnabled`, `autoPathsEnabled`, `autoClaimEnabled`, `quests`).
  - `core/PassiveCoachingManager.java` (courbe rebalancée `+1` à `+25` à 99/99, configurable).
  - `core/ColonyFacade.java` (`boostWorkerEffects`), `core/BlueprintArchitect.java` (`PlacementCandidate`, Passe 2 d'auto-claim sécurisé sans conflit avec une autre colonie, lancement `RoadBuilder.connectBuilding` après pose), `core/ArchitectPolicy.java`, `core/GovernorQuestManager.java`, `core/GovernorEngine.java`, `ColonyGovernorMod.java`, `network/GovernorNetwork.java` (protocole `"10"`), `network/StateResponsePacket.java` (rétrocompatible `ClientCoachingCache`), `client/WindowGovernor.java`, `gui/window_governor.xml`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : **v1.0.1** (correctif nouveau monde : Auto-Pose active par défaut sans blocage Build Tool + prérequis Builder's Hut L1 strict + fix lambda `final nextFloor`).
  Causes identifiées dans `v1.0.0` :
  1. `ArchitectPolicy.isAutoPlaceEnabled()` et `GovernorSavedData.syncFromDiskIfNeeded()` initialisaient `autoPlaceEnabled` à `false` par défaut, et `GovernorEngine` exigeait `tools.hasBuildTool()` dans le coffre de la colonie (transformant le Build Tool en blocage au lieu de facilitateur) → le Gouverneur créait des propositions même en mode `AUTO`.
  2. `ArchitectPolicy.collectDynamicNeeds()` évaluait les plaintes/logistique/chaînes/plan et `GovernorQuestManager` créait des réquisitions `hut:*` même quand `ColonyFacade.highestBuilderLevel(colony) == 0`, demandant des bâtiments impossibles à construire sans Cabane de Bâtisseur L1 ; en plus, `needs` n'était pas trié par priorité décroissante.
  Fichiers modifiés :
  - `GovernorConfig.java` (ajout `v1.autoPlaceBuildings = true`).
  - `GovernorSavedData.java` (`defaultAutoPlace()` basé sur la config).
  - `core/GovernorEngine.java` (retrait du blocage `&& tools.hasBuildTool()` ; le Build Tool reste un facilitateur de rayon/précision).
  - `core/ArchitectPolicy.java` (`defaultAutoPlace()`, garde `maxBuilderLevel <= 0` ne proposant/demandant que `builder` s'il n'y en a pas encore, tri de `needs` par priorité décroissante).
  - `core/GovernorQuestManager.java` (fix `final int nextFloor = maxId`, interdit et purge toute quête `hut:*` autre que `hut:builder` tant que `highestBuilderLevel <= 0`).
  - `ColonyGovernorMod.java`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : **v1.0.2** (patch global cumulatif sur v1.0.0 : détection fiable Bâtisseur/Courier/Entrepôt/Garde, fin des faux diagnostics, Auto-Pose ON par défaut, prérequis Builder L1, fix lambda, routes L1+, saturation & regex L1).
  Bugs corrigés :
  1. **Faux Couriers (« OK » avec 0 Courier) & Entrepôt L0 compté** : `ColonyDiagnostics.inspectCouriers` affichait `OK` quand `builtCouriers == 0 && warehouseCount == 0` → ajout de `diag.courier_none` (`Aucun (0)`). `ColonyFacade.inspectWarehouses` comptait `warehouses.size()` au lieu des seuls Entrepôts bâtis L1+.
  2. **Bâtisseur non détecté** : `ColonyDiagnostics.inspectBuilders`, `ArchitectPolicy`, `OverloadBoostManager`, `PassiveCoachingManager` et `ConstructionPolicy.canBuildLevel` ne testaient que `getSchematicName().contains("builder")` (cassé dès que le style/pack nomme le schéma autrement) et ne distinguaient pas un Bâtisseur L0 en construction → centralisation dans `ColonyFacade` (`isBuiltAndActive`, `isBuilderBuilding` via `instanceof BuildingBuilder`, `isCourierBuilding`, `isGuardBuilding`, `isWarehouseBuilding`) + ajout `diag.builder_building` + logs d'audit compacts `Courier audit` / `Builder audit`.
  3. **Inclus de v1.0.1** : `v1.autoPlaceBuildings = true`, retrait du verrou `&& tools.hasBuildTool()` sur l'Auto-Pose, prérequis strict `highestBuilderLevel <= 0` dans `ArchitectPolicy` et `GovernorQuestManager` (plus fix `final int nextFloor = maxId;`), tri des besoins par priorité décroissante.
  4. **Correctifs secondaires** : regex L1 `(?<!\d)1$` dans `BlueprintArchitect`, routes uniquement vers les bâtiments L1+ dans `RoadBuilder`, garde `totalSlots >= 9` sur la saturation Builder dans `CitizenPulseMonitor`, coaching uniquement sur L1+ dans `PassiveCoachingManager`.
- 2026-12-22 (Gemini) : **v1.1.0** « Doctrines, Nomination, 8 Quartiers, Urbanisme Environnemental & Guide » (protocole `11`).
  Fichiers ajoutés :
  - `core/GovernorDoctrine.java` (5 personnalités `BUILDER`, `STEWARD`, `CAPTAIN`, `SCHOLAR`, `MAYOR` + `CUSTOM` avec 5 piliers `1..5`, multiplicateur de gardes, persistance).
  - `core/ColonyDistricts.java` (8 quartiers, orientation automatique sur forêt/plaines sauvegardée par colonie, score urbanistique et vérifications environnementales : arbres pour le Bûcheron, plan d'eau contigu ≥ 36 blocs pour le Pêcheur, barycentre des zones non couvertes pour les Tours de Garde, proximité Entrepôt pour Couriers/Artisans).
  - `network/GovernorDoctrinePacket.java` (`CYCLE_PRESET`, `SET_PRESET`, `CYCLE_WEIGHT`, `HIRE_CITIZEN`).
  Fichiers modifiés :
  - `core/ColonyFacade.java` (`listGovernorCandidates`, `hireSpecificGovernor`, `countChildren`, `countBuiltByKey`).
  - `core/BlueprintArchitect.java` (catalogue complet des bâtiments MineColonies + placement scoré sur 24 candidats via `ColonyDistricts`).
  - `core/ArchitectPolicy.java` (socle de départ immuable `Bâtisseur N1 -> Bûcheron -> Mine`, démographie naturelle `Résidences -> Enfants -> École -> Bibliothèque` sans forcer la Taverne, sécurité par quartier -> Quartier Militaire `Caserne / Archerie / Combat Academy`, pondération par Doctrine).
  - `GovernorSavedData.java` (persistance `doctrines`, `customWeights`, `districtAngles`).
  - `network/GovernorNetwork.java` (protocole `"11"`), `network/StateResponsePacket.java`, `client/WindowGovernor.java`, `gui/window_governor.xml` (6ᵉ onglet Guide `?`, sélecteur de Doctrine, 5 boutons piliers Custom, panneau de Nomination citoyen), `ColonyGovernorMod.java`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : **v1.2.0** « Recrutement Manuel, Refonte Visuelle MineColonies & Guide Chapitré » (protocole `11` inchangé).
  Corrections & Refonte UX :
  1. **Fin de l'embauche auto du Gouverneur à la pose de l'HdV** (`ModGovernorJobs.java`) : `GOVERNOR_WORK_MODULE` instancie un `WorkerBuildingModule` verrouillé en `HiringMode.MANUAL` dès sa création et ré-imposé dans `onColonyTick(IColony)` avant `super.onColonyTick(colony)`. `ColonyFacade.appointGovernor()` cible directement `th.getModule(ModGovernorJobs.GOVERNOR_WORK_MODULE)` et renvoie un message explicite si l'HdV est trop bas.
  2. **Refonte visuelle 100 % DA MineColonies (`420×248`)** : 14 textures pixel-art parchemin/bois/sceau doré (`governor_bg.png`, `tab_normal/active.png` en rubans marque-pages larges, `card_panel.png`, `banner_panel.png`, boutons parchemin à encre brun foncé et sceaux vert/rouge).
  3. **Navigation fluide à 7 onglets complets** (`Accueil`, `Gouv.`, `Plan`, `Stocks`, `Citoyens`, `Journal`, `Guide ?`) :
     - `Accueil` épuré en 2 cartes visuelles + bannière d'action rapide vers la nomination.
     - `Gouv.` dédié (2 colonnes : 6 boutons Personnalité + 5 piliers Perso à gauche ; liste scrollable des citoyens triés par `INT+KNO` à droite, sans aucune superposition).
     - `Guide ?` chapitré (sommaire 7 chapitres à gauche + page lisible à droite avec 12 lignes courtes `≤ 40` caractères visibles par chapitre, zéro mot coupé).
  Fichiers livrés : `ModGovernorJobs.java`, `core/ColonyFacade.java`, `network/GovernorDoctrinePacket.java`, `client/WindowGovernor.java`, `ColonyGovernorMod.java`, `gui/window_governor.xml`, 14 textures PNG, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-22 (Gemini) : **v1.2.1** « Routes intelligentes (portes, limites colonie, L1+), Cohésion des Quartiers & Logistique Post-Socle ».
  Fichiers modifiés :
  - `core/RoadBuilder.java` : pathfinding A* contraint à `colony.isCoordInColony`, budget `6000` nœuds (`HEURISTIC_WEIGHT = 1.25`), traversée des forêts (ignore `BlockTags.LOGS` pour le sol), détection des vraies portes (`BlockTags.DOORS` / `FENCE_GATES`) ou `HORIZONTAL_FACING` de la hutte avec départ 2 blocs dehors au sol, déclenchement strictement sur bâtiment `L1+` sans `WorkOrder` actif, suivi `(pos -> niveau)` uniquement en cas de succès (réparation auto après upgrade).
  - `core/BlueprintArchitect.java` : suppression de l'appel à `RoadBuilder.connectBuilding` à la pose L0 (le Bâtisseur ne détruit plus la route pendant le chantier).
  - `core/ColonyDistricts.java` : ancrage sur le 1ᵉʳ bâtiment bâti du même quartier + marge anti-mélange (`14` blocs) entre quartiers différents.
  - `core/ArchitectPolicy.java` : propose l'**Entrepôt** (`warehouse`, priorité `90 + pLog`) puis la 1ʳᵉ **Cabane de Courier** (`deliveryman`, priorité `88 + pLog`) dès le socle `Bâtisseur N1 -> Bûcheron -> Mine` en place.
  - `ColonyGovernorMod.java`, `en_us.json`, `fr_fr.json`, `docs/AI_CONTEXT.md`.
- 2026-12-23 (Gemini) : **v1.3.0** « Présence & Visuel : Skin du Gouverneur, Tournées d'Inspection & Aperçu/Rotation des 8 Quartiers » (protocole `11` inchangé).
  Nouveautés :
  1. **Skin dédié au Gouverneur (`JobGovernor.java`, `client/GovernorModelType.java`, `client/ClientGovernorEvents.java`, `governor_male.png`, `governor_female.png`)** :
     - Enregistre un `IModelType` (`colonygovernor:governor`) dans `IModelTypeRegistry` au `FMLClientSetupEvent` (côté client uniquement, 100 % sûr en serveur dédié).
     - Applique automatiquement une tenue médiévale bleu nuit/bordeaux/or avec parchemin à la ceinture (homme et femme) dès le recrutement, et restaure le skin normal au licenciement.
  2. **Tournées d'inspection physiques (`EntityAIWorkGovernor.java`)** :
     - Machine d'états 4 phases (`RETURN_HOME`, `AT_TOWN_HALL`, `WALK_TO_TARGET`, `INSPECT_TARGET`) avec le Registre du Gouverneur en main.
     - Visite prioritairement les chantiers actifs (`hasWorkOrderFor`), puis l'Entrepôt, puis une rotation des bâtiments L1+ (rayon max `140` blocs, historique récent de 8 arrêts, timeout de sécurité 85s).
  3. **Aperçu visuel & rotation manuelle des 8 quartiers (`core/ColonyDistricts.java`, `network/GovernorV1SettingsPacket.java`, `client/WindowGovernor.java`, `gui/window_governor.xml`, `ColonyGovernorMod.java`)** :
     - Boutons **`Quartiers`** et **`Pivoter 30°`** dans l'onglet *Plan* : particules colorées au sol pendant 15s (`ServerLevel.sendParticles` longue distance, compatible shaders/OptiFine/Embeddium, visibles uniquement par le joueur demandeur) + légende cardinale et coordonnées dans le chat.
     - Rotation persistée dans `GovernorSavedData`.
- 2026-12-24 (Gemini) : **v1.4.0** « Simulation & Crises : Upgrades Intelligents, Suivi Université, Crise Raid, Réparations Strictement Fonctionnelles & Relogement Auto » (protocole `11` inchangé).
  Nouveautés :
  1. **Upgrades intelligents (`core/ArchitectPolicy.java`)** :
     - Densifie les Maisons existantes (`N1 -> N2 -> N3`) dès que les lits saturent et que `maxBuilderLevel >= 2`, au lieu d'empiler des maisons N1.
     - Propose l'amélioration ciblée de Ferme/Restaurant (si nourriture tendue), Tours de Garde/Caserne, Université et Bûcheron/Mine (N2 à 8+ citoyens, N3 à 16+ citoyens) sans saturer la file des Bâtisseurs (`workOrders < 2`).
  2. **Suivi actif de l'Université (`core/UniversityResearchAdvisor.java`)** :
     - Détecte quand une `BuildingUniversity` L1+ n'a aucune recherche en cours, parcourt `IGlobalResearchTree` (`canResearch` + `isResearchRequirementsFulfilled`), recommande la recherche alignée avec la Doctrine active et crée automatiquement jusqu'à 2 réquisitions `research:*` (nettoyées dès qu'une recherche démarre).
  3. **Gestion de Crise Raid (`core/RaidCrisisManager.java`)** :
     - Surveille `IRaiderManager.isRaided()` et `willRaidTonight()`. Pendant un raid : alerte urgente, pause des nouvelles poses/upgrades non urgents dans `ArchitectPolicy` et des routes/relogements, réquisition d'urgence de rations si la nourriture est critique (`raid_supply:food`, nettoyée à la fin du raid).
  4. **Réparations strictement fonctionnelles (`core/FunctionalRepairPolicy.java`)** :
     - Ignore totalement les dégâts esthétiques (murs/toits/vitres). Ne lance `building.requestRepair(BlockPos.ZERO)` (hors raid actif) que sur perte fonctionnelle réelle : bloc de hutte détruit, lits détruits (`LivingBuildingModule` + `BedHandlingModule`), 0 four intact (`FurnaceUserModule`), ou 0 rack fonctionnel dans un Entrepôt (`IBuildingContainer.getContainers()`).
  5. **Relogement de proximité automatique (`core/HousingPolicy.java`)** :
     - Désormais actif en mode `AUTO` (gain >= `16` blocs avec `smartHousingMatching`, sinon `24` blocs) tout en restant en proposition en mode `CONSEIL` et en pause pendant les raids.
- 2026-12-24 (Gemini) : **v1.4.1** « Correctif Routes Auto & Précision Devant les Portes » (`core/RoadBuilder.java`).
  Causes identifiées :
  1. `stepAutoConnect()` faisait `return placed;` dès le 1er bâtiment éligible même en cas d'échec (`placed == 0`, ex. chunk déchargé, chemin déjà tracé ou bâtiment mitoyen `< 5` blocs) → blocage définitif en tête de file empêchant de tracer tout nouveau bâtiment fini après lui.
  2. `findGroundY()` s'appuyait sur `Heightmap.MOTION_BLOCKING_NO_LEAVES` (butait sur les auvents/balcons/porches).
  3. `collectBuildingBoxes()` élargissait chaque boîte de `+1` bloc et `carveDirtPath()` refusait toute pose dans cette marge, laissant 1 à 2 blocs d'herbe devant la porte.
  Corrections :
  - `RETRY_AFTER` (`60 s` échec A*, `20 s` chunk déchargé, réinitialisé sur montée de niveau ou clic manuel `connectAllNow`) + continuation jusqu'à `4` vérifications par cycle + `ConnectOutcome(connected, placed, transientUnloaded, reason)`.
  - `findTargetCandidates()` privilégie les bâtiments déjà connectés au réseau (jusqu'à `3` cibles testées si une route est bloquée).
  - Détection précise de la vraie porte extérieure au rez-de-chaussée (`DOUBLE_BLOCK_HALF.LOWER`, test des 2 côtés perpendiculaires de la porte, rejet des portes intérieures couvertes des 2 côtés, bonus portes doubles & perron/escalier/lanterne), marche jusqu'au premier sol convertible via `findWalkableGroundNearY`, et `apron` extérieur autorisé jusque contre le bas du perron sans jamais toucher la boîte brute ni les escaliers/dalles.
  - Notification & log serveur à chaque route tracée automatiquement.
- 2026-12-24 (Gemini) : **v1.5.0** « Coaching 2 Lignes, Boost Progressif & Permanent 99/99, Passerelles Bois, Champs Fermier & Finitions CurseForge » (protocole `12`).
  Nouveautés :
  1. **Refonte onglet Coaching sur 2 lignes (`PassiveCoachingManager.java`, `StateResponsePacket.java`, `ClientCoachingCache.java`, `WindowGovernor.java`, `window_governor.xml`)** :
     - Chaque carte de `coachedList` passe à `25 px` sur 2 lignes : Ligne 1 = **Nom du citoyen — Métier traduit** (`IJob.getNameTagDescription()` avec repli sur le nom du bâtiment), Ligne 2 = **`+X` + les 2 stats boostées traduites** (`com.colonygovernor.skill.*`).
     - Le badge natif dans la fenêtre citoyen (`ClientCoachingCache`) affiche aussi les compétences traduites.
  2. **Boost Vitesse/Hâte progressif selon `INT + KNO` & Permanent à 99/99 (`OverloadBoostManager.java`)** :
     - Paliers par moyenne `(INT + KNO) / 2` : `1–29` Vitesse I (Bâtisseurs/Gardes), `30–59` Vitesse I + Hâte I (+Couriers), `60–89` Vitesse II + Hâte I, `90–98` Vitesse II + Hâte II (+Nourriture en tension).
     - **Palier 99/99 (Âge d'or)** : **Vitesse I + Hâte I permanents** sur tous les travailleurs actifs (renouvelés chaque cycle sans coupure ; passent à **Vitesse II + Hâte II** en surcharge ou raid).
     - Interrupteur **`Boost : ON/OFF`** par colonie dans l'onglet *Citoyens*, persisté dans `GovernorSavedData`.
  3. **Passerelles en bois & largeur des routes en jeu (`RoadBuilder.java`, `GovernorV1SettingsPacket.java`, `GovernorSavedData.java`)** :
     - A* franchit désormais les ruisseaux de **1 à 4 blocs** (`waterSpanAlongAxis` vérifiant 2 berges solides, refuse rivières larges/lacs/océans) et pose des passerelles en dalles de chêne supérieures (`OAK_SLAB` `TOP`, non waterlogged) à la largeur configurée.
     - Bouton **`Larg. : 1 / 2 / 3`** dans l'onglet *Plan* (persisté par colonie).
  4. **Suivi des champs du Fermier (`FarmerFieldMonitor.java`, `GovernorEngine.java`, `GovernorQuestManager.java`)** :
     - Inspecte `BuildingFarmer$FarmerFieldsModule` et `FarmField` : alerte + réquisition `farm_field:*` si une Ferme L1+ n'a aucun champ assigné, alerte dédiée si tous les champs assignés n'ont aucune graine configurée.
  5. **Finitions CurseForge** : `mod_version=1.5.0` dans `gradle.properties`, `logoFile="logo.png"` dans `META-INF/mods.toml`, et emblème `logo.png` (`512×512`).
- 2026-12-24 (Gemini) : **v1.5.1** « Icônes de Potion Fiche Citoyen (zéro particule), Urbanisme 3 Couronnes / Entrepôt Central, Espacement Mur-à-Mur & Audit d'Activité Bûcheron » (protocole `13`).
  Nouveautés :
  1. **Effets de potion du Gouverneur sans particules (`ModGovernorEffects.java`, `OverloadBoostManager.java`, `StateResponsePacket.java`, `ClientCoachingCache.java`, `MainWindowCitizenMixin.java`, `WindowGovernor.java`)** :
     - Enregistrement du `MobEffect` dédié `colonygovernor:governor_boon` (*Élan du Gouverneur*, icône `18×18` `textures/mob_effect/governor_boon.png`), appliqué en parallèle de Vitesse / Hâte avec `visible = false` (**zéro particule en jeu**) et `showIcon = true`.
     - Lors d'un **clic droit sur un citoyen** (`MainWindowCitizen`), affiche jusqu'à 3 icônes `16×16` en bas à droite (Élan du Gouverneur, Vitesse `I/II`, Hâte `I/II`) ; cliquer sur une icône bascule le texte de détail/durée (ou *Permanent 99/99*).
     - Marqueur compact `⚡I/II` sur la ligne 2 de l'onglet *Citoyens* dans `WindowGovernor`.
  2. **Urbanisme en 3 couronnes & Entrepôt central (`ColonyDistricts.java`, `BlueprintArchitect.java`, `GovernorConfig.java`)** :
     - Couronne 1 (`12–28` blocs) : Entrepôt (priorité absolue au centre + tolérance de pente `5` blocs), Couriers, Restaurant, Bâtisseur, Hôpital.
     - Couronne 2 (`24–54` blocs) : Artisans, Maisons/Taverne, Savoir.
     - Couronne 3 (`38–82` blocs) : Agricole, Extraction, Militaire.
     - Scan initial démarrant à la couronne préférée de chaque quartier (`preferredScanMinRadius`) afin que Fermes/Mines/Bûcherons n'occupent plus le centre-ville.
     - Marge mur-à-mur réelle `buildingSpacingMargin = 7` blocs (configurable `4..16`, `12` blocs autour des Fermes, `8` blocs autour de l'HdV) + courbe en cloche (`bellCurveScore`) + pénalité mur-à-mur universelle.
  3. **Audit d'activité réelle des travailleurs & Bûcheron (`CitizenPulseMonitor.java`)** :
     - Vérifie sur chaque `BuildingLumberjack` L1+ si la zone restreinte (`shouldRestrict`) est vide, s'il n'y a plus d'arbres dans un rayon de `32` blocs, ou si la replantation est coupée.
     - Détecte en journée (hors pluie/raid/maladie) les récolteurs continus immobiles (`<= 2` blocs sur `4` cycles consécutifs) et remonte les signaux avec localisation dans l'onglet *Citoyens*.
- 2026-12-27 (Gemini) : **v1.5.2** « Agriculture Autonome : Champs Blueprint/Épouvantail à Capacité Max & Choix Automatique des Cultures » (protocole `13` inchangé).
  Signatures MineColonies `1.1.1323` vérifiées au `javap` :
  - `BuildingExtensionsModule` (`getOwnedExtensions()`, `getFreeExtensions()`, `canAssignExtension()`, `assignExtension()`, `markDirty()`).
  - `FarmField` (`create(BlockPos, Level)`, `getSeed()`, `setSeed(ItemStack)`, `setRadius(Direction, int)`, `isValidPlacement(IColony)`).
  - `BlockScarecrow` (`ModBlocks.blockScarecrow`, ID `minecolonies:blockhutfield`, `HALF`, exige `isFaceSturdy(Direction.UP)` dessous).
  - `WorkOrderDecoration.create(WorkOrderType, packName, path, translationKey, location, rotation, mirror, currentLevel)`.
  Nouveautés :
  1. **Résolution de schémas de champs du Structure Pack (`BlueprintArchitect.java`)** : `resolveFieldBlueprint(colony)` détecte les blueprints de champs contenant `ModBlocks.blockScarecrow` (`<= 17×17` prioritaire, puis `<= 23×23` et noms usuels).
  2. **Exploitation à capacité maximale par Fermier (`FarmerFieldMonitor.java`)** :
     - Assigne automatiquement tous les champs libres à proximité jusqu'à `min(5, buildingLevel)` champs par Ferme.
     - Choisit et diversifie automatiquement les cultures (`FarmField.setSeed`) à partir des graines en stock (Entrepôt, HdV, racks des Fermes : Blé, Carottes, Pommes de terre, Betteraves, cultures MineColonies et `CropBlock` moddés ; repli sur Blé si stock vide).
     - En mode `AUTO` + `Auto-Pose ON`, crée les champs manquants jusqu'à la capacité max : **Mode 1** lance un `WorkOrderDecoration` du champ stylisé du pack actif (construit par le Bâtisseur), **Mode 2** (repli si le pack n'a pas de schéma de champ) pose un `BlockScarecrow` du stock sur un `9×9` fertile plat avec dalle de chêne supérieure waterlogged dessous pour irriguer sans trou d'eau, puis enregistre et assigne le `FarmField`.
- 2026-12-27 (Gemini) : **v1.6.0** « Atelier de Départ (Table de Craft Survie) & Livraison Directe au Bâtisseur » (protocole `14`).
  Nouveautés :
  1. **Détection Table de craft & helpers de livraison (`GovernorTools.java`, `StateResponsePacket.java`, `WindowGovernor.java`)** :
     - `GovernorTools.ToolSet` inclut `hasCraftingTable` : détecte une Table de craft dans le coffre de l'HdV/Entrepôt **ou posée physiquement dans/à côté de l'Hôtel de Ville**.
     - Ajout `storageSnapshot`, `countMatching`, `extractMatching`, `insertIntoBuilding`, `canAcceptItem`.
     - Badge **Établi / Bench** affiché sur `toolsLine` dans l'onglet *Gén.*.
  2. **Atelier de Départ & Livraison Directe (`StarterWorkshopPolicy.java`, `GovernorEngine.java`, `GovernorConfig.java`)** :
     - **Livraison directe (0 Courier, ou secours Bâtisseur si Couriers surchargés) :** distribue directement depuis l'HdV/Entrepôt le bois, la cobblestone, les matériaux de chantier (`BuildingBuilder.getNeededResources()`, y compris la 1ʳᵉ Cabane de Bâtisseur L0) et les outils/stacks demandés (`IBuilding.getOpenRequestsByRequestableType()`).
     - **Craft 100 % survie avec Table de craft :** moteur récursif (profondeur max 3 sur `RecipeType.CRAFTING`, ex. `Bûches → Planches → Bâtons → Outils pierre/bois`, `Planches → Escaliers/Dalles/Portes/Clôtures`, `Cobblestone → Escaliers/Murets`, `Charbon + Bâtons → Torches`) avec validation atomique et consommation exacte des matières premières.
     - **Relais automatique aux artisans MineColonies :** coupe les outils dès qu'un Forgeron est bâti, les blocs bois complexes dès la Scierie, et les blocs pierre dès le Maçon.
     - Option serveur `v1.enableStarterWorkshop = true`.
- 2026-12-27 (Gemini) : **v1.6.1** « Répondeur Natif Gouverneur, Atelier Corrigé (FR/EN + StackList), Animations Physiques & Activité en Direct » (protocole `15`).
  Signatures MineColonies `1.1.1323` vérifiées au `javap` :
  - `AbstractRequestResolver<IDeliverable>`, `IRequestResolverFactory<GovernorRequestResolver>`, `StandardFactoryController.registerNewFactory(...)` (`getSerializationId = 28641`), `IRequestManager.onProviderAddedToColony(...)`, `reassignRequest(...)`, `updateRequestState(..., RequestState.RESOLVED)`, `overruleRequest(...)`, `ItemStorage.getItemStack()`, `StackList.getStacks()`.
  Nouveautés & correctifs :
  1. **Répondeur officiel « Gouverneur » (`GovernorRequestResolver.java`, `GovernorRequestResolverFactory.java`)** :
     - Enregistré avec priorité `50` (après Entrepôt/Couriers et artisans dédiés, avant le Joueur) : MineColonies affiche désormais **Gouverneur** dans la colonne Répondeur des requêtes.
     - Récupère automatiquement les requêtes bloquées sur le Joueur (`reclaimEligiblePlayerRequests`) dès que les ingrédients ou l'Établi sont déposés à l'HdV.
  2. **Correction complète craft & livraison (`StarterWorkshopPolicy.java`, `GovernorWorkshopQueue.java`, `GovernorTools.java`)** :
     - Lecture directe de `BuildingBuilderResource.getItemStack()` (fin du bug de résolution par nom traduit en français).
     - Support complet `Tool`, `Stack` et `StackList`, livraison directe depuis l'HdV même si des Couriers existent (les Couriers ne lisent pas l'HdV), et clôture réelle de la requête (`RESOLVED` / `overruleRequest`).
     - Filet de sécurité serveur (`tickFailSafe`, timeout 35s) et restitution propre des items en main sur arrêt serveur / annulation de requête.
  3. **Animations physiques & Activité en direct (`EntityAIWorkGovernor.java`, `StateResponsePacket.java`, `WindowGovernor.java`)** :
     - Craft animé face à la Table de craft (gestes de bras `swing` + sons `WOOD_HIT` / `VILLAGER_WORK_TOOLSMITH`).
     - Livraison animée avec l'**item réel tenu en main**, marche jusqu'à la hutte du demandeur, geste de remise + son `ITEM_PICKUP`.
     - Ligne **Activité en direct** sur l'onglet *Gén.* (craft/livraison/tournée en cours ou diagnostic d'ingrédient/Établi manquant) + notifications non masquées dans le Journal et le Chat.
- 2026-12-27 (Gemini) : **v1.6.2** « Correctif Critique Atelier & Répondeur (signe getMissingFromPlayer + IItemHandler direct + IDeliverable universel) » (protocole `15` inchangé).
  Causes racines prouvées au `javap -c` :
  1. **`BuildingBuilderResource.getMissingFromPlayer()` retourne `(amountPlayer + amountAvailable) - getAmount()` (NÉGATIF quand des matériaux manquent !)** → `StarterWorkshopPolicy` et `ResourceScrollReader` ignoraient 100 % des matériaux manquants du Bâtisseur. Corrigé avec `Math.max(0, res.getAmount() - res.getAvailable() - res.getAmountInDelivery())`.
  2. **`AbstractBuilding.getHandlers()` renvoie `Collections.emptyList()` si aucun citoyen n'est assigné** → `GovernorTools.buildingHandlers()` interroge désormais directement `ForgeCapabilities.ITEM_HANDLER` sur `getTileEntity()` (coffre de hutte en premier) et `getContainers()` (racks), en plus de `getHandlers()`, et élargit la recherche d'Établi à 12 blocs autour de l'Hôtel de Ville.
  3. **Correspondance universelle `IDeliverable` (`StarterWorkshopPolicy`, `GovernorRequestResolver`)** :
     - Utilise `TypeConstants.DELIVERABLE`, `TypeConstants.ITOKEN`, `TypeConstants.ILOCATION` et `IBuildingBasedRequester.getBuilding(...)`.
     - `reclaimEligiblePlayerRequests` scanne directement `getPlayerResolver().getAllAssignedRequests()` et `getRetryingRequestResolver().getAllAssignedRequests()` (+ log d'audit compact `Workshop audit`).
     - Gère **tous** les types `IDeliverable` (`Stack`, `MinimumStack`, `StackList`, `Tag`, `Tool`, `Food`, `Burnable`) via `deliverable.matches(...)` + `IConcreteDeliverable.getRequestedItems()` + `IRequest.getDisplayStacks()`.
     - Clôture aussi les requêtes ouvertes correspondantes lors d'un pré-approvisionnement Bâtisseur (`AbstractBuilding.overruleNextOpenRequestWithStack`).
- 2026-12-29 (Gemini) : **v1.6.3** « Synchronisation Répondeur Gouverneur & Fin des Requêtes Doublons du Bâtisseur » (protocole `15` inchangé).
  Causes racines confirmées au `javap -c` + `latest.log` :
  1. `AbstractBuilding.overruleNextOpenRequestWithStack(...)` ne ferme qu'UNE requête `RequestState.IN_PROGRESS` et strictement `isRequestStuck()` (`playerResolver`/`retryingResolver`), ignorant les requêtes `ASSIGNED`/`CREATED`/`GovernorRequestResolver`.
  2. `StarterWorkshopPolicy.evaluate()` ne vérifiait pas le stock physique déjà déposé dans la Cabane de Bâtisseur (`countPhysicalItemInBuilding`) ni si une requête ouverte existait déjà (`tryClaimOpenRequest`) — il vidait l'HdV en mode anonyme (`requestToken = null`), laissant la requête ouverte affichée sur `Player`.
  3. Plafond de livraison à `32` / craft à `16` laissant des requêtes partielles, et `Workshop audit` sautait les requêtes filtrées (`hasChildren`/`!IDeliverable`) avant de remplir `sample=[]`.
  Correctifs :
  - `core/GovernorTools.java` : ajout `physicalBuildingHandlers()` (dédupliqué par `BlockPos` pour zéro double-comptage) et `countPhysicalItemInBuilding()`.
  - `core/GovernorWorkshopQueue.java` : clôture/réconciliation de TOUTES les requêtes ouvertes correspondantes du bâtiment (`ASSIGNED`, `CREATED`, `IN_PROGRESS`, `Governor`/`Player`/`Retrying`), registre `recentDeliveries` (3 min) + tâches `alreadyDelivered` pour clore proprement les requêtes doublons tardives du Bâtisseur sans double retrait en stock, `MAX_QUEUE_SIZE = 16`, `markDirty()` sur bâtiment et `IRequestManager`.
  - `core/GovernorRequestResolver.java` : `tryClaimOpenRequest()` appelé par `StarterWorkshopPolicy` avant tout pré-approvisionnement anonyme, réclamation jusqu'à `8` requêtes/cycle, et audit `Workshop audit` complet loguant chaque requête ignorée et sa raison.
  - `core/StarterWorkshopPolicy.java` : plafond `64` items en livraison & craft, `effectiveAvailable = Math.max(res.getAvailable(), inBuilding)`, priorité `findRecentDeliveryCover` et `tryClaimOpenRequest`.
- 2026-12-29 (Gemini) : **v1.6.4** « Audit Global, Inventaire Citoyen Gouverneur, Auto-Craft des Huttes (`blockhut*`), Lisibilité Quêtes & Routes 2 Passes » (protocole `15` inchangé).
  Bugs corrigés :
  1. **Inventaire personnel du Gouverneur ignoré (`GovernorTools.java`)** : `colonyStorageHandlers()` / `countTownHallItem()` / `countTownHallMatching()` ne lisaient plus `buildingHandlers()` dès qu'un coffre d'HdV existait → un bloc ou outil donné directement au PNJ Gouverneur était invisible pour les requêtes, les quêtes et `inspect()`. Ajout de `governorCitizenHandlers()` (réflexion cachée `getInventory()`, `IItemHandler` ou `InvWrapper(Container)`), séparation stricte `physicalStorageHandlers()` (dépôts coffres/racks) vs `colonyStorageHandlers()` (lecture/consommation), protection 2 passes contre la consommation d'items abîmés/enchantés + rollback atomique dans `consumeItem()`.
  2. **Requêtes orphelines après rechargement / échec en cours de route (`GovernorRequestResolver.java`, `GovernorWorkshopQueue.java`, `EntityAIWorkGovernor.java`, `GovernorEngine.java`)** : ajout de `resumeOrphanedGovernorRequests()` (reprend ou relâche toute requête restée assignée à `GovernorRequestResolver` sans tâche mémoire), `failAndReleaseActive()` sur échec de pickup/craft/cible disparue, et `reservedRawInputs()` pour éviter d'engager les mêmes matières premières sur deux crafts simultanés.
  3. **Rafraîchissement instantané & Resource Scroll cohérent (`StateResponsePacket.java`, `ResourceScrollReader.java`)** : `GovernorQuestManager.refresh()` appelé à l'ouverture/refresh du GUI ; `ResourceScrollReader` déduit désormais les blocs déjà déposés physiquement dans la Cabane de Bâtisseur.
  4. **Auto-craft des blocs de hutte `blockhut*` (`StarterWorkshopPolicy.java`, `GovernorQuestManager.java`, `GovernorWorkshopQueue.java`)** : en mode `AUTO` avec Établi et matières premières, le Gouverneur crafte lui-même ses `blockhut*` (`MAX_CRAFT_DEPTH = 4`, réserve `1` `structurize:sceptergold` pour ne jamais consommer le dernier Outil Bâtir du joueur, crafte un neuf depuis `1 cobble + 2 sticks` + outils en bois/coffre/bottes cuir si besoin, dépôt `depositOnly` à l'HdV avec repli inventaire Gouverneur si coffres pleins).
  5. **Lisibilité onglet Quêtes / Réquisitions (`window_governor.xml`, `WindowGovernor.java`, `en_us.json`, `fr_fr.json`)** : cartes bordées 2 lignes (`questLine1` + `questLine2` pleine largeur sous le bouton *Livrer*), suppression de la répétition *Pour poser X (…)*, troncature propre `ellipsizePlain()`, textes `scroll_row` et `blockerText` raccourcis.
  6. **Correctif Routes (`RoadBuilder.java`)** : jusqu'à 3 entrées candidates par bâtiment, A* en 2 passes (Passe 1 stricte dy≤1 / pont ≤6 / pénalité champs ; Passe 2 repli dy≤2 / pont ≤8 / pelouses à ciel ouvert sans modifier d'autres bâtiments), gestion `SEAGRASS`/`KELP`, bouton manuel *Tracer Routes* réinitialisant `done` + `retries`, diagnostics A* détaillés (`exp`, `minD`, `blk[raw,border,slope,water,unld]`).
- 2026-12-29 (Gemini) : **v1.6.5** « Correctifs Audit v1.6.4 (7 bugs + anti-double-booking intra-cycle) » (protocole `15` inchangé).
  Correctifs :
  1. **Anti-perte d'items (`GovernorTools.depositOrFallback`, `GovernorWorkshopQueue`)** : tous les remboursements/rollbacks/surplus (`cancelByRequest`, `finishOrAbortActive`, `executeCraftStep`, `pickupFromStorage`, `depositOnly`, `refundColonyOnStopping`, rollback `consumeItem`) essaient coffres centraux → inventaire Gouverneur → drop `ItemEntity` à l'Hôtel de Ville (hors `synchronized (q)`).
  2. **Réservation complète (`GovernorWorkshopQueue`, `StarterWorkshopPolicy`)** : `reservedRawInputs()` inclut désormais les livraisons directes (`outputItem` + `desiredCount`), `pendingDirectMatchers()` + `countUnreservedCleanMatching()` évitent de promettre deux fois le dernier outil, et `StarterWorkshopPolicy.evaluate()` décrémente `storageSnap` au fil du cycle.
  3. **Cohérence stricte `isCleanStack()` (`GovernorTools`, `GovernorQuestManager`)** : `storageSnapshot`, `countItem`/`countCleanItem`, `countMatching`/`countCleanMatching`, `countTownHallItem`/`countTownHallMatching`, `consumeItem` et `extractMatching` partagent exactement le même filtre (`!damaged && !enchanted && !colonygovernor:*`).
  4. **Routes propres (`RoadBuilder`)** : la passe 2 assouplie autorise enfin la pose de `DIRT_PATH` sur les pelouses à ciel ouvert des coins de schémas (tuiles centrales uniquement, sans toucher aux feuillages/murs) ; les `OAK_SLAB` ne sont posés que sur les ponts validés par A* / `waterSpanAlongAxis()` (fini les dalles isolées en bord de lac) ; `connectAllNow()` sépare `laidRoutes` (`16`) et `attempts` (`48`).
  5. **Lecture seule GUI & absence de verrous imbriqués (`StateResponsePacket`, `GovernorQuestManager`)** : `visibleQuests()` remplace `refresh()` dans `StateResponsePacket.fromColony()` (zéro XP/save/chat/craft à l'ouverture) ; `ensureRequisition()` et `refresh()` exécutent notifications, XP, saves et `tryScheduleHutCraft()` hors `synchronized (map)`.
  6. **File pleine & reprises orphelines (`GovernorRequestResolver`, `GovernorWorkshopQueue`)** : `isQueueFull()` empêche l'assignation quand les `16` slots sont occupés ; `resolveRequest()` garde la garde `hasTaskForRequest()` ; `resumeOrphanedGovernorRequests()` relâche les requêtes si `AUTO` est coupé ou raid actif et journalise les erreurs.
  7. **Robustesse `governorCitizenHandlers()` (`GovernorTools`)** : exige `cd.getJob() instanceof JobGovernor` même dans la boucle HdV et remplace les drapeaux `boolean` figés par des caches `ConcurrentHashMap<Class<?>, Optional<Method>>`.
