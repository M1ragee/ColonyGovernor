package com.mirage.colonygovernor.client;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.ButtonImage;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.BOWindow;
import com.ldtteam.blockui.views.ScrollingList;
import com.ldtteam.blockui.views.View;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.network.GovernorActionPacket;
import com.mirage.colonygovernor.network.GovernorActionPacket.ActionType;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.network.RequestStatePacket;
import com.mirage.colonygovernor.network.StateResponsePacket;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;

/** Fenetre BlockUI compacte de gestion du Gouverneur (cote client uniquement). */
public class WindowGovernor extends BOWindow {

    private static final ResourceLocation XML_LOCATION =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "gui/window_governor.xml");
    private static final ResourceLocation TEX_BTN_NORMAL =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_normal.png");
    private static final ResourceLocation TEX_BTN_ACTIVE =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_active.png");

    private final ResourceLocation dimension;
    private final int colonyId;
    private final String initialColonyName;

    private StateResponsePacket currentState;
    private List<StateResponsePacket.ProposalView> proposals = List.of();
    private List<StateResponsePacket.LogEntryView> logs = List.of();

    public WindowGovernor(ResourceLocation dimension, int colonyId, String initialColonyName) {
        super(XML_LOCATION);
        this.dimension = dimension;
        this.colonyId = colonyId;
        this.initialColonyName = initialColonyName != null ? initialColonyName : ("#" + colonyId);
    }

    public boolean matchesColony(ResourceLocation dim, int id) {
        return this.colonyId == id && this.dimension.equals(dim);
    }

    @Override
    public void onOpened() {
        super.onOpened();
        ClientGovernorBridge.rememberColony(dimension, colonyId, initialColonyName);
        ClientGovernorBridge.setActiveWindow(this);
        setupControls();
        renderLoading();
        GovernorNetwork.sendToServer(new RequestStatePacket(dimension, colonyId));
    }

    @Override
    public void onClosed() {
        ClientGovernorBridge.clearActiveWindow(this);
        super.onClosed();
    }

    private void setupControls() {
        bindButton("modeOff", "com.colonygovernor.gui.mode_off",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.OFF.ordinal()));
        bindButton("modeAdvise", "com.colonygovernor.gui.mode_advise",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.ADVISE.ordinal()));
        bindButton("modeAuto", "com.colonygovernor.gui.mode_auto",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.AUTO.ordinal()));
        bindButton("approveAll", "com.colonygovernor.gui.approve_all",
                () -> sendAction(ActionType.APPROVE, -1));

        bindButton("runCycle", "com.colonygovernor.gui.run_cycle",
                () -> sendAction(ActionType.RUN_CYCLE, 0));
        bindButton("hireGov", "com.colonygovernor.gui.hire",
                () -> sendAction(ActionType.HIRE, 0));
        bindButton("fireGov", "com.colonygovernor.gui.fire",
                () -> sendAction(ActionType.FIRE, 0));
        bindButton("refresh", "com.colonygovernor.gui.refresh",
                () -> GovernorNetwork.sendToServer(new RequestStatePacket(dimension, colonyId)));
        bindButton("closeWin", "com.colonygovernor.gui.close", this::close);

        ScrollingList proposalsList = findList("proposalsList");
        if (proposalsList != null) {
            proposalsList.setEmptyText(Component.translatable("com.colonygovernor.gui.no_proposals"));
            proposalsList.setDataProvider(() -> proposals.size(), this::updateProposalRow);
        }

        ScrollingList logList = findList("logList");
        if (logList != null) {
            logList.setEmptyText(Component.translatable("com.colonygovernor.gui.no_log"));
            logList.setDataProvider(() -> logs.size(), this::updateLogRow);
        }
    }

    private void renderLoading() {
        setText("title", Component.translatable("com.colonygovernor.gui.title", initialColonyName));
        setText("governorLabel", Component.translatable("com.colonygovernor.gui.loading"));
        setText("summaryLine1", Component.empty());
        setText("summaryLine2", Component.empty());
        setText("planLine", Component.empty());
        setText("feedbackLabel", Component.empty());
        setText("proposalsHeader", Component.translatable("com.colonygovernor.gui.proposals_header", 0));
        setText("logHeader", Component.translatable("com.colonygovernor.gui.log_header"));
    }

    public void applyState(StateResponsePacket state) {
        this.currentState = state;
        this.proposals = state.proposals();
        this.logs = state.logs();

        if (!state.found()) {
            setText("title", Component.translatable("com.colonygovernor.gui.title", initialColonyName));
            setText("governorLabel", Component.translatable("com.colonygovernor.gui.colony_not_found"));
            setText("planLine", Component.empty());
            setText("feedbackLabel", state.feedback());
            setManageButtonsEnabled(false);
            refreshLists();
            return;
        }

        String displayName = state.colonyName().isBlank() ? initialColonyName : state.colonyName();
        ClientGovernorBridge.rememberColony(dimension, colonyId, displayName);
        setText("title", Component.translatable("com.colonygovernor.gui.title", displayName));

        Component modeLabel = Component.translatable(state.mode().translationKey());
        if (state.governorName().isBlank()) {
            setText("governorLabel", Component.translatable("com.colonygovernor.gui.governor_none", modeLabel));
        } else {
            setText("governorLabel", Component.translatable(
                    "com.colonygovernor.gui.governor_assigned", state.governorName(), modeLabel));
        }

        updateModeButton("modeOff", state.mode() == AutonomyLevel.OFF);
        updateModeButton("modeAdvise", state.mode() == AutonomyLevel.ADVISE);
        updateModeButton("modeAuto", state.mode() == AutonomyLevel.AUTO);

        setText("summaryLine1", Component.translatable(
                "com.colonygovernor.gui.summary_1",
                state.citizens(),
                state.maxCitizens(),
                state.unemployed(),
                state.vacantSlots(),
                String.format(Locale.ROOT, "%.1f", state.happiness())
        ));

        Component nativeState = Component.translatable(
                state.nativeAutoHiring() ? "com.colonygovernor.gui.state_on" : "com.colonygovernor.gui.state_off");
        setText("summaryLine2", Component.translatable(
                "com.colonygovernor.gui.summary_2",
                nativeState,
                state.nativeAutoModules()
        ));

        if (state.planTotalStages() > 0 && state.planCompletedStages() >= state.planTotalStages()) {
            setText("planLine", Component.translatable(
                    "com.colonygovernor.gui.plan_complete",
                    state.planCompletedStages(),
                    state.planTotalStages()
            ));
        } else if (state.planTotalStages() > 0) {
            setText("planLine", Component.translatable(
                    "com.colonygovernor.gui.plan_line",
                    state.planCompletedStages(),
                    state.planTotalStages(),
                    state.planStageName(),
                    state.planNextGoal()
            ));
        } else {
            setText("planLine", Component.empty());
        }

        if (!state.canManage()) {
            setText("feedbackLabel", Component.translatable("com.colonygovernor.gui.no_permission"));
        } else {
            setText("feedbackLabel", state.feedback());
        }

        setText("proposalsHeader", Component.translatable("com.colonygovernor.gui.proposals_header", proposals.size()));
        setText("logHeader", Component.translatable("com.colonygovernor.gui.log_header"));

        setManageButtonsEnabled(state.canManage());
        refreshLists();
    }

    private void updateProposalRow(int index, Pane rowPane) {
        if (index < 0 || index >= proposals.size() || !(rowPane instanceof View row)) {
            return;
        }
        StateResponsePacket.ProposalView proposal = proposals.get(index);
        boolean canManage = currentState != null && currentState.canManage();

        if (row.findPaneByID("proposalTitle") instanceof Text titleText) {
            titleText.setText(Component.translatable(
                    "com.colonygovernor.gui.proposal_title_row", proposal.id(), proposal.title()));
        }
        if (row.findPaneByID("proposalWho") instanceof Text whoText) {
            whoText.setText(proposal.target());
        }
        if (row.findPaneByID("proposalWhy") instanceof Text whyText) {
            whyText.setText(proposal.reason());
        }
        if (row.findPaneByID("proposalApprove") instanceof ButtonImage approveBtn) {
            approveBtn.setText(Component.translatable("com.colonygovernor.gui.approve_ok"));
            approveBtn.setEnabled(canManage);
            approveBtn.setHandler(btn -> sendAction(ActionType.APPROVE, proposal.id()));
        }
        if (row.findPaneByID("proposalReject") instanceof ButtonImage rejectBtn) {
            rejectBtn.setText(Component.translatable("com.colonygovernor.gui.reject_x"));
            rejectBtn.setEnabled(canManage);
            rejectBtn.setHandler(btn -> sendAction(ActionType.REJECT, proposal.id()));
        }
    }

    private void updateLogRow(int index, Pane rowPane) {
        if (index < 0 || index >= logs.size() || !(rowPane instanceof View row)) {
            return;
        }
        StateResponsePacket.LogEntryView entry = logs.get(index);
        if (row.findPaneByID("logText") instanceof Text text) {
            text.setText(Component.translatable(
                    "com.colonygovernor.gui.log_row",
                    entry.ageSeconds(),
                    Component.translatable(entry.kind().translationKey()),
                    entry.text()
            ));
        }
    }

    private void refreshLists() {
        ScrollingList proposalsList = findList("proposalsList");
        if (proposalsList != null) {
            proposalsList.refreshElementPanes();
        }
        ScrollingList logList = findList("logList");
        if (logList != null) {
            logList.refreshElementPanes();
        }
    }

    private void sendAction(ActionType type, int arg) {
        GovernorNetwork.sendToServer(new GovernorActionPacket(dimension, colonyId, type, arg));
    }

    private void setManageButtonsEnabled(boolean enabled) {
        setButtonEnabled("modeOff", enabled);
        setButtonEnabled("modeAdvise", enabled);
        setButtonEnabled("modeAuto", enabled);
        setButtonEnabled("approveAll", enabled && !proposals.isEmpty());
        setButtonEnabled("runCycle", enabled);
        setButtonEnabled("hireGov", enabled);
        setButtonEnabled("fireGov", enabled);
    }

    private void updateModeButton(String id, boolean active) {
        if (findPaneByID(id) instanceof ButtonImage btn) {
            btn.setImage(active ? TEX_BTN_ACTIVE : TEX_BTN_NORMAL, false);
        }
    }

    private void bindButton(String id, String labelKey, Runnable action) {
        if (findPaneByID(id) instanceof ButtonImage btn) {
            btn.setText(Component.translatable(labelKey));
            btn.setHandler(b -> action.run());
        }
    }

    private void setButtonEnabled(String id, boolean enabled) {
        if (findPaneByID(id) instanceof ButtonImage btn) {
            btn.setEnabled(enabled);
        }
    }

    private void setText(String id, Component value) {
        if (findPaneByID(id) instanceof Text text) {
            text.setText(value);
        }
    }

    private ScrollingList findList(String id) {
        return findPaneByID(id) instanceof ScrollingList list ? list : null;
    }
}
