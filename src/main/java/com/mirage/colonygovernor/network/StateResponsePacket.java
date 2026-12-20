package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.client.ClientGovernorBridge;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.ColonyRuntime;
import com.mirage.colonygovernor.core.ColonyState;
import com.mirage.colonygovernor.core.GovernorAction;
import com.mirage.colonygovernor.core.GovernorProfile;
import com.mirage.colonygovernor.core.GovernorRuntime;
import com.mirage.colonygovernor.core.NotificationInbox;
import com.mirage.colonygovernor.core.PassiveCoachingManager;
import com.mirage.colonygovernor.core.StockTracker;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Instantane complet envoye serveur -> client pour alimenter les 5 onglets de WindowGovernor. */
public record StateResponsePacket(
        ResourceLocation dimension,
        int colonyId,
        boolean found,
        boolean canManage,
        String colonyName,
        AutonomyLevel mode,
        String governorName,
        int governorInt,
        int governorKno,
        int actionBudget,
        boolean coachingEnabled,
        NotificationInbox.ChatNotifyMode chatNotifyMode,
        int unreadMessages,
        int citizens,
        int maxCitizens,
        int unemployed,
        int vacantSlots,
        double happiness,
        boolean underAttack,
        boolean nativeAutoHiring,
        int nativeAutoModules,
        int planCompletedStages,
        int planTotalStages,
        String planStageName,
        String planNextGoal,
        int blockedRequestsCount,
        Component firstBlockerBuilding,
        Component firstBlockerItem,
        int warehouseCount,
        int warehouseItems,
        int usedBeds,
        int totalBeds,
        int rehomeOpportunities,
        double avgHomeDistance,
        List<PlanGoalView> planGoals,
        List<StockView> stocks,
        List<BlockerView> blockers,
        List<CoachedView> coachedWorkers,
        List<InboxView> inboxMessages,
        List<ProposalView> proposals,
        List<LogEntryView> logs,
        Component feedback
) {
    private static final int MAX_LIST = 40;

    public record PlanGoalView(String label, int minLevel, String statusKey) {}
    public record StockView(String category, int count, double ratePerMin) {}
    public record BlockerView(Component buildingName, Component itemDescription) {}
    public record CoachedView(String citizenName, String buildingName, String skillsLabel, String bonusLabel) {}
    public record InboxView(long ageSeconds, boolean unread, Component text) {}
    public record ProposalView(int id, Component title, Component target, Component reason) {}
    public record LogEntryView(long ageSeconds, ColonyRuntime.LogKind kind, Component text) {}

    public static StateResponsePacket notFound(ResourceLocation dimension, int colonyId) {
        return new StateResponsePacket(
                dimension, colonyId, false, false, "",
                AutonomyLevel.OFF, "", 1, 1, 2, true, NotificationInbox.ChatNotifyMode.ONCE, 0,
                0, 0, 0, 0, 0.0, false, false, 0,
                0, 0, "", "",
                0, Component.empty(), Component.empty(), 0, 0,
                0, 0, 0, 0.0,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                Component.translatable("com.colonygovernor.gui.colony_not_found")
        );
    }

    public static StateResponsePacket fromColony(ResourceLocation dimension, IColony colony, ServerPlayer player, Component feedback) {
        boolean canManage = ColonyFacade.canManage(colony, player);
        AutonomyLevel mode = GovernorManager.getLevel(colony);
        String governorName = GovernorManager.getAssignedGovernor(colony)
                .map(c -> c.getName() != null ? c.getName() : "")
                .orElse("");
        GovernorProfile profile = GovernorProfile.fromColony(colony);
        ColonyState state = ColonyFacade.snapshot(colony);
        ColonyRuntime runtime = GovernorRuntime.of(colony);
        ColonyPlanEvaluator.PlanProgress planProgress = ColonyPlanEvaluator.evaluate(colony);
        ColonyFacade.BlockerSummary blockers = ColonyFacade.inspectBlockers(colony, 15);
        ColonyFacade.WarehouseSummary warehouses = ColonyFacade.inspectWarehouses(colony);
        ColonyFacade.HousingSummary housing = ColonyFacade.housingStats(colony);
        StockTracker.Snapshot stockSnap = StockTracker.sample(colony);
        long now = ColonyFacade.gameTime(colony);

        Component firstBuilding = blockers.samples().isEmpty() ? Component.empty() : blockers.samples().get(0).buildingName();
        Component firstItem = blockers.samples().isEmpty() ? Component.empty() : blockers.samples().get(0).itemDescription();

        List<PlanGoalView> goalViews = new ArrayList<>();
        if (!planProgress.isComplete()) {
            for (ColonyPlanEvaluator.GoalProgress gp : planProgress.currentStageGoals()) {
                String statusKey = switch (gp.state()) {
                    case MISSING -> "com.colonygovernor.plan.status.missing";
                    case UNBUILT -> "com.colonygovernor.plan.status.unbuilt";
                    case UNSTAFFED -> "com.colonygovernor.plan.status.unstaffed";
                    case DONE -> "com.colonygovernor.plan.status.done";
                };
                goalViews.add(new PlanGoalView(gp.goal().label(), gp.goal().minLevel(), statusKey));
            }
        }

        List<StockView> stockViews = new ArrayList<>();
        for (StockTracker.Category cat : StockTracker.Category.values()) {
            stockViews.add(new StockView(cat.name(), stockSnap.count(cat), stockSnap.rate(cat)));
        }

        List<BlockerView> blockerViews = new ArrayList<>();
        for (ColonyFacade.BlockedRequest br : blockers.samples()) {
            blockerViews.add(new BlockerView(br.buildingName(), br.itemDescription()));
        }

        List<CoachedView> coachedViews = new ArrayList<>();
        for (PassiveCoachingManager.CoachedWorker cw : PassiveCoachingManager.activeCoached(colony)) {
            if (coachedViews.size() >= MAX_LIST) break;
            coachedViews.add(new CoachedView(cw.citizenName(), cw.buildingName(), cw.skillsLabel(), cw.bonusLabel()));
        }

        List<InboxView> inboxViews = new ArrayList<>();
        for (NotificationInbox.InboxEntry ie : NotificationInbox.recent(colony, 20)) {
            long age = Math.max(0L, (now - ie.tick()) / 20L);
            inboxViews.add(new InboxView(age, ie.unread(), ie.text()));
        }

        List<ProposalView> proposalViews = new ArrayList<>();
        for (ColonyRuntime.Proposal p : runtime.pending()) {
            if (proposalViews.size() >= MAX_LIST) break;
            GovernorAction action = p.action();
            Component title = (action.detailTitle() != null && !action.detailTitle().equals(Component.empty()))
                    ? action.detailTitle() : action.description();
            Component target = action.detailTarget() != null ? action.detailTarget() : Component.empty();
            Component reason = action.detailReason() != null ? action.detailReason() : Component.empty();
            proposalViews.add(new ProposalView(p.id(), title, target, reason));
        }

        List<LogEntryView> logViews = new ArrayList<>();
        for (ColonyRuntime.LogEntry entry : runtime.recentLog(15)) {
            long ageSeconds = Math.max(0L, (now - entry.tick()) / 20L);
            logViews.add(new LogEntryView(ageSeconds, entry.kind(), entry.text()));
        }

        return new StateResponsePacket(
                dimension, colony.getID(), true, canManage,
                state.colonyName() != null ? state.colonyName() : "",
                mode, governorName,
                profile.intelligence(), profile.knowledge(), profile.actionBudget(),
                PassiveCoachingManager.isEnabled(colony),
                NotificationInbox.getMode(colony),
                NotificationInbox.unreadCount(colony),
                state.citizens(), state.maxCitizens(), state.unemployed(), state.vacantSlots(),
                state.happiness(), state.underAttack(),
                ColonyFacade.isNativeAutoHiring(colony), ColonyFacade.countNativeAutoModules(colony),
                planProgress.completedStages(), planProgress.totalStages(),
                planProgress.currentStageName(), planProgress.nextGoalSummary(),
                blockers.totalBlocked(), firstBuilding, firstItem,
                warehouses.warehouseCount(), warehouses.totalItems(),
                housing.usedBeds(), housing.totalBeds(), housing.opportunities(), housing.avgDistance(),
                goalViews, stockViews, blockerViews, coachedViews, inboxViews, proposalViews, logViews,
                feedback != null ? feedback : Component.empty()
        );
    }

    public static void encode(StateResponsePacket msg, FriendlyByteBuf buf) {
        buf.writeResourceLocation(msg.dimension());
        buf.writeVarInt(msg.colonyId());
        buf.writeBoolean(msg.found());
        buf.writeBoolean(msg.canManage());
        buf.writeUtf(msg.colonyName());
        buf.writeEnum(msg.mode());
        buf.writeUtf(msg.governorName());
        buf.writeVarInt(msg.governorInt());
        buf.writeVarInt(msg.governorKno());
        buf.writeVarInt(msg.actionBudget());
        buf.writeBoolean(msg.coachingEnabled());
        buf.writeEnum(msg.chatNotifyMode());
        buf.writeVarInt(msg.unreadMessages());
        buf.writeVarInt(msg.citizens());
        buf.writeVarInt(msg.maxCitizens());
        buf.writeVarInt(msg.unemployed());
        buf.writeVarInt(msg.vacantSlots());
        buf.writeDouble(msg.happiness());
        buf.writeBoolean(msg.underAttack());
        buf.writeBoolean(msg.nativeAutoHiring());
        buf.writeVarInt(msg.nativeAutoModules());
        buf.writeVarInt(msg.planCompletedStages());
        buf.writeVarInt(msg.planTotalStages());
        buf.writeUtf(msg.planStageName() != null ? msg.planStageName() : "");
        buf.writeUtf(msg.planNextGoal() != null ? msg.planNextGoal() : "");
        buf.writeVarInt(msg.blockedRequestsCount());
        buf.writeComponent(msg.firstBlockerBuilding());
        buf.writeComponent(msg.firstBlockerItem());
        buf.writeVarInt(msg.warehouseCount());
        buf.writeVarInt(msg.warehouseItems());
        buf.writeVarInt(msg.usedBeds());
        buf.writeVarInt(msg.totalBeds());
        buf.writeVarInt(msg.rehomeOpportunities());
        buf.writeDouble(msg.avgHomeDistance());

        buf.writeVarInt(msg.planGoals().size());
        for (PlanGoalView g : msg.planGoals()) {
            buf.writeUtf(g.label());
            buf.writeVarInt(g.minLevel());
            buf.writeUtf(g.statusKey());
        }
        buf.writeVarInt(msg.stocks().size());
        for (StockView s : msg.stocks()) {
            buf.writeUtf(s.category());
            buf.writeVarInt(s.count());
            buf.writeDouble(s.ratePerMin());
        }
        buf.writeVarInt(msg.blockers().size());
        for (BlockerView b : msg.blockers()) {
            buf.writeComponent(b.buildingName());
            buf.writeComponent(b.itemDescription());
        }
        buf.writeVarInt(msg.coachedWorkers().size());
        for (CoachedView c : msg.coachedWorkers()) {
            buf.writeUtf(c.citizenName());
            buf.writeUtf(c.buildingName());
            buf.writeUtf(c.skillsLabel());
            buf.writeUtf(c.bonusLabel());
        }
        buf.writeVarInt(msg.inboxMessages().size());
        for (InboxView i : msg.inboxMessages()) {
            buf.writeVarLong(i.ageSeconds());
            buf.writeBoolean(i.unread());
            buf.writeComponent(i.text());
        }
        buf.writeVarInt(msg.proposals().size());
        for (ProposalView p : msg.proposals()) {
            buf.writeVarInt(p.id());
            buf.writeComponent(p.title());
            buf.writeComponent(p.target());
            buf.writeComponent(p.reason());
        }
        buf.writeVarInt(msg.logs().size());
        for (LogEntryView l : msg.logs()) {
            buf.writeVarLong(l.ageSeconds());
            buf.writeEnum(l.kind());
            buf.writeComponent(l.text());
        }
        buf.writeComponent(msg.feedback());
    }

    public static StateResponsePacket decode(FriendlyByteBuf buf) {
        ResourceLocation dimension = buf.readResourceLocation();
        int colonyId = buf.readVarInt();
        boolean found = buf.readBoolean();
        boolean canManage = buf.readBoolean();
        String colonyName = buf.readUtf();
        AutonomyLevel mode = buf.readEnum(AutonomyLevel.class);
        String governorName = buf.readUtf();
        int governorInt = buf.readVarInt();
        int governorKno = buf.readVarInt();
        int actionBudget = buf.readVarInt();
        boolean coachingEnabled = buf.readBoolean();
        NotificationInbox.ChatNotifyMode chatNotifyMode = buf.readEnum(NotificationInbox.ChatNotifyMode.class);
        int unreadMessages = buf.readVarInt();
        int citizens = buf.readVarInt();
        int maxCitizens = buf.readVarInt();
        int unemployed = buf.readVarInt();
        int vacantSlots = buf.readVarInt();
        double happiness = buf.readDouble();
        boolean underAttack = buf.readBoolean();
        boolean nativeAutoHiring = buf.readBoolean();
        int nativeAutoModules = buf.readVarInt();
        int planCompletedStages = buf.readVarInt();
        int planTotalStages = buf.readVarInt();
        String planStageName = buf.readUtf();
        String planNextGoal = buf.readUtf();
        int blockedRequestsCount = buf.readVarInt();
        Component firstBlockerBuilding = buf.readComponent();
        Component firstBlockerItem = buf.readComponent();
        int warehouseCount = buf.readVarInt();
        int warehouseItems = buf.readVarInt();
        int usedBeds = buf.readVarInt();
        int totalBeds = buf.readVarInt();
        int rehomeOpportunities = buf.readVarInt();
        double avgHomeDistance = buf.readDouble();

        int nGoals = Math.min(buf.readVarInt(), MAX_LIST);
        List<PlanGoalView> goals = new ArrayList<>(nGoals);
        for (int i = 0; i < nGoals; i++) goals.add(new PlanGoalView(buf.readUtf(), buf.readVarInt(), buf.readUtf()));

        int nStocks = Math.min(buf.readVarInt(), MAX_LIST);
        List<StockView> stocks = new ArrayList<>(nStocks);
        for (int i = 0; i < nStocks; i++) stocks.add(new StockView(buf.readUtf(), buf.readVarInt(), buf.readDouble()));

        int nBlockers = Math.min(buf.readVarInt(), MAX_LIST);
        List<BlockerView> blockers = new ArrayList<>(nBlockers);
        for (int i = 0; i < nBlockers; i++) blockers.add(new BlockerView(buf.readComponent(), buf.readComponent()));

        int nCoached = Math.min(buf.readVarInt(), MAX_LIST);
        List<CoachedView> coached = new ArrayList<>(nCoached);
        for (int i = 0; i < nCoached; i++) coached.add(new CoachedView(buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf()));

        int nInbox = Math.min(buf.readVarInt(), MAX_LIST);
        List<InboxView> inbox = new ArrayList<>(nInbox);
        for (int i = 0; i < nInbox; i++) inbox.add(new InboxView(buf.readVarLong(), buf.readBoolean(), buf.readComponent()));

        int nProp = Math.min(buf.readVarInt(), MAX_LIST);
        List<ProposalView> proposals = new ArrayList<>(nProp);
        for (int i = 0; i < nProp; i++) proposals.add(new ProposalView(buf.readVarInt(), buf.readComponent(), buf.readComponent(), buf.readComponent()));

        int nLog = Math.min(buf.readVarInt(), MAX_LIST);
        List<LogEntryView> logs = new ArrayList<>(nLog);
        for (int i = 0; i < nLog; i++) logs.add(new LogEntryView(buf.readVarLong(), buf.readEnum(ColonyRuntime.LogKind.class), buf.readComponent()));

        Component feedback = buf.readComponent();

        return new StateResponsePacket(
                dimension, colonyId, found, canManage, colonyName, mode, governorName,
                governorInt, governorKno, actionBudget, coachingEnabled, chatNotifyMode, unreadMessages,
                citizens, maxCitizens, unemployed, vacantSlots, happiness, underAttack,
                nativeAutoHiring, nativeAutoModules,
                planCompletedStages, planTotalStages, planStageName, planNextGoal,
                blockedRequestsCount, firstBlockerBuilding, firstBlockerItem,
                warehouseCount, warehouseItems, usedBeds, totalBeds, rehomeOpportunities, avgHomeDistance,
                goals, stocks, blockers, coached, inbox, proposals, logs, feedback
        );
    }

    public static void handle(StateResponsePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() ->
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientGovernorBridge.handleStateResponse(msg))
        );
        ctx.setPacketHandled(true);
    }
}
