package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.GovernorSavedData;
import com.mirage.colonygovernor.client.ClientCoachingCache;
import com.mirage.colonygovernor.client.ClientGovernorBridge;
import com.mirage.colonygovernor.core.ArchitectPolicy;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.BlueprintArchitect;
import com.mirage.colonygovernor.core.CitizenPulseMonitor;
import com.mirage.colonygovernor.core.ColonyDiagnostics;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.ColonyRuntime;
import com.mirage.colonygovernor.core.ColonyState;
import com.mirage.colonygovernor.core.GovernorAction;
import com.mirage.colonygovernor.core.GovernorDoctrine;
import com.mirage.colonygovernor.core.GovernorProfile;
import com.mirage.colonygovernor.core.GovernorQuestManager;
import com.mirage.colonygovernor.core.GovernorRuntime;
import com.mirage.colonygovernor.core.GovernorTools;
import com.mirage.colonygovernor.core.GovernorWorkshopQueue;
import com.mirage.colonygovernor.core.NotificationInbox;
import com.mirage.colonygovernor.core.OverloadBoostManager;
import com.mirage.colonygovernor.core.PassiveCoachingManager;
import com.mirage.colonygovernor.core.ResourceScrollReader;
import com.mirage.colonygovernor.core.RoadBuilder;
import com.mirage.colonygovernor.core.StockTracker;
import com.mirage.colonygovernor.plan.ColonyPlanEvaluator;
import net.minecraft.core.BlockPos;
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

/** Instantane complet v1.5 serveur -> client (protocole 15). */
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
        int coachingStatBonus,
        double coachingXpPerCycle,
        boolean coachingEnabled,
        boolean autoPlaceEnabled,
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
        int courierStaffed,
        int courierBuilt,
        String courierStatusKey,
        int builderStaffed,
        int builderBuilt,
        int builderFree,
        int builderMaxLevel,
        int builderReqLevel,
        String builderStatusKey,
        int injuredCitizens,
        int guardCount,
        int recommendedGuards,
        int foodStock,
        String vitalsStatusKey,
        boolean hasClipboard,
        boolean hasResourceScroll,
        boolean hasBuildTool,
        boolean hasCraftingTable,
        int securityComplaints,
        int unprotectedBuildings,
        int housingComplaints,
        int healthComplaints,
        int foodComplaints,
        List<PlanGoalView> planGoals,
        List<StockView> stocks,
        List<BlockerView> blockers,
        List<QuestView> quests,
        List<CoachedView> coachedWorkers,
        List<InboxView> inboxMessages,
        List<ProposalView> proposals,
        List<LogEntryView> logs,
        Component feedback,
        boolean autoPathsEnabled,
        boolean autoClaimEnabled,
        int maxCoachingBonus,
        int boostedWorkersCount,
        int boostAmplifier,
        String boostReasonKey,
        List<CitizenMsgView> citizenMessages,
        String doctrineId,
        int[] customWeights,
        int childrenCount,
        List<CandidateView> governorCandidates,
        boolean overloadBoostEnabled,
        boolean permanentBoostActive,
        int pathWidth,
        List<BoostedCitizenView> boostedCitizens,
        Component liveActivity
) {
    private static final int MAX_LIST = 40;

    public record PlanGoalView(String label, int minLevel, String statusKey) {}
    public record StockView(String label, boolean isItemRow, int count, double ratePerMin) {}
    public record BlockerView(BlockPos buildingPos, Component buildingName, Component itemDescription) {}
    public record QuestView(int id, int amount, Component itemName, Component reason) {}
    public record CoachedView(
            int citizenId,
            String citizenName,
            String buildingName,
            Component jobName,
            String skillsLabel,
            Component skillsDisplay,
            int statBonus,
            double xpPerCycle,
            BlockPos buildingPos
    ) {}
    public record InboxView(long ageSeconds, boolean unread, Component text) {}
    public record ProposalView(int id, Component title, Component target, Component reason) {}
    public record LogEntryView(long ageSeconds, ColonyRuntime.LogKind kind, Component text) {}
    public record CitizenMsgView(String who, String kindName, String text, BlockPos buildingPos) {}
    public record CandidateView(int citizenId, String name, int intel, int kno, String currentJob, boolean isCurrentGovernor) {}
    public record BoostedCitizenView(int citizenId, int speedAmp, int hasteAmp, boolean permanent, int durationSeconds, String reasonKey) {}

    public static StateResponsePacket notFound(ResourceLocation dimension, int colonyId) {
        return new StateResponsePacket(
                dimension, colonyId, false, false, "",
                AutonomyLevel.OFF, "", 1, 1, 2, 1, 1.2, true, false, NotificationInbox.ChatNotifyMode.ONCE, 0,
                0, 0, 0, 0, 0.0, false, false, 0,
                0, 0, "", "",
                0, Component.empty(), Component.empty(), 0, 0,
                0, 0, 0, 0.0,
                0, 0, "com.colonygovernor.gui.diag.ok",
                0, 0, 0, 0, 1, "com.colonygovernor.gui.diag.ok",
                0, 0, 0, 0, "com.colonygovernor.gui.vitals.ok",
                false, false, false, false,
                0, 0, 0, 0, 0,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                Component.translatable("com.colonygovernor.gui.colony_not_found"),
                true, true, 25, 0, 0, "", List.of(),
                "builder", new int[]{4, 4, 4, 3, 3}, 0, List.of(),
                true, false, 2, List.of(), Component.empty()
        );
    }

    public static StateResponsePacket fromColony(ResourceLocation dimension, IColony colony, ServerPlayer player, Component feedback) {
        GovernorSavedData.syncFromDiskIfNeeded(colony);
        boolean canManage = ColonyFacade.canManage(colony, player);
        AutonomyLevel mode = GovernorManager.getLevel(colony);
        String governorName = GovernorManager.getAssignedGovernor(colony)
                .map(c -> c.getName() != null ? c.getName() : "")
                .orElse("");
        GovernorProfile profile = GovernorProfile.fromColony(colony);
        GovernorTools.ToolSet tools = GovernorTools.inspect(colony);
        ColonyState state = ColonyFacade.snapshot(colony);
        ColonyRuntime runtime = GovernorRuntime.of(colony);
        ColonyPlanEvaluator.PlanProgress planProgress = ColonyPlanEvaluator.evaluate(colony);
        List<ColonyDiagnostics.LocatedBlocker> locatedBlockers =
                ColonyDiagnostics.inspectLocatedBlockers(colony, tools.maxBlockedScan());
        ColonyFacade.WarehouseSummary warehouses = ColonyFacade.inspectWarehouses(colony);
        ColonyFacade.HousingSummary housing = ColonyFacade.housingStats(colony);
        StockTracker.Snapshot stockSnap = StockTracker.sample(colony);
        ColonyDiagnostics.CourierReport courierDiag = ColonyDiagnostics.inspectCouriers(colony);
        ColonyDiagnostics.BuilderReport builderDiag = ColonyDiagnostics.inspectBuilders(colony);
        ColonyDiagnostics.VitalsReport vitalsDiag = ColonyDiagnostics.inspectVitals(colony);
        ColonyDiagnostics.HappinessComplaints complaints = ColonyDiagnostics.inspectComplaints(colony);
        OverloadBoostManager.BoostStatus boostStatus = OverloadBoostManager.lastStatus(colony);
        long now = ColonyFacade.gameTime(colony);

        Component firstBuilding = locatedBlockers.isEmpty() ? Component.empty() : locatedBlockers.get(0).buildingName();
        Component firstItem = locatedBlockers.isEmpty() ? Component.empty() : locatedBlockers.get(0).itemDescription();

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
            stockViews.add(new StockView(cat.name(), false, stockSnap.count(cat), stockSnap.rate(cat)));
        }
        for (StockTracker.PrimaryItemStock item : stockSnap.topPrimaryItems()) {
            if (stockViews.size() >= MAX_LIST - 8) break;
            stockViews.add(new StockView(item.displayName(), true, item.count(), item.ratePerMin()));
        }
        for (ResourceScrollReader.MissingMaterial mm : ResourceScrollReader.lastMissing(colony)) {
            if (stockViews.size() >= MAX_LIST) break;
            stockViews.add(new StockView("[Scroll] " + mm.displayName(), true, -mm.missingCount(), mm.availableCount()));
        }

        List<BlockerView> blockerViews = new ArrayList<>();
        for (ColonyDiagnostics.LocatedBlocker lb : locatedBlockers) {
            if (blockerViews.size() >= MAX_LIST) break;
            blockerViews.add(new BlockerView(lb.buildingPos(), lb.buildingName(), lb.itemDescription()));
        }

        List<QuestView> questViews = new ArrayList<>();
        for (GovernorQuestManager.RequisitionQuest q : GovernorQuestManager.visibleQuests(colony)) {
            if (questViews.size() >= MAX_LIST) break;
            questViews.add(new QuestView(q.id(), q.amount(), q.itemName(), q.reason()));
        }

        List<CoachedView> coachedViews = new ArrayList<>();
        for (PassiveCoachingManager.CoachedWorker cw : PassiveCoachingManager.activeCoached(colony)) {
            if (coachedViews.size() >= MAX_LIST) break;
            coachedViews.add(new CoachedView(
                    cw.citizenId(), cw.citizenName(), cw.buildingName(), cw.jobName(),
                    cw.skillsLabel(), cw.skillsDisplay(), cw.statBonus(), cw.xpPerCycle(), cw.buildingPos()));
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

        List<CitizenMsgView> msgViews = new ArrayList<>();
        for (CitizenPulseMonitor.CitizenSignal sig : CitizenPulseMonitor.activeSignals(colony)) {
            if (msgViews.size() >= MAX_LIST) break;
            msgViews.add(new CitizenMsgView(sig.citizenName(), sig.kind().name(), sig.text(), sig.buildingPos()));
        }

        List<CandidateView> candidateViews = new ArrayList<>();
        for (ColonyFacade.GovernorCandidate gc : ColonyFacade.listGovernorCandidates(colony)) {
            if (candidateViews.size() >= MAX_LIST) break;
            candidateViews.add(new CandidateView(
                    gc.citizenId(), gc.name(), gc.intelligence(), gc.knowledge(),
                    gc.currentJobName(), gc.isCurrentGovernor()));
        }

        List<BoostedCitizenView> boostedViews = new ArrayList<>();
        for (OverloadBoostManager.CitizenBoost cb : OverloadBoostManager.activeCitizenBoosts(colony)) {
            if (boostedViews.size() >= MAX_LIST) break;
            boostedViews.add(new BoostedCitizenView(
                    cb.citizenId(), cb.speedAmp(), cb.hasteAmp(),
                    cb.permanent(), cb.durationSeconds(), cb.reasonKey()));
        }

        return new StateResponsePacket(
                dimension, colony.getID(), true, canManage,
                state.colonyName() != null ? state.colonyName() : "",
                mode, governorName,
                profile.intelligence(), profile.knowledge(), profile.actionBudget(),
                PassiveCoachingManager.computeStatBonus(profile),
                PassiveCoachingManager.computeXpPerCycle(profile),
                PassiveCoachingManager.isEnabled(colony),
                ArchitectPolicy.isAutoPlaceEnabled(colony),
                NotificationInbox.getMode(colony),
                NotificationInbox.unreadCount(colony),
                state.citizens(), state.maxCitizens(), state.unemployed(), state.vacantSlots(),
                state.happiness(), state.underAttack(),
                ColonyFacade.isNativeAutoHiring(colony), ColonyFacade.countNativeAutoModules(colony),
                planProgress.completedStages(), planProgress.totalStages(),
                planProgress.currentStageName(), planProgress.nextGoalSummary(),
                locatedBlockers.size(), firstBuilding, firstItem,
                warehouses.warehouseCount(), warehouses.totalItems(),
                housing.usedBeds(), housing.totalBeds(), housing.opportunities(), housing.avgDistance(),
                courierDiag.staffedCouriers(), courierDiag.builtCouriers(), courierDiag.statusKey(),
                builderDiag.staffedBuilders(), builderDiag.builtBuilders(), builderDiag.freeBuilders(),
                builderDiag.maxBuilderLevel(), builderDiag.requiredPlanLevel(), builderDiag.statusKey(),
                vitalsDiag.injuredCount(), vitalsDiag.guardCount(), vitalsDiag.recommendedGuards(),
                vitalsDiag.foodStock(), vitalsDiag.statusKey(),
                tools.hasClipboard(), tools.hasResourceScroll(), tools.hasBuildTool(), tools.hasCraftingTable(),
                complaints.securityComplaints(), complaints.unprotectedBuildings(),
                complaints.housingComplaints(), complaints.healthComplaints(), complaints.foodComplaints(),
                goalViews, stockViews, blockerViews, questViews, coachedViews, inboxViews, proposalViews, logViews,
                feedback != null ? feedback : Component.empty(),
                RoadBuilder.isAutoPathsEnabled(colony),
                BlueprintArchitect.isAutoClaimEnabled(colony),
                PassiveCoachingManager.maxCoachingBonus(),
                boostStatus.boostedWorkers(),
                boostStatus.amplifier(),
                boostStatus.reasonKey(),
                msgViews,
                GovernorDoctrine.getPreset(colony).id(),
                GovernorDoctrine.getCustomWeights(colony),
                ColonyFacade.countChildren(colony),
                candidateViews,
                OverloadBoostManager.isEnabled(colony),
                boostStatus.permanent(),
                RoadBuilder.getPathWidth(colony),
                boostedViews,
                GovernorWorkshopQueue.liveActivity(colony)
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
        buf.writeVarInt(msg.coachingStatBonus());
        buf.writeDouble(msg.coachingXpPerCycle());
        buf.writeBoolean(msg.coachingEnabled());
        buf.writeBoolean(msg.autoPlaceEnabled());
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

        buf.writeVarInt(msg.courierStaffed());
        buf.writeVarInt(msg.courierBuilt());
        buf.writeUtf(msg.courierStatusKey());
        buf.writeVarInt(msg.builderStaffed());
        buf.writeVarInt(msg.builderBuilt());
        buf.writeVarInt(msg.builderFree());
        buf.writeVarInt(msg.builderMaxLevel());
        buf.writeVarInt(msg.builderReqLevel());
        buf.writeUtf(msg.builderStatusKey());
        buf.writeVarInt(msg.injuredCitizens());
        buf.writeVarInt(msg.guardCount());
        buf.writeVarInt(msg.recommendedGuards());
        buf.writeVarInt(msg.foodStock());
        buf.writeUtf(msg.vitalsStatusKey());

        buf.writeBoolean(msg.hasClipboard());
        buf.writeBoolean(msg.hasResourceScroll());
        buf.writeBoolean(msg.hasBuildTool());
        buf.writeBoolean(msg.hasCraftingTable());
        buf.writeVarInt(msg.securityComplaints());
        buf.writeVarInt(msg.unprotectedBuildings());
        buf.writeVarInt(msg.housingComplaints());
        buf.writeVarInt(msg.healthComplaints());
        buf.writeVarInt(msg.foodComplaints());

        buf.writeVarInt(msg.planGoals().size());
        for (PlanGoalView g : msg.planGoals()) {
            buf.writeUtf(g.label());
            buf.writeVarInt(g.minLevel());
            buf.writeUtf(g.statusKey());
        }
        buf.writeVarInt(msg.stocks().size());
        for (StockView s : msg.stocks()) {
            buf.writeUtf(s.label());
            buf.writeBoolean(s.isItemRow());
            buf.writeVarInt(s.count());
            buf.writeDouble(s.ratePerMin());
        }
        buf.writeVarInt(msg.blockers().size());
        for (BlockerView b : msg.blockers()) {
            buf.writeBlockPos(b.buildingPos());
            buf.writeComponent(b.buildingName());
            buf.writeComponent(b.itemDescription());
        }
        buf.writeVarInt(msg.quests().size());
        for (QuestView q : msg.quests()) {
            buf.writeVarInt(q.id());
            buf.writeVarInt(q.amount());
            buf.writeComponent(q.itemName());
            buf.writeComponent(q.reason());
        }
        buf.writeVarInt(msg.coachedWorkers().size());
        for (CoachedView c : msg.coachedWorkers()) {
            buf.writeVarInt(c.citizenId());
            buf.writeUtf(c.citizenName());
            buf.writeUtf(c.buildingName());
            buf.writeComponent(c.jobName());
            buf.writeUtf(c.skillsLabel());
            buf.writeComponent(c.skillsDisplay());
            buf.writeVarInt(c.statBonus());
            buf.writeDouble(c.xpPerCycle());
            buf.writeBlockPos(c.buildingPos());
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

        buf.writeBoolean(msg.autoPathsEnabled());
        buf.writeBoolean(msg.autoClaimEnabled());
        buf.writeVarInt(msg.maxCoachingBonus());
        buf.writeVarInt(msg.boostedWorkersCount());
        buf.writeVarInt(msg.boostAmplifier());
        buf.writeUtf(msg.boostReasonKey() != null ? msg.boostReasonKey() : "");
        buf.writeVarInt(msg.citizenMessages().size());
        for (CitizenMsgView cm : msg.citizenMessages()) {
            buf.writeUtf(cm.who());
            buf.writeUtf(cm.kindName());
            buf.writeUtf(cm.text());
            buf.writeBlockPos(cm.buildingPos());
        }

        buf.writeUtf(msg.doctrineId() != null ? msg.doctrineId() : "builder");
        int[] cw = (msg.customWeights() != null && msg.customWeights().length == 5)
                ? msg.customWeights() : new int[]{4, 4, 4, 3, 3};
        for (int i = 0; i < 5; i++) {
            buf.writeVarInt(cw[i]);
        }
        buf.writeVarInt(msg.childrenCount());
        buf.writeVarInt(msg.governorCandidates().size());
        for (CandidateView cv : msg.governorCandidates()) {
            buf.writeVarInt(cv.citizenId());
            buf.writeUtf(cv.name());
            buf.writeVarInt(cv.intel());
            buf.writeVarInt(cv.kno());
            buf.writeUtf(cv.currentJob());
            buf.writeBoolean(cv.isCurrentGovernor());
        }

        buf.writeBoolean(msg.overloadBoostEnabled());
        buf.writeBoolean(msg.permanentBoostActive());
        buf.writeVarInt(msg.pathWidth());
        buf.writeVarInt(msg.boostedCitizens().size());
        for (BoostedCitizenView bc : msg.boostedCitizens()) {
            buf.writeVarInt(bc.citizenId());
            buf.writeVarInt(bc.speedAmp());
            buf.writeVarInt(bc.hasteAmp());
            buf.writeBoolean(bc.permanent());
            buf.writeVarInt(bc.durationSeconds());
            buf.writeUtf(bc.reasonKey() != null ? bc.reasonKey() : "");
        }
        buf.writeComponent(msg.liveActivity() != null ? msg.liveActivity() : Component.empty());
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
        int coachingStatBonus = buf.readVarInt();
        double coachingXpPerCycle = buf.readDouble();
        boolean coachingEnabled = buf.readBoolean();
        boolean autoPlaceEnabled = buf.readBoolean();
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

        int courierStaffed = buf.readVarInt();
        int courierBuilt = buf.readVarInt();
        String courierStatusKey = buf.readUtf();
        int builderStaffed = buf.readVarInt();
        int builderBuilt = buf.readVarInt();
        int builderFree = buf.readVarInt();
        int builderMaxLevel = buf.readVarInt();
        int builderReqLevel = buf.readVarInt();
        String builderStatusKey = buf.readUtf();
        int injuredCitizens = buf.readVarInt();
        int guardCount = buf.readVarInt();
        int recommendedGuards = buf.readVarInt();
        int foodStock = buf.readVarInt();
        String vitalsStatusKey = buf.readUtf();

        boolean hasClipboard = buf.readBoolean();
        boolean hasResourceScroll = buf.readBoolean();
        boolean hasBuildTool = buf.readBoolean();
        boolean hasCraftingTable = buf.readBoolean();
        int securityComplaints = buf.readVarInt();
        int unprotectedBuildings = buf.readVarInt();
        int housingComplaints = buf.readVarInt();
        int healthComplaints = buf.readVarInt();
        int foodComplaints = buf.readVarInt();

        int nGoals = Math.min(buf.readVarInt(), MAX_LIST);
        List<PlanGoalView> goals = new ArrayList<>(nGoals);
        for (int i = 0; i < nGoals; i++) goals.add(new PlanGoalView(buf.readUtf(), buf.readVarInt(), buf.readUtf()));

        int nStocks = Math.min(buf.readVarInt(), MAX_LIST);
        List<StockView> stocks = new ArrayList<>(nStocks);
        for (int i = 0; i < nStocks; i++) stocks.add(new StockView(buf.readUtf(), buf.readBoolean(), buf.readVarInt(), buf.readDouble()));

        int nBlockers = Math.min(buf.readVarInt(), MAX_LIST);
        List<BlockerView> blockers = new ArrayList<>(nBlockers);
        for (int i = 0; i < nBlockers; i++) blockers.add(new BlockerView(buf.readBlockPos(), buf.readComponent(), buf.readComponent()));

        int nQuests = Math.min(buf.readVarInt(), MAX_LIST);
        List<QuestView> quests = new ArrayList<>(nQuests);
        for (int i = 0; i < nQuests; i++) quests.add(new QuestView(buf.readVarInt(), buf.readVarInt(), buf.readComponent(), buf.readComponent()));

        int nCoached = Math.min(buf.readVarInt(), MAX_LIST);
        List<CoachedView> coached = new ArrayList<>(nCoached);
        for (int i = 0; i < nCoached; i++) {
            coached.add(new CoachedView(
                    buf.readVarInt(), buf.readUtf(), buf.readUtf(), buf.readComponent(),
                    buf.readUtf(), buf.readComponent(), buf.readVarInt(), buf.readDouble(), buf.readBlockPos()));
        }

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

        boolean autoPathsEnabled = buf.readBoolean();
        boolean autoClaimEnabled = buf.readBoolean();
        int maxCoachingBonus = buf.readVarInt();
        int boostedWorkersCount = buf.readVarInt();
        int boostAmplifier = buf.readVarInt();
        String boostReasonKey = buf.readUtf();

        int nMsgs = Math.min(buf.readVarInt(), MAX_LIST);
        List<CitizenMsgView> citizenMsgs = new ArrayList<>(nMsgs);
        for (int i = 0; i < nMsgs; i++) {
            citizenMsgs.add(new CitizenMsgView(buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readBlockPos()));
        }

        String doctrineId = buf.readUtf();
        int[] customWeights = new int[5];
        for (int i = 0; i < 5; i++) {
            customWeights[i] = buf.readVarInt();
        }
        int childrenCount = buf.readVarInt();
        int nCands = Math.min(buf.readVarInt(), MAX_LIST);
        List<CandidateView> candidates = new ArrayList<>(nCands);
        for (int i = 0; i < nCands; i++) {
            candidates.add(new CandidateView(
                    buf.readVarInt(), buf.readUtf(), buf.readVarInt(), buf.readVarInt(),
                    buf.readUtf(), buf.readBoolean()));
        }

        boolean overloadBoostEnabled = buf.readBoolean();
        boolean permanentBoostActive = buf.readBoolean();
        int pathWidth = buf.readVarInt();
        int nBoosted = Math.min(buf.readVarInt(), MAX_LIST);
        List<BoostedCitizenView> boostedCitizens = new ArrayList<>(nBoosted);
        for (int i = 0; i < nBoosted; i++) {
            boostedCitizens.add(new BoostedCitizenView(
                    buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    buf.readBoolean(), buf.readVarInt(), buf.readUtf()));
        }
        Component liveActivity = buf.readComponent();

        return new StateResponsePacket(
                dimension, colonyId, found, canManage, colonyName, mode, governorName,
                governorInt, governorKno, actionBudget, coachingStatBonus, coachingXpPerCycle,
                coachingEnabled, autoPlaceEnabled, chatNotifyMode, unreadMessages,
                citizens, maxCitizens, unemployed, vacantSlots, happiness, underAttack,
                nativeAutoHiring, nativeAutoModules,
                planCompletedStages, planTotalStages, planStageName, planNextGoal,
                blockedRequestsCount, firstBlockerBuilding, firstBlockerItem,
                warehouseCount, warehouseItems, usedBeds, totalBeds, rehomeOpportunities, avgHomeDistance,
                courierStaffed, courierBuilt, courierStatusKey,
                builderStaffed, builderBuilt, builderFree, builderMaxLevel, builderReqLevel, builderStatusKey,
                injuredCitizens, guardCount, recommendedGuards, foodStock, vitalsStatusKey,
                hasClipboard, hasResourceScroll, hasBuildTool, hasCraftingTable,
                securityComplaints, unprotectedBuildings, housingComplaints, healthComplaints, foodComplaints,
                goals, stocks, blockers, quests, coached, inbox, proposals, logs, feedback,
                autoPathsEnabled, autoClaimEnabled, maxCoachingBonus, boostedWorkersCount, boostAmplifier, boostReasonKey, citizenMsgs,
                doctrineId, customWeights, childrenCount, candidates,
                overloadBoostEnabled, permanentBoostActive, pathWidth, boostedCitizens, liveActivity
        );
    }

    public static void handle(StateResponsePacket msg, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() ->
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
                    ClientCoachingCache.update(msg);
                    ClientGovernorBridge.handleStateResponse(msg);
                })
        );
        ctx.setPacketHandled(true);
    }
}
