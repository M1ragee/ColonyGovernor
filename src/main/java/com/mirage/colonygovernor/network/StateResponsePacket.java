package com.mirage.colonygovernor.network;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.client.ClientGovernorBridge;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.ColonyFacade;
import com.mirage.colonygovernor.core.ColonyRuntime;
import com.mirage.colonygovernor.core.ColonyState;
import com.mirage.colonygovernor.core.GovernorAction;
import com.mirage.colonygovernor.core.GovernorRuntime;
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

/** Instantane complet envoye serveur -> client pour rafraichir WindowGovernor. */
public record StateResponsePacket(
        ResourceLocation dimension,
        int colonyId,
        boolean found,
        boolean canManage,
        String colonyName,
        AutonomyLevel mode,
        String governorName,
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
        List<ProposalView> proposals,
        List<LogEntryView> logs,
        Component feedback
) {
    private static final int MAX_PROPOSALS = 50;
    private static final int MAX_LOG_ENTRIES = 10;

    public record ProposalView(int id, Component title, Component target, Component reason) {
    }

    public record LogEntryView(long ageSeconds, ColonyRuntime.LogKind kind, Component text) {
    }

    public static StateResponsePacket notFound(ResourceLocation dimension, int colonyId) {
        return new StateResponsePacket(
                dimension, colonyId, false, false, "",
                AutonomyLevel.OFF, "", 0, 0, 0, 0, 0.0, false, false, 0,
                0, 0, "", "",
                List.of(), List.of(), Component.translatable("com.colonygovernor.gui.colony_not_found")
        );
    }

    public static StateResponsePacket fromColony(ResourceLocation dimension, IColony colony, ServerPlayer player, Component feedback) {
        boolean canManage = ColonyFacade.canManage(colony, player);
        AutonomyLevel mode = GovernorManager.getLevel(colony);
        String governorName = GovernorManager.getAssignedGovernor(colony)
                .map(c -> c.getName() != null ? c.getName() : "")
                .orElse("");
        ColonyState state = ColonyFacade.snapshot(colony);
        ColonyRuntime runtime = GovernorRuntime.of(colony);
        ColonyPlanEvaluator.PlanProgress planProgress = ColonyPlanEvaluator.evaluate(colony);

        List<ProposalView> proposalViews = new ArrayList<>();
        for (ColonyRuntime.Proposal p : runtime.pending()) {
            if (proposalViews.size() >= MAX_PROPOSALS) {
                break;
            }
            GovernorAction action = p.action();
            Component title = (action.detailTitle() != null && !action.detailTitle().equals(Component.empty()))
                    ? action.detailTitle()
                    : action.description();
            Component target = action.detailTarget() != null ? action.detailTarget() : Component.empty();
            Component reason = action.detailReason() != null ? action.detailReason() : Component.empty();
            proposalViews.add(new ProposalView(p.id(), title, target, reason));
        }

        long now = ColonyFacade.gameTime(colony);
        List<LogEntryView> logViews = new ArrayList<>();
        for (ColonyRuntime.LogEntry entry : runtime.recentLog(MAX_LOG_ENTRIES)) {
            long ageSeconds = Math.max(0L, (now - entry.tick()) / 20L);
            logViews.add(new LogEntryView(ageSeconds, entry.kind(), entry.text()));
        }

        return new StateResponsePacket(
                dimension,
                colony.getID(),
                true,
                canManage,
                state.colonyName() != null ? state.colonyName() : "",
                mode,
                governorName,
                state.citizens(),
                state.maxCitizens(),
                state.unemployed(),
                state.vacantSlots(),
                state.happiness(),
                state.underAttack(),
                ColonyFacade.isNativeAutoHiring(colony),
                ColonyFacade.countNativeAutoModules(colony),
                planProgress.completedStages(),
                planProgress.totalStages(),
                planProgress.currentStageName(),
                planProgress.nextGoalSummary(),
                proposalViews,
                logViews,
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

        int propCount = Math.min(buf.readVarInt(), MAX_PROPOSALS);
        List<ProposalView> proposals = new ArrayList<>(propCount);
        for (int i = 0; i < propCount; i++) {
            proposals.add(new ProposalView(
                    buf.readVarInt(),
                    buf.readComponent(),
                    buf.readComponent(),
                    buf.readComponent()
            ));
        }

        int logCount = Math.min(buf.readVarInt(), MAX_LOG_ENTRIES);
        List<LogEntryView> logs = new ArrayList<>(logCount);
        for (int i = 0; i < logCount; i++) {
            logs.add(new LogEntryView(
                    buf.readVarLong(),
                    buf.readEnum(ColonyRuntime.LogKind.class),
                    buf.readComponent()
            ));
        }

        Component feedback = buf.readComponent();

        return new StateResponsePacket(
                dimension, colonyId, found, canManage, colonyName, mode, governorName,
                citizens, maxCitizens, unemployed, vacantSlots, happiness, underAttack,
                nativeAutoHiring, nativeAutoModules,
                planCompletedStages, planTotalStages, planStageName, planNextGoal,
                proposals, logs, feedback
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
