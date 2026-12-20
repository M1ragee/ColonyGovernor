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
import com.mirage.colonygovernor.network.GovernorSettingsPacket;
import com.mirage.colonygovernor.network.GovernorSettingsPacket.SettingAction;
import com.mirage.colonygovernor.network.RequestStatePacket;
import com.mirage.colonygovernor.network.StateResponsePacket;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;

/** Fenetre BlockUI a 5 onglets (style livre/parchemin MineColonies) pilotant tout le Gouverneur. */
public class WindowGovernor extends BOWindow {

    private static final ResourceLocation XML_LOCATION =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "gui/window_governor.xml");
    private static final ResourceLocation TEX_BTN_NORMAL =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_normal.png");
    private static final ResourceLocation TEX_BTN_ACTIVE =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_active.png");
    private static final ResourceLocation TEX_TAB_NORMAL =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/tab_normal.png");
    private static final ResourceLocation TEX_TAB_ACTIVE =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/tab_active.png");

    private static final String[] TAB_IDS = {"tabOverview", "tabPlan", "tabLogistics", "tabCitizens", "tabJournal"};
    private static final String[] VIEW_IDS = {"viewOverview", "viewPlan", "viewLogistics", "viewCitizens", "viewJournal"};

    private final ResourceLocation dimension;
    private final int colonyId;
    private final String initialColonyName;

    private int activeTab = 0;
    private StateResponsePacket currentState;
    private List<StateResponsePacket.PlanGoalView> planGoals = List.of();
    private List<StateResponsePacket.StockView> stocks = List.of();
    private List<StateResponsePacket.BlockerView> blockers = List.of();
    private List<StateResponsePacket.CoachedView> coached = List.of();
    private List<StateResponsePacket.InboxView> inbox = List.of();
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
        selectTab(0);
        renderLoading();
        GovernorNetwork.sendToServer(new RequestStatePacket(dimension, colonyId));
    }

    @Override
    public void onClosed() {
        ClientGovernorBridge.clearActiveWindow(this);
        super.onClosed();
    }

    private void setupControls() {
        bindButton("tabOverview", "com.colonygovernor.gui.tab.overview", () -> selectTab(0));
        bindButton("tabPlan", "com.colonygovernor.gui.tab.plan", () -> selectTab(1));
        bindButton("tabLogistics", "com.colonygovernor.gui.tab.logistics", () -> selectTab(2));
        bindButton("tabCitizens", "com.colonygovernor.gui.tab.citizens", () -> selectTab(3));
        bindButton("tabJournal", "com.colonygovernor.gui.tab.journal", () -> selectTab(4));

        bindButton("modeOff", "com.colonygovernor.gui.mode_off",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.OFF.ordinal()));
        bindButton("modeAdvise", "com.colonygovernor.gui.mode_advise",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.ADVISE.ordinal()));
        bindButton("modeAuto", "com.colonygovernor.gui.mode_auto",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.AUTO.ordinal()));
        bindButton("notifyModeBtn", "com.colonygovernor.gui.notify_mode.once",
                () -> sendSetting(SettingAction.CYCLE_NOTIFY_MODE));

        bindButton("approveAll", "com.colonygovernor.gui.approve_all",
                () -> sendAction(ActionType.APPROVE, -1));
        bindButton("coachingToggle", "com.colonygovernor.gui.coaching_btn_on",
                () -> sendSetting(SettingAction.TOGGLE_COACHING));
        bindButton("markReadBtn", "com.colonygovernor.gui.mark_read",
                () -> sendSetting(SettingAction.MARK_INBOX_READ));
        bindButton("clearInboxBtn", "com.colonygovernor.gui.clear_inbox",
                () -> sendSetting(SettingAction.CLEAR_INBOX));

        bindButton("runCycle", "com.colonygovernor.gui.run_cycle",
                () -> sendAction(ActionType.RUN_CYCLE, 0));
        bindButton("hireGov", "com.colonygovernor.gui.hire",
                () -> sendAction(ActionType.HIRE, 0));
        bindButton("fireGov", "com.colonygovernor.gui.fire",
                () -> sendAction(ActionType.FIRE, 0));
        bindButton("refresh", "com.colonygovernor.gui.refresh",
                () -> GovernorNetwork.sendToServer(new RequestStatePacket(dimension, colonyId)));
        bindButton("closeWin", "com.colonygovernor.gui.close", this::close);

        setupList("planGoalsList", "com.colonygovernor.gui.no_plan_goals", () -> planGoals.size(), this::updatePlanGoalRow);
        setupList("proposalsList", "com.colonygovernor.gui.no_proposals", () -> proposals.size(), this::updateProposalRow);
        setupList("stocksList", "com.colonygovernor.gui.no_blockers", () -> stocks.size(), this::updateStockRow);
        setupList("blockersList", "com.colonygovernor.gui.no_blockers", () -> blockers.size(), this::updateBlockerRow);
        setupList("coachedList", "com.colonygovernor.gui.no_coached", () -> coached.size(), this::updateCoachedRow);
        setupList("inboxList", "com.colonygovernor.gui.no_inbox", () -> inbox.size(), this::updateInboxRow);
        setupList("logList", "com.colonygovernor.gui.no_log", () -> logs.size(), this::updateLogRow);
    }

    private void selectTab(int index) {
        this.activeTab = index;
        for (int i = 0; i < TAB_IDS.length; i++) {
            boolean active = (i == index);
            if (findPaneByID(TAB_IDS[i]) instanceof ButtonImage btn) {
                btn.setImage(active ? TEX_TAB_ACTIVE : TEX_TAB_NORMAL, false);
            }
            Pane view = findPaneByID(VIEW_IDS[i]);
            if (view != null) {
                view.setVisible(active);
            }
        }
        refreshLists();
    }

    private void renderLoading() {
        setText("title", Component.translatable("com.colonygovernor.gui.title", initialColonyName));
        setText("governorLabel", Component.translatable("com.colonygovernor.gui.loading"));
        setText("statsLine", Component.empty());
        setText("summaryLine1", Component.empty());
        setText("summaryLine2", Component.empty());
        setText("planLine", Component.empty());
        setText("blockerLine", Component.empty());
        setText("feedbackLabel", Component.empty());
        setText("planGoalsHeader", Component.translatable("com.colonygovernor.gui.plan_goals_header", "-"));
        setText("proposalsHeader", Component.translatable("com.colonygovernor.gui.proposals_header", 0));
        setText("stocksHeader", Component.translatable("com.colonygovernor.gui.stocks_header", 0, 0));
        setText("blockersListHeader", Component.translatable("com.colonygovernor.gui.blockers_list_header", 0));
        setText("housingLine", Component.empty());
        setText("coachedHeader", Component.translatable("com.colonygovernor.gui.coached_header", 0));
        setText("inboxHeader", Component.translatable("com.colonygovernor.gui.inbox_header", 0));
        setText("logHeader", Component.translatable("com.colonygovernor.gui.log_header"));
    }

    public void applyState(StateResponsePacket state) {
        this.currentState = state;
        this.planGoals = state.planGoals();
        this.stocks = state.stocks();
        this.blockers = state.blockers();
        this.coached = state.coachedWorkers();
        this.inbox = state.inboxMessages();
        this.proposals = state.proposals();
        this.logs = state.logs();

        if (!state.found()) {
            setText("title", Component.translatable("com.colonygovernor.gui.title", initialColonyName));
            setText("governorLabel", Component.translatable("com.colonygovernor.gui.colony_not_found"));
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

        if (findPaneByID("notifyModeBtn") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.notify_mode_btn",
                    Component.translatable(state.chatNotifyMode().translationKey())));
        }
        if (findPaneByID("coachingToggle") instanceof ButtonImage btn) {
            btn.setText(Component.translatable(state.coachingEnabled()
                    ? "com.colonygovernor.gui.coaching_btn_on"
                    : "com.colonygovernor.gui.coaching_btn_off"));
            btn.setImage(state.coachingEnabled() ? TEX_BTN_ACTIVE : TEX_BTN_NORMAL, false);
        }

        setText("statsLine", Component.translatable(
                "com.colonygovernor.gui.stats_line",
                state.governorInt(), state.governorKno(), state.actionBudget()
        ));
        setText("summaryLine1", Component.translatable(
                "com.colonygovernor.gui.summary_1",
                state.citizens(), state.maxCitizens(), state.unemployed(), state.vacantSlots(),
                String.format(Locale.ROOT, "%.1f", state.happiness())
        ));
        Component nativeState = Component.translatable(
                state.nativeAutoHiring() ? "com.colonygovernor.gui.state_on" : "com.colonygovernor.gui.state_off");
        setText("summaryLine2", Component.translatable(
                "com.colonygovernor.gui.summary_2", nativeState, state.nativeAutoModules()));

        if (state.planTotalStages() > 0 && state.planCompletedStages() >= state.planTotalStages()) {
            setText("planLine", Component.translatable(
                    "com.colonygovernor.gui.plan_complete", state.planCompletedStages(), state.planTotalStages()));
        } else if (state.planTotalStages() > 0) {
            setText("planLine", Component.translatable(
                    "com.colonygovernor.gui.plan_line",
                    state.planCompletedStages(), state.planTotalStages(),
                    state.planStageName(), state.planNextGoal()));
        } else {
            setText("planLine", Component.empty());
        }

        if (state.blockedRequestsCount() > 0) {
            setText("blockerLine", Component.translatable(
                    "com.colonygovernor.gui.blockers_some",
                    state.blockedRequestsCount(), state.firstBlockerBuilding(), state.firstBlockerItem()));
        } else {
            setText("blockerLine", Component.translatable(
                    "com.colonygovernor.gui.blockers_none", state.warehouseCount(), state.warehouseItems()));
        }

        setText("feedbackLabel", state.canManage()
                ? state.feedback()
                : Component.translatable("com.colonygovernor.gui.no_permission"));

        setText("planGoalsHeader", Component.translatable(
                "com.colonygovernor.gui.plan_goals_header",
                state.planStageName().isBlank() ? "-" : state.planStageName()));
        setText("proposalsHeader", Component.translatable("com.colonygovernor.gui.proposals_header", proposals.size()));
        setText("stocksHeader", Component.translatable(
                "com.colonygovernor.gui.stocks_header", state.warehouseCount(), state.warehouseItems()));
        setText("blockersListHeader", Component.translatable(
                "com.colonygovernor.gui.blockers_list_header", state.blockedRequestsCount()));
        setText("housingLine", Component.translatable(
                "com.colonygovernor.gui.housing_line",
                state.usedBeds(), state.totalBeds(),
                String.format(Locale.ROOT, "%.1f", state.avgHomeDistance()),
                state.rehomeOpportunities()));
        setText("coachedHeader", Component.translatable("com.colonygovernor.gui.coached_header", coached.size()));
        setText("inboxHeader", Component.translatable("com.colonygovernor.gui.inbox_header", state.unreadMessages()));
        setText("logHeader", Component.translatable("com.colonygovernor.gui.log_header"));

        setManageButtonsEnabled(state.canManage());
        refreshLists();
    }

    private void updatePlanGoalRow(int index, Pane rowPane) {
        if (index < 0 || index >= planGoals.size() || !(rowPane instanceof View row)) return;
        var g = planGoals.get(index);
        if (row.findPaneByID("planGoalText") instanceof Text text) {
            Component status = Component.translatable(g.statusKey(), g.minLevel());
            text.setText(Component.translatable("com.colonygovernor.gui.plan_goal_row", g.label(), g.minLevel(), status));
        }
    }

    private void updateStockRow(int index, Pane rowPane) {
        if (index < 0 || index >= stocks.size() || !(rowPane instanceof View row)) return;
        var s = stocks.get(index);
        if (row.findPaneByID("stockText") instanceof Text text) {
            String rate = String.format(Locale.ROOT, "%+.1f/m", s.ratePerMin());
            text.setText(Component.translatable("com.colonygovernor.gui.stock_row", s.category(), s.count(), rate));
        }
    }

    private void updateBlockerRow(int index, Pane rowPane) {
        if (index < 0 || index >= blockers.size() || !(rowPane instanceof View row)) return;
        var b = blockers.get(index);
        if (row.findPaneByID("blockerText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.blocker_row", b.buildingName(), b.itemDescription()));
        }
    }

    private void updateCoachedRow(int index, Pane rowPane) {
        if (index < 0 || index >= coached.size() || !(rowPane instanceof View row)) return;
        var c = coached.get(index);
        if (row.findPaneByID("coachedText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.coached_row",
                    c.citizenName(), c.buildingName(), c.skillsLabel(), c.bonusLabel()));
        }
    }

    private void updateInboxRow(int index, Pane rowPane) {
        if (index < 0 || index >= inbox.size() || !(rowPane instanceof View row)) return;
        var m = inbox.get(index);
        if (row.findPaneByID("inboxText") instanceof Text text) {
            String key = m.unread() ? "com.colonygovernor.gui.inbox_row_unread" : "com.colonygovernor.gui.inbox_row_read";
            text.setText(Component.translatable(key, m.ageSeconds(), m.text()));
        }
    }

    private void updateProposalRow(int index, Pane rowPane) {
        if (index < 0 || index >= proposals.size() || !(rowPane instanceof View row)) return;
        StateResponsePacket.ProposalView proposal = proposals.get(index);
        boolean canManage = currentState != null && currentState.canManage();

        if (row.findPaneByID("proposalTitle") instanceof Text titleText) {
            titleText.setText(Component.translatable("com.colonygovernor.gui.proposal_title_row", proposal.id(), proposal.title()));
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
        if (index < 0 || index >= logs.size() || !(rowPane instanceof View row)) return;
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
        for (String id : new String[]{"planGoalsList", "proposalsList", "stocksList", "blockersList", "coachedList", "inboxList", "logList"}) {
            ScrollingList list = findList(id);
            if (list != null) {
                list.refreshElementPanes();
            }
        }
    }

    private void sendAction(ActionType type, int arg) {
        GovernorNetwork.sendToServer(new GovernorActionPacket(dimension, colonyId, type, arg));
    }

    private void sendSetting(SettingAction action) {
        GovernorNetwork.sendToServer(new GovernorSettingsPacket(dimension, colonyId, action));
    }

    private void setManageButtonsEnabled(boolean enabled) {
        setButtonEnabled("modeOff", enabled);
        setButtonEnabled("modeAdvise", enabled);
        setButtonEnabled("modeAuto", enabled);
        setButtonEnabled("notifyModeBtn", enabled);
        setButtonEnabled("approveAll", enabled && !proposals.isEmpty());
        setButtonEnabled("coachingToggle", enabled);
        setButtonEnabled("markReadBtn", enabled);
        setButtonEnabled("clearInboxBtn", enabled);
        setButtonEnabled("runCycle", enabled);
        setButtonEnabled("hireGov", enabled);
        setButtonEnabled("fireGov", enabled);
    }

    private void updateModeButton(String id, boolean active) {
        if (findPaneByID(id) instanceof ButtonImage btn) {
            btn.setImage(active ? TEX_BTN_ACTIVE : TEX_BTN_NORMAL, false);
        }
    }

    private void setupList(String id, String emptyKey, java.util.function.IntSupplier sizeSupplier,
                           java.util.function.BiConsumer<Integer, Pane> rowUpdater) {
        ScrollingList list = findList(id);
        if (list != null) {
            list.setEmptyText(Component.translatable(emptyKey));
            list.setDataProvider(sizeSupplier::getAsInt, rowUpdater::accept);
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
