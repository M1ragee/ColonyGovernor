package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.workorders.IServerWorkOrder;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Surveillance vitale (Faim, Sante, Securite) :
 * Si la colonie manque de nourriture, a des blesses ou manque de gardes, remonte en urgence (priorite 10)
 * tout chantier en attente concernant un Restaurant, une Ferme, un Hopital ou une Tour de Garde.
 */
public final class VitalSurveillancePolicy implements GovernorPolicy {

    @Override
    public String id() {
        return "vitals";
    }

    @Override
    public List<GovernorAction> evaluate(IColony colony, ColonyState state) {
        List<GovernorAction> actions = new ArrayList<>();
        ColonyDiagnostics.VitalsReport vitals = ColonyDiagnostics.inspectVitals(colony);

        boolean needFood = vitals.citizens() >= 6 && vitals.foodStock() < vitals.citizens() * 4;
        boolean needHealth = vitals.injuredCount() > 0 || vitals.happiness() < 5.0;
        boolean needSecurity = vitals.underAttack() || (vitals.recommendedGuards() > 0 && vitals.guardCount() < vitals.recommendedGuards());

        if (!needFood && !needHealth && !needSecurity) {
            return actions;
        }

        for (IServerWorkOrder wo : ColonyFacade.workOrders(colony)) {
            if (wo == null || wo.isClaimed() || wo.getPriority() >= 10) {
                continue;
            }
            IBuilding building = colony.getServerBuildingManager().getBuilding(wo.getLocation());
            if (building == null) {
                continue;
            }
            String s = building.getSchematicName() != null ? building.getSchematicName().toLowerCase(Locale.ROOT) : "";
            String reason = null;
            if (needFood && (s.contains("cook") || s.contains("restaurant") || s.contains("farm") || s.contains("baker"))) {
                reason = "Food";
            } else if (needHealth && s.contains("hospital")) {
                reason = "Health";
            } else if (needSecurity && (s.contains("guard") || s.contains("barracks") || s.contains("archery"))) {
                reason = "Security";
            }

            if (reason != null) {
                int woId = wo.getID();
                int oldPrio = wo.getPriority();
                Component bName = ColonyFacade.buildingDisplayName(building);
                String reasonLabel = reason;

                actions.add(new GovernorAction(
                        id(),
                        "vitals_prio:" + woId,
                        Component.translatable("com.colonygovernor.policy.vitals_prio_summary", bName, reasonLabel),
                        Component.translatable("com.colonygovernor.policy.vitals_prio_title", bName),
                        Component.translatable("com.colonygovernor.policy.vitals_prio_target", oldPrio),
                        Component.translatable("com.colonygovernor.policy.vitals_prio_why", reasonLabel),
                        92,
                        c -> ColonyFacade.setWorkOrderPriority(c, woId, 10)
                ));
            }
        }
        return actions;
    }
}
