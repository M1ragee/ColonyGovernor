package com.mirage.colonygovernor.core;

import com.google.common.collect.ImmutableCollection;
import com.google.common.collect.ImmutableList;
import com.google.common.reflect.TypeToken;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.workerbuildings.ITownHall;
import com.minecolonies.api.colony.requestsystem.factory.IFactoryController;
import com.minecolonies.api.colony.requestsystem.location.ILocation;
import com.minecolonies.api.colony.requestsystem.manager.IRequestManager;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.request.RequestState;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.requester.IRequester;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolver;
import com.minecolonies.api.colony.requestsystem.resolver.IRequestResolverProvider;
import com.minecolonies.api.colony.requestsystem.token.IToken;
import com.minecolonies.api.util.constant.TypeConstants;
import com.minecolonies.core.colony.requestsystem.requesters.IBuildingBasedRequester;
import com.minecolonies.core.colony.requestsystem.resolvers.core.AbstractRequestResolver;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Repondeur natif MineColonies pour le Gouverneur (v1.6.3) :
 * - Priorite 50 (apres Entrepot/Couriers 150 et artisans 100, AVANT le Joueur 0).
 * - Fait afficher officiellement "Gouverneur" dans la colonne Repondeur des demandes.
 * - Permet a StarterWorkshopPolicy de reclamer les requetes ouvertes existantes avant toute livraison directe.
 * - Logue un audit detaille de chaque requete Player/Retrying (y compris celles ignorees) dans latest.log.
 */
public final class GovernorRequestResolver extends AbstractRequestResolver<IDeliverable> {

    private static final int PRIORITY = 50;
    private static final Map<ILocation, GovernorRequestResolver> REGISTERED_BY_LOCATION = new ConcurrentHashMap<>();
    private static final Map<String, String> LAST_AUDIT_BY_COLONY = new ConcurrentHashMap<>();

    public GovernorRequestResolver(ILocation location, IToken<?> token) {
        super(location, token);
    }

    public static void rememberDeserialized(GovernorRequestResolver resolver) {
        if (resolver != null && resolver.getLocation() != null) {
            REGISTERED_BY_LOCATION.put(resolver.getLocation(), resolver);
        }
    }

    public static void resetAll() {
        REGISTERED_BY_LOCATION.clear();
        LAST_AUDIT_BY_COLONY.clear();
    }

    /** Enregistre le repondeur Gouverneur sur une colonie (nouvelle ou existante) sans doublon. */
    public static void ensureRegistered(IColony colony) {
        if (colony == null || colony.getServerBuildingManager() == null || colony.getRequestManager() == null) {
            return;
        }
        ITownHall th = colony.getServerBuildingManager().getTownHall();
        if (th == null || th.getLocation() == null) {
            return;
        }
        IRequestManager rm = colony.getRequestManager();
        ILocation loc = th.getLocation();

        GovernorRequestResolver existing = REGISTERED_BY_LOCATION.get(loc);
        if (existing != null) {
            try {
                if (rm.getResolverForToken(existing.getId()) != null) {
                    return;
                }
            } catch (RuntimeException ignored) {
            }
        }

        try {
            IFactoryController fc = rm.getFactoryController();
            IToken<?> providerToken = createToken(fc);
            IToken<?> resolverToken = createToken(fc);
            GovernorRequestResolver resolver = new GovernorRequestResolver(loc, resolverToken);
            IRequestResolverProvider provider = new IRequestResolverProvider() {
                @Override
                public IToken<?> getId() {
                    return providerToken;
                }

                @Override
                public ImmutableCollection<IRequestResolver<?>> getResolvers() {
                    return ImmutableList.of(resolver);
                }
            };
            rm.onProviderAddedToColony(provider);
            REGISTERED_BY_LOCATION.put(loc, resolver);
            ColonyGovernorMod.LOGGER.info("[Colony Governor] Registered native GovernorRequestResolver for colony '{}'", colony.getName());
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.warn("[Colony Governor] Could not register GovernorRequestResolver for '{}'", colony.getName(), e);
        }
    }


    /**
     * Apres un redemarrage serveur/monde, la file memoire GovernorWorkshopQueue est vide alors que
     * MineColonies persiste les requetes deja assignees a GovernorRequestResolver.
     * On les reprend automatiquement ou on les rend au Joueur/Entrepot pour eviter tout blocage infini.
     */
    public static void resumeOrphanedGovernorRequests(IColony colony) {
        if (colony == null || colony.getRequestManager() == null || colony.getServerBuildingManager() == null) {
            return;
        }
        boolean allowResume = !RaidCrisisManager.isUnderRaid(colony)
                && GovernorManager.getLevel(colony) == AutonomyLevel.AUTO
                && (!GovernorConfig.SERVER_SPEC.isLoaded() || GovernorConfig.SERVER.enableStarterWorkshop.get());

        IRequestManager rm = colony.getRequestManager();
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null) continue;
            Map<TypeToken<?>, Collection<IToken<?>>> openMap;
            try {
                openMap = b.getOpenRequestsByRequestableType();
            } catch (RuntimeException e) {
                continue;
            }
            if (openMap == null || openMap.isEmpty()) continue;
            for (Collection<IToken<?>> col : openMap.values()) {
                if (col == null) continue;
                for (IToken<?> token : col) {
                    if (token == null || GovernorWorkshopQueue.hasTaskForRequest(colony, token)) continue;
                    try {
                        IRequestResolver<?> cur = rm.getResolverForRequest(token);
                        if (!(cur instanceof GovernorRequestResolver govRes)) continue;
                        IRequest<?> req = rm.getRequestForToken(token);
                        if (req == null) continue;
                        RequestState st = req.getState();
                        if (st == RequestState.COMPLETED || st == RequestState.CANCELLED
                                || st == RequestState.OVERRULED || st == RequestState.RESOLVED) {
                            continue;
                        }
                        if (allowResume && !GovernorWorkshopQueue.isQueueFull(colony)) {
                            GovernorWorkshopQueue.WorkshopTask resumed = StarterWorkshopPolicy.createTaskForRequest(colony, req);
                            if (resumed != null && GovernorWorkshopQueue.enqueue(colony, resumed)) {
                                ColonyGovernorMod.LOGGER.info("[Colony Governor] Resumed orphaned request '{}' after reload.",
                                        req.getShortDisplayString().getString());
                                continue;
                            }
                        }
                        rm.reassignRequest(token, List.of(govRes.getId()));
                    } catch (RuntimeException e) {
                        ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to resume/release orphaned request {}", token, e);
                    }
                }
            }
        }
    }

    /**
     * Scanne directement toutes les requetes assignees au Joueur ou en attente (Retrying)
     * et les reassigne au Gouverneur des qu'il peut les livrer, les crafter ou les reconcilier.
     */
    public static void reclaimEligiblePlayerRequests(IColony colony) {
        if (colony == null || RaidCrisisManager.isUnderRaid(colony)
                || GovernorManager.getLevel(colony) != AutonomyLevel.AUTO) {
            return;
        }
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableStarterWorkshop.get()) {
            return;
        }
        IRequestManager rm = colony.getRequestManager();
        if (rm == null) return;

        Set<IToken<?>> candidates = new LinkedHashSet<>();
        try {
            if (rm.getPlayerResolver() != null) {
                candidates.addAll(rm.getPlayerResolver().getAllAssignedRequests());
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (rm.getRetryingRequestResolver() != null) {
                candidates.addAll(rm.getRetryingRequestResolver().getAllAssignedRequests());
            }
        } catch (RuntimeException ignored) {
        }

        int reclaimed = 0;
        StringBuilder sampleReqs = new StringBuilder();
        for (IToken<?> token : candidates) {
            try {
                IRequest<?> req = rm.getRequestForToken(token);
                if (req == null) {
                    appendSample(sampleReqs, "NULL_REQ(" + token + ")");
                    continue;
                }
                String label = req.getShortDisplayString().getString();
                String reqType = req.getRequest() != null ? req.getRequest().getClass().getSimpleName() : "null";
                RequestState state = req.getState();

                if (req.hasChildren()) {
                    appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",skip=hasChildren)");
                    continue;
                }
                if (!(req.getRequest() instanceof IDeliverable)) {
                    appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",skip=notDeliverable)");
                    continue;
                }
                if (GovernorWorkshopQueue.hasTaskForRequest(colony, token)) {
                    appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",skip=queued)");
                    continue;
                }
                if (reclaimed >= 8) {
                    appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",skip=batchCap)");
                    continue;
                }
                IBuilding target = findRequesterBuilding(colony, req);
                if (target == null) {
                    String rClass = req.getRequester() != null ? req.getRequester().getClass().getSimpleName() : "null";
                    appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",skip=noTarget:" + rClass + ")");
                    continue;
                }
                if (StarterWorkshopPolicy.canFulfillRequest(colony, req)) {
                    rm.reassignRequest(token, List.of());
                    IRequestResolver<?> after = rm.getResolverForRequest(token);
                    boolean ownedByGov = after instanceof GovernorRequestResolver;
                    if (ownedByGov) {
                        reclaimed++;
                        appendSample(sampleReqs, label + "(" + reqType + ",CLAIMED->Governor)");
                    } else {
                        String afterName = after != null ? after.getClass().getSimpleName() : "null";
                        appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",reassign->" + afterName + ")");
                    }
                } else {
                    appendSample(sampleReqs, label + "(" + reqType + ",st=" + state + ",b=" + ColonyFacade.buildingDisplayName(target).getString() + ",skip=cantFulfill)");
                }
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.warn("[Colony Governor] Reclaim request failed for token {}", token, e);
            }
        }

        boolean bench = GovernorTools.inspect(colony).hasCraftingTable();
        int stockKinds = GovernorTools.storageSnapshot(colony).size();
        String sig = "bench=" + bench + "|stockKinds=" + stockKinds + "|playerReqs=" + candidates.size()
                + "|reclaimed=" + reclaimed + "|sample=[" + sampleReqs + "]";
        String key = ColonyFacade.keyOf(colony);
        if (!sig.equals(LAST_AUDIT_BY_COLONY.put(key, sig))) {
            ColonyGovernorMod.LOGGER.info("[Colony Governor] Workshop audit ({}): {}", colony.getName(), sig);
        }
    }

    private static void appendSample(StringBuilder sb, String entry) {
        if (sb.length() >= 260) return;
        if (sb.length() > 0) sb.append(", ");
        sb.append(entry);
    }

    /**
     * Tente de reclamer une requete ouverte existante sur un batiment pour un item donne
     * afin que le Gouverneur apparaisse comme Repondeur officiel au lieu d'une livraison anonyme.
     * Retourne true si une requete est desormais geree par GovernorRequestResolver.
     */
    public static boolean tryClaimOpenRequest(IColony colony, IBuilding target, Item item) {
        if (colony == null || target == null || item == null) {
            return false;
        }
        IRequestManager rm = colony.getRequestManager();
        if (rm == null) return false;
        ItemStack probe = new ItemStack(item, 1);

        Set<IToken<?>> tokens = new LinkedHashSet<>();
        try {
            Map<TypeToken<?>, Collection<IToken<?>>> openMap = target.getOpenRequestsByRequestableType();
            if (openMap != null) {
                for (Collection<IToken<?>> col : openMap.values()) {
                    if (col != null) tokens.addAll(col);
                }
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (rm.getPlayerResolver() != null) {
                tokens.addAll(rm.getPlayerResolver().getAllAssignedRequests());
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (rm.getRetryingRequestResolver() != null) {
                tokens.addAll(rm.getRetryingRequestResolver().getAllAssignedRequests());
            }
        } catch (RuntimeException ignored) {
        }

        IRequestResolver<?> playerRes = rm.getPlayerResolver();
        IRequestResolver<?> retryRes = rm.getRetryingRequestResolver();

        for (IToken<?> tok : tokens) {
            if (tok == null) continue;
            try {
                IRequest<?> req = rm.getRequestForToken(tok);
                if (req == null || req.hasChildren() || !(req.getRequest() instanceof IDeliverable deliv)) {
                    continue;
                }
                IBuilding owner = findRequesterBuilding(colony, req);
                if (owner == null || !target.getPosition().equals(owner.getPosition())) {
                    continue;
                }
                if (!deliv.matches(probe)) {
                    continue;
                }
                RequestState st = req.getState();
                if (st == RequestState.COMPLETED || st == RequestState.CANCELLED
                        || st == RequestState.OVERRULED || st == RequestState.RESOLVED) {
                    continue;
                }
                IRequestResolver<?> cur = rm.getResolverForRequest(tok);
                if (cur instanceof GovernorRequestResolver) {
                    return true;
                }
                if (cur == playerRes || cur == retryRes) {
                    if (StarterWorkshopPolicy.canFulfillRequest(colony, req)) {
                        rm.reassignRequest(tok, List.of());
                        if (rm.getResolverForRequest(tok) instanceof GovernorRequestResolver) {
                            return true;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        return false;
    }

    static IToken<?> createToken(IFactoryController fc) {
        return fc.getNewInstance(TypeConstants.ITOKEN);
    }

    @Override
    public TypeToken<? extends IDeliverable> getRequestType() {
        return TypeConstants.DELIVERABLE;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean isValid() {
        return true;
    }

    @Override
    public MutableComponent getRequesterDisplayName(IRequestManager manager, IRequest<?> request) {
        return Component.translatable("com.colonygovernor.resolver.name");
    }

    @Override
    public boolean canResolveRequest(IRequestManager manager, IRequest<? extends IDeliverable> request) {
        if (manager == null || request == null) {
            return false;
        }
        IColony colony = manager.getColony();
        if (colony == null || RaidCrisisManager.isUnderRaid(colony)) {
            return false;
        }
        if (GovernorManager.getLevel(colony) != AutonomyLevel.AUTO) {
            return false;
        }
        if (GovernorConfig.SERVER_SPEC.isLoaded() && !GovernorConfig.SERVER.enableStarterWorkshop.get()) {
            return false;
        }
        if (GovernorWorkshopQueue.isQueueFull(colony)
                && !GovernorWorkshopQueue.hasTaskForRequest(colony, request.getId())) {
            return false;
        }
        return StarterWorkshopPolicy.canFulfillRequest(colony, request);
    }

    @Override
    public List<IToken<?>> attemptResolveRequest(IRequestManager manager, IRequest<? extends IDeliverable> request) {
        return new ArrayList<>();
    }

    @Override
    public void resolveRequest(IRequestManager manager, IRequest<? extends IDeliverable> request) {
        if (manager == null || request == null) {
            return;
        }
        IColony colony = manager.getColony();
        if (colony == null) {
            return;
        }
        if (GovernorWorkshopQueue.hasTaskForRequest(colony, request.getId())) {
            return;
        }
        GovernorWorkshopQueue.WorkshopTask task = StarterWorkshopPolicy.createTaskForRequest(colony, request);
        if (task == null) {
            try {
                manager.reassignRequest(request.getId(), List.of(getId()));
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to release unfulfillable request {}", request.getId(), e);
            }
            return;
        }
        if (!GovernorWorkshopQueue.enqueue(colony, task)) {
            ColonyGovernorMod.LOGGER.info("[Colony Governor] Workshop queue full (deferred request '{}').",
                    request.getShortDisplayString().getString());
            try {
                manager.reassignRequest(request.getId(), List.of(getId()));
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.warn("[Colony Governor] Failed to defer request {}", request.getId(), e);
            }
        }
    }

    @Override
    public List<IRequest<?>> getFollowupRequestForCompletion(IRequestManager manager, IRequest<? extends IDeliverable> completedRequest) {
        return new ArrayList<>();
    }

    @Override
    public void onAssignedRequestBeingCancelled(IRequestManager manager, IRequest<? extends IDeliverable> request) {
        if (manager != null && manager.getColony() != null && request != null) {
            GovernorWorkshopQueue.cancelByRequest(manager.getColony(), request.getId());
        }
    }

    @Override
    public void onAssignedRequestCancelled(IRequestManager manager, IRequest<? extends IDeliverable> request) {
        if (manager != null && manager.getColony() != null && request != null) {
            GovernorWorkshopQueue.cancelByRequest(manager.getColony(), request.getId());
        }
    }

    @Override
    public void onRequestedRequestComplete(IRequestManager manager, IRequest<?> request) {
    }

    @Override
    public void onRequestedRequestCancelled(IRequestManager manager, IRequest<?> request) {
    }

    /** Retrouve le batiment MineColonies a l'origine d'une requete (via IBuildingBasedRequester, token ou position). */
    public static IBuilding findRequesterBuilding(IColony colony, IRequest<?> request) {
        if (colony == null || request == null || request.getRequester() == null) {
            return null;
        }
        IRequester req = request.getRequester();
        if (req instanceof IBuilding direct) {
            return direct;
        }
        if (req instanceof IBuildingBasedRequester bbr && colony.getRequestManager() != null) {
            try {
                Optional<IRequester> resolved = bbr.getBuilding(colony.getRequestManager(), req.getId());
                if (resolved.isPresent() && resolved.get() instanceof IBuilding b) {
                    return b;
                }
            } catch (RuntimeException ignored) {
            }
        }

        IToken<?> reqId = req.getId();
        ILocation reqLoc = req.getLocation();
        BlockPos reqPos = reqLoc != null ? reqLoc.getInDimensionLocation() : null;
        if (reqPos != null) {
            IBuilding byPos = colony.getServerBuildingManager().getBuildings().get(reqPos);
            if (byPos != null) {
                return byPos;
            }
        }
        for (IBuilding b : colony.getServerBuildingManager().getBuildings().values()) {
            if (b == null) continue;
            if (req == b || (b.getRequester() != null && req == b.getRequester())) {
                return b;
            }
            if (reqId != null && (reqId.equals(b.getId())
                    || (b.getRequester() != null && reqId.equals(b.getRequester().getId())))) {
                return b;
            }
            if (reqLoc != null && reqLoc.equals(b.getLocation())) {
                return b;
            }
        }
        return null;
    }
}
