package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.GovernorConfig;
import com.mirage.colonygovernor.GovernorManager;
import com.mirage.colonygovernor.core.ColonyRuntime.LogKind;
import com.mirage.colonygovernor.core.ColonyRuntime.Proposal;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.List;

/** Boucle observer -> decider -> agir, avec coaching passif permanent et notifications anti-spam. */
public final class GovernorEngine {

    /** Pour ajouter une fonction au Gouverneur : creer une GovernorPolicy et l'ajouter ici. */
    private static final List<GovernorPolicy> POLICIES = List.of(
            new WorkforcePolicy(),
            new ConstructionPolicy(),
            new HousingPolicy()
    );

    private record PlannedAction(GovernorAction action, boolean adviseOnly) {
    }

    private GovernorEngine() {
    }

    private static long lifetimeTicks() {
        return GovernorConfig.SERVER.proposalLifetimeSeconds.get() * 20L;
    }

    /** @return le nombre de changements appliques (toujours 0 en mode ADVISE ou OFF). */
    public static int runCycle(IColony colony) {
        AutonomyLevel level = GovernorManager.getLevel(colony);
        if (level == AutonomyLevel.OFF) {
            return 0;
        }

        ColonyRuntime runtime = GovernorRuntime.of(colony);
        long now = ColonyFacade.gameTime(colony);
        runtime.expire(now, lifetimeTicks());

        GovernorManager.syncNativeHiring(colony);

        GovernorProfile profile = GovernorProfile.fromColony(colony);
        PassiveCoachingManager.applyPassiveCoaching(colony, profile);

        ColonyState state = ColonyFacade.snapshot(colony);
        List<PlannedAction> planned = new ArrayList<>();
        for (GovernorPolicy policy : POLICIES) {
            try {
                boolean adviseOnly = policy.adviseOnly();
                for (GovernorAction action : policy.evaluate(colony, state)) {
                    planned.add(new PlannedAction(action, adviseOnly));
                }
            } catch (RuntimeException e) {
                ColonyGovernorMod.LOGGER.error("[Colony Governor] Policy '{}' failed", policy.id(), e);
            }
        }
        planned.sort((a, b) -> Integer.compare(b.action().priority(), a.action().priority()));

        int budget = profile.actionBudget();
        int changes = 0;
        for (PlannedAction item : planned) {
            if (budget <= 0) {
                break;
            }
            if (level == AutonomyLevel.AUTO && !item.adviseOnly()) {
                int applied = execute(colony, runtime, item.action(), LogKind.EXECUTED);
                if (applied > 0) {
                    changes += applied;
                    budget--;
                }
            } else if (propose(colony, runtime, item.action())) {
                budget--;
            }
        }
        return changes;
    }

    private static int execute(IColony colony, ColonyRuntime runtime, GovernorAction action, LogKind kind) {
        long now = ColonyFacade.gameTime(colony);
        try {
            int changes = action.executor().execute(colony);
            if (changes > 0) {
                ColonyFacade.rewardGovernorXp(colony, 2.5 * changes);
                runtime.log(now, kind, action.description());
            } else if (kind == LogKind.APPROVED) {
                runtime.log(now, LogKind.EXPIRED, action.description());
            }
            return changes;
        } catch (RuntimeException e) {
            ColonyGovernorMod.LOGGER.error("[Colony Governor] Action '{}:{}' failed",
                    action.policyId(), action.dedupKey(), e);
            runtime.log(now, LogKind.FAILED, action.description());
            return 0;
        }
    }

    private static boolean propose(IColony colony, ColonyRuntime runtime, GovernorAction action) {
        long now = ColonyFacade.gameTime(colony);
        Proposal proposal = runtime.propose(action, now, GovernorConfig.SERVER.maxPendingProposals.get());
        if (proposal == null) {
            return false;
        }
        runtime.log(now, LogKind.PROPOSED, action.description());

        MutableComponent approveButton = Component.translatable("com.colonygovernor.msg.approve_button")
                .withStyle(style -> style.withClickEvent(
                        new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/governor approve " + proposal.id())));
        MutableComponent rejectButton = Component.translatable("com.colonygovernor.msg.reject_button")
                .withStyle(style -> style.withClickEvent(
                        new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/governor reject " + proposal.id())));
        Component msg = Component.translatable(
                "com.colonygovernor.msg.proposal", colony.getName(), proposal.id(), action.description()
        ).append(" ").append(approveButton).append(" ").append(rejectButton);

        NotificationInbox.push(colony, "proposal:" + action.policyId() + ":" + action.dedupKey(), msg);
        return true;
    }

    /** @param id numero de la proposition, ou -1 pour toutes. @return le nombre de propositions appliquees avec effet. */
    public static int approve(IColony colony, int id) {
        ColonyRuntime runtime = GovernorRuntime.of(colony);
        runtime.expire(ColonyFacade.gameTime(colony), lifetimeTicks());

        int done = 0;
        for (Proposal proposal : targets(runtime, id)) {
            runtime.remove(proposal.id());
            if (execute(colony, runtime, proposal.action(), LogKind.APPROVED) > 0) {
                done++;
            }
        }
        return done;
    }

    /** @param id numero de la proposition, ou -1 pour toutes. @return le nombre de propositions refusees. */
    public static int reject(IColony colony, int id) {
        ColonyRuntime runtime = GovernorRuntime.of(colony);
        long now = ColonyFacade.gameTime(colony);
        runtime.expire(now, lifetimeTicks());

        int done = 0;
        for (Proposal proposal : targets(runtime, id)) {
            runtime.remove(proposal.id());
            runtime.suppress(proposal.action(), now + lifetimeTicks());
            runtime.log(now, LogKind.REJECTED, proposal.action().description());
            done++;
        }
        return done;
    }

    private static List<Proposal> targets(ColonyRuntime runtime, int id) {
        if (id < 0) {
            return runtime.pending();
        }
        Proposal proposal = runtime.find(id);
        return proposal == null ? List.of() : List.of(proposal);
    }
}
