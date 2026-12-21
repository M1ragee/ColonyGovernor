package com.mirage.colonygovernor.client;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.ButtonImage;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.BOWindow;
import com.ldtteam.blockui.views.ScrollingList;
import com.ldtteam.blockui.views.View;
import com.mirage.colonygovernor.ColonyGovernorMod;
import com.mirage.colonygovernor.core.AutonomyLevel;
import com.mirage.colonygovernor.core.GovernorDoctrine;
import com.mirage.colonygovernor.network.DeliverQuestPacket;
import com.mirage.colonygovernor.network.GovernorActionPacket;
import com.mirage.colonygovernor.network.GovernorActionPacket.ActionType;
import com.mirage.colonygovernor.network.GovernorDoctrinePacket;
import com.mirage.colonygovernor.network.GovernorNetwork;
import com.mirage.colonygovernor.network.GovernorSettingsPacket;
import com.mirage.colonygovernor.network.GovernorSettingsPacket.SettingAction;
import com.mirage.colonygovernor.network.GovernorV1SettingsPacket;
import com.mirage.colonygovernor.network.GovernorV1SettingsPacket.V1Action;
import com.mirage.colonygovernor.network.LocateTargetPacket;
import com.mirage.colonygovernor.network.LocateTargetPacket.LocateKind;
import com.mirage.colonygovernor.network.RequestStatePacket;
import com.mirage.colonygovernor.network.StateResponsePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;

/** Fenetre BlockUI v1.1 (6 onglets dont Guide ?, Doctrines/Presets + Custom, Nomination citoyen, Quartiers). */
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

    private static final String[] TAB_IDS = {"tabOverview", "tabPlan", "tabLogistics", "tabCitizens", "tabJournal", "tabGuide"};
    private static final String[] VIEW_IDS = {"viewOverview", "viewPlan", "viewLogistics", "viewCitizens", "viewJournal", "viewGuide"};
    private static final String[] PILLAR_BTN_IDS = {"pillarRes", "pillarLog", "pillarPop", "pillarDef", "pillarSci"};
    private static final String[] OVERVIEW_INFO_IDS = {
            "statsLine", "toolsLine", "summaryLine1", "summaryLine2", "vitalsLine",
            "complaintsLine", "boostLine", "diagSummaryLine", "planLine", "blockerLine", "feedbackLabel"
    };
    private static final String[] GUIDE_KEYS = {
            "modes", "doctrines", "starter", "districts", "tools", "coaching", "automation", "recipes"
    };

    private final ResourceLocation dimension;
    private final int colonyId;
    private final String initialColonyName;

    private StateResponsePacket currentState;
    private boolean nominationOpen = false;
    private List<StateResponsePacket.PlanGoalView> planGoals = List.of();
    private List<StateResponsePacket.StockView> stocks = List.of();
    private List<StateResponsePacket.BlockerView> blockers = List.of();
    private List<StateResponsePacket.QuestView> quests = List.of();
    private List<StateResponsePacket.CoachedView> coached = List.of();
    private List<StateResponsePacket.CitizenMsgView> citizenMessages = List.of();
    private List<StateResponsePacket.InboxView> inbox = List.of();
    private List<StateResponsePacket.ProposalView> proposals = List.of();
    private List<StateResponsePacket.LogEntryView> logs = List.of();
    private List<StateResponsePacket.CandidateView> candidates = List.of();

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
        setNominationVisible(false);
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
        bindButton("tabGuide", "com.colonygovernor.gui.tab.guide", () -> selectTab(5));

        bindButton("modeOff", "com.colonygovernor.gui.mode_off",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.OFF.ordinal()));
        bindButton("modeAdvise", "com.colonygovernor.gui.mode_advise",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.ADVISE.ordinal()));
        bindButton("modeAuto", "com.colonygovernor.gui.mode_auto",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.AUTO.ordinal()));
        bindButton("notifyModeBtn", "com.colonygovernor.gui.notify_mode.once",
                () -> sendSetting(SettingAction.CYCLE_NOTIFY_MODE));

        bindButton("doctrineBtn", "com.colonygovernor.doctrine.builder",
                () -> sendDoctrine(GovernorDoctrinePacket.Action.CYCLE_PRESET, 0));
        for (int i = 0; i < PILLAR_BTN_IDS.length; i++) {
            final int idx = i;
            bindButton(PILLAR_BTN_IDS[i], "com.colonygovernor.pillar.short." + i,
                    () -> sendDoctrine(GovernorDoctrinePacket.Action.CYCLE_WEIGHT, idx));
        }

        bindButton("autoPlaceToggle", "com.colonygovernor.gui.auto_place_short_off",
                () -> sendSetting(SettingAction.TOGGLE_AUTO_PLACE));
        bindButton("autoClaimToggle", "com.colonygovernor.gui.auto_claim_off",
                () -> sendV1Setting(V1Action.TOGGLE_AUTO_CLAIM));
        bindButton("autoPathsToggle", "com.colonygovernor.gui.auto_paths_off",
                () -> sendV1Setting(V1Action.TOGGLE_AUTO_PATHS));
        bindButton("buildPathsNow", "com.colonygovernor.gui.build_paths_now",
                () -> sendV1Setting(V1Action.BUILD_PATHS_NOW));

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
        bindButton("hireGov", "com.colonygovernor.gui.nominate_open",
                () -> setNominationVisible(!nominationOpen));
        bindButton("closeNomination", "com.colonygovernor.gui.back",
                () -> setNominationVisible(false));
        bindButton("fireGov", "com.colonygovernor.gui.fire",
                () -> sendAction(ActionType.FIRE, 0));
        bindButton("refresh", "com.colonygovernor.gui.refresh",
                () -> GovernorNetwork.sendToServer(new RequestStatePacket(dimension, colonyId)));
        bindButton("closeWin", "com.colonygovernor.gui.close", this::close);

        setupList("candidatesList", "com.colonygovernor.gui.no_candidates", () -> candidates.size(), this::updateCandidateRow);
        setupList("planGoalsList", "com.colonygovernor.gui.no_plan_goals", () -> planGoals.size(), this::updatePlanGoalRow);
        setupList("proposalsList", "com.colonygovernor.gui.no_proposals", () -> proposals.size(), this::updateProposalRow);
        setupList("stocksList", "com.colonygovernor.gui.no_blockers", () -> stocks.size(), this::updateStockRow);
        setupList("questsList", "com.colonygovernor.gui.no_quests", () -> quests.size(), this::updateQuestRow);
        setupList("blockersList", "com.colonygovernor.gui.no_blockers", () -> blockers.size(), this::updateBlockerRow);
        setupList("coachedList", "com.colonygovernor.gui.no_coached", () -> coached.size(), this::updateCoachedRow);
        setupList("messagesList", "com.colonygovernor.gui.no_messages", () -> citizenMessages.size(), this::updateMessageRow);
        setupList("inboxList", "com.colonygovernor.gui.no_inbox", () -> inbox.size(), this::updateInboxRow);
        setupList("logList", "com.colonygovernor.gui.no_log", () -> logs.size(), this::updateLogRow);
        setupList("guideList", "com.colonygovernor.gui.guide.header", () -> GUIDE_KEYS.length, this::updateGuideRow);
    }

    private void setNominationVisible(boolean visible) {
        this.nominationOpen = visible;
        Pane nomView = findPaneByID("viewNomination");
        if (nomView != null) {
            nomView.setVisible(visible);
        }
        for (String id : OVERVIEW_INFO_IDS) {
            Pane p = findPaneByID(id);
            if (p != null) {
                p.setVisible(!visible);
            }
        }
        refreshLists();
    }

    private void selectTab(int index) {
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
        if (index == 0) {
            setNominationVisible(nominationOpen);
        }
        refreshLists();
    }

    private void renderLoading() {
        setText("title", Component.translatable("com.colonygovernor.gui.title", initialColonyName));
        setText("governorLabel", Component.translatable("com.colonygovernor.gui.loading"));
        setText("doctrineDesc", Component.empty());
        setText("nominationHeader", Component.translatable("com.colonygovernor.gui.nomination_header"));
        setText("guideHeader", Component.translatable("com.colonygovernor.gui.guide.header"));
        for (String id : OVERVIEW_INFO_IDS) {
            setText(id, Component.empty());
        }
        setText("builderDiagLine", Component.empty());
        setText("courierDiagLine", Component.empty());
        setText("coachingBonusSummary", Component.empty());
        setText("planGoalsHeader", Component.translatable("com.colonygovernor.gui.plan_goals_header", "-"));
        setText("proposalsHeader", Component.translatable("com.colonygovernor.gui.proposals_header", 0));
        setText("stocksHeader", Component.translatable("com.colonygovernor.gui.stocks_header", 0, 0));
        setText("questsHeader", Component.translatable("com.colonygovernor.gui.quests_header", 0));
        setText("blockersListHeader", Component.translatable("com.colonygovernor.gui.blockers_list_header", 0));
        setText("housingLine", Component.empty());
        setText("coachedHeader", Component.translatable("com.colonygovernor.gui.coached_header", 0));
        setText("messagesHeader", Component.translatable("com.colonygovernor.gui.messages_header", 0));
        setText("inboxHeader", Component.translatable("com.colonygovernor.gui.inbox_header", 0));
        setText("logHeader", Component.translatable("com.colonygovernor.gui.log_header"));
    }

    public void applyState(StateResponsePacket state) {
        this.currentState = state;
        this.planGoals = state.planGoals();
        this.stocks = state.stocks();
        this.blockers = state.blockers();
        this.quests = state.quests();
        this.coached = state.coachedWorkers();
        this.citizenMessages = state.citizenMessages();
        this.inbox = state.inboxMessages();
        this.proposals = state.proposals();
        this.logs = state.logs();
        this.candidates = state.governorCandidates();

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

        // Doctrine & 5 pillar weight buttons
        GovernorDoctrine.Preset preset = GovernorDoctrine.Preset.fromId(state.doctrineId());
        if (findPaneByID("doctrineBtn") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.doctrine_btn",
                    Component.translatable(preset.titleKey())));
        }
        setText("doctrineDesc", Component.translatable(preset.descKey()));

        int[] weights = (state.customWeights() != null && state.customWeights().length == 5)
                ? state.customWeights() : new int[]{4, 4, 4, 3, 3};
        GovernorDoctrine.Pillar[] pillars = GovernorDoctrine.Pillar.values();
        for (int i = 0; i < PILLAR_BTN_IDS.length; i++) {
            int val = preset == GovernorDoctrine.Preset.CUSTOM ? weights[i] : preset.defaultWeight(pillars[i]);
            if (findPaneByID(PILLAR_BTN_IDS[i]) instanceof ButtonImage btn) {
                btn.setText(Component.translatable("com.colonygovernor.pillar.btn." + i, val));
                btn.setImage(preset == GovernorDoctrine.Preset.CUSTOM ? TEX_BTN_ACTIVE : TEX_BTN_NORMAL, false);
            }
        }

        if (findPaneByID("notifyModeBtn") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.notify_mode_btn",
                    Component.translatable(state.chatNotifyMode().translationKey())));
        }
        updateToggleBtn("autoPlaceToggle", state.autoPlaceEnabled(),
                "com.colonygovernor.gui.auto_place_short_on", "com.colonygovernor.gui.auto_place_short_off");
        updateToggleBtn("autoClaimToggle", state.autoClaimEnabled(),
                "com.colonygovernor.gui.auto_claim_on", "com.colonygovernor.gui.auto_claim_off");
        updateToggleBtn("autoPathsToggle", state.autoPathsEnabled(),
                "com.colonygovernor.gui.auto_paths_on", "com.colonygovernor.gui.auto_paths_off");
        updateToggleBtn("coachingToggle", state.coachingEnabled(),
                "com.colonygovernor.gui.coaching_btn_on", "com.colonygovernor.gui.coaching_btn_off");

        setText("statsLine", Component.translatable(
                "com.colonygovernor.gui.stats_line_v1",
                state.governorInt(), state.governorKno(), state.actionBudget(),
                state.coachingStatBonus(), state.maxCoachingBonus()
        ));
        setText("toolsLine", Component.translatable(
                "com.colonygovernor.gui.tools_line",
                toolBadge(state.hasClipboard()),
                toolBadge(state.hasResourceScroll()),
                toolBadge(state.hasBuildTool())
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

        Component vitalsStatus = Component.translatable(state.vitalsStatusKey());
        setText("vitalsLine", Component.translatable(
                "com.colonygovernor.gui.vitals_line",
                state.injuredCitizens(), state.guardCount(), state.recommendedGuards(), state.foodStock(), vitalsStatus
        ));
        setText("complaintsLine", Component.translatable(
                "com.colonygovernor.gui.complaints_line",
                state.securityComplaints(), state.unprotectedBuildings(),
                state.housingComplaints(), state.healthComplaints(), state.foodComplaints()
        ));
        if (state.boostedWorkersCount() > 0 && !state.boostReasonKey().isBlank()) {
            setText("boostLine", Component.translatable(
                    "com.colonygovernor.gui.boost_active",
                    state.boostedWorkersCount(), state.boostAmplifier() + 1,
                    Component.translatable(state.boostReasonKey())
            ));
        } else {
            setText("boostLine", Component.translatable("com.colonygovernor.gui.boost_idle", state.citizenMessages().size()));
        }

        Component courierStatus = Component.translatable(state.courierStatusKey());
        Component builderStatus = Component.translatable(state.builderStatusKey(), state.builderReqLevel());
        setText("diagSummaryLine", Component.translatable(
                "com.colonygovernor.gui.diag_summary", courierStatus, builderStatus));
        setText("courierDiagLine", Component.translatable(
                "com.colonygovernor.gui.diag_courier_line", state.courierStaffed(), state.courierBuilt(), courierStatus));
        setText("builderDiagLine", Component.translatable(
                "com.colonygovernor.gui.diag_builder_line",
                state.builderStaffed(), state.builderBuilt(), state.builderFree(), state.builderMaxLevel(), builderStatus));

        if (state.coachingEnabled()) {
            setText("coachingBonusSummary", Component.translatable(
                    "com.colonygovernor.gui.coaching_summary_v1",
                    state.coachingStatBonus(), state.maxCoachingBonus(),
                    String.format(Locale.ROOT, "%.1f", state.coachingXpPerCycle())));
        } else {
            setText("coachingBonusSummary", Component.translatable("com.colonygovernor.gui.coaching_summary_off"));
        }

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
        setText("questsHeader", Component.translatable("com.colonygovernor.gui.quests_header", quests.size()));
        setText("blockersListHeader", Component.translatable(
                "com.colonygovernor.gui.blockers_list_header", state.blockedRequestsCount()));
        setText("housingLine", Component.translatable(
                "com.colonygovernor.gui.housing_line",
                state.usedBeds(), state.totalBeds(),
                String.format(Locale.ROOT, "%.1f", state.avgHomeDistance()),
                state.rehomeOpportunities()));
        setText("coachedHeader", Component.translatable("com.colonygovernor.gui.coached_header", coached.size()));
        setText("messagesHeader", Component.translatable("com.colonygovernor.gui.messages_header", citizenMessages.size()));
        setText("inboxHeader", Component.translatable("com.colonygovernor.gui.inbox_header", state.unreadMessages()));
        setText("logHeader", Component.translatable("com.colonygovernor.gui.log_header"));
        setText("guideHeader", Component.translatable("com.colonygovernor.gui.guide.header"));

        setManageButtonsEnabled(state.canManage());
        refreshLists();
    }

    private void updateCandidateRow(int index, Pane rowPane) {
        if (index < 0 || index >= candidates.size() || !(rowPane instanceof View row)) return;
        var c = candidates.get(index);
        boolean canManage = currentState != null && currentState.canManage();
        if (row.findPaneByID("candidateText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.candidate_row",
                    c.name(), c.intel(), c.kno(), c.currentJob()));
        }
        if (row.findPaneByID("candidateAppoint") instanceof ButtonImage btn) {
            btn.setText(Component.translatable(c.isCurrentGovernor()
                    ? "com.colonygovernor.gui.candidate_active"
                    : "com.colonygovernor.gui.candidate_appoint"));
            btn.setEnabled(canManage && !c.isCurrentGovernor());
            btn.setHandler(clicked -> {
                sendDoctrine(GovernorDoctrinePacket.Action.HIRE_CITIZEN, c.citizenId());
                setNominationVisible(false);
            });
        }
    }

    private void updateGuideRow(int index, Pane rowPane) {
        if (index < 0 || index >= GUIDE_KEYS.length || !(rowPane instanceof View row)) return;
        String key = GUIDE_KEYS[index];
        if (row.findPaneByID("guideTitle") instanceof Text t) {
            t.setText(Component.translatable("com.colonygovernor.gui.guide." + key + ".title"));
        }
        if (row.findPaneByID("guideBody") instanceof Text b) {
            b.setText(Component.translatable("com.colonygovernor.gui.guide." + key + ".body"));
        }
    }

    private void updateToggleBtn(String id, boolean on, String keyOn, String keyOff) {
        if (findPaneByID(id) instanceof ButtonImage btn) {
            btn.setText(Component.translatable(on ? keyOn : keyOff));
            btn.setImage(on ? TEX_BTN_ACTIVE : TEX_BTN_NORMAL, false);
        }
    }

    private static Component toolBadge(boolean present) {
        return Component.translatable(present ? "com.colonygovernor.gui.tool_yes" : "com.colonygovernor.gui.tool_no");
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
            if (s.label().startsWith("[Scroll] ")) {
                text.setText(Component.translatable("com.colonygovernor.gui.scroll_row",
                        s.label().substring(9), Math.abs(s.count()), (int) s.ratePerMin()));
            } else {
                String rate = String.format(Locale.ROOT, "%+.1f/m", s.ratePerMin());
                String key = s.isItemRow() ? "com.colonygovernor.gui.stock_item_row" : "com.colonygovernor.gui.stock_row";
                text.setText(Component.translatable(key, s.label(), s.count(), rate));
            }
        }
    }

    private void updateQuestRow(int index, Pane rowPane) {
        if (index < 0 || index >= quests.size() || !(rowPane instanceof View row)) return;
        var q = quests.get(index);
        boolean canManage = currentState != null && currentState.canManage();
        if (row.findPaneByID("questText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.quest_row", q.amount(), q.itemName(), q.reason()));
        }
        if (row.findPaneByID("questDeliver") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.deliver_btn"));
            btn.setEnabled(canManage);
            btn.setHandler(clicked -> GovernorNetwork.sendToServer(new DeliverQuestPacket(dimension, colonyId, q.id())));
        }
    }

    private void updateBlockerRow(int index, Pane rowPane) {
        if (index < 0 || index >= blockers.size() || !(rowPane instanceof View row)) return;
        var b = blockers.get(index);
        if (row.findPaneByID("blockerText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.blocker_row", b.buildingName(), b.itemDescription()));
        }
        if (row.findPaneByID("blockerLocate") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.locate_btn"));
            btn.setHandler(clicked -> GovernorNetwork.sendToServer(new LocateTargetPacket(
                    dimension, colonyId, LocateKind.BUILDING, -1, b.buildingPos(), b.buildingName().getString()
            )));
        }
    }

    private void updateCoachedRow(int index, Pane rowPane) {
        if (index < 0 || index >= coached.size() || !(rowPane instanceof View row)) return;
        var c = coached.get(index);
        if (row.findPaneByID("coachedText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.coached_row",
                    c.citizenName(), c.buildingName(), c.statBonus(), c.skillsLabel()));
        }
        if (row.findPaneByID("coachedLocate") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.locate_btn"));
            btn.setHandler(clicked -> GovernorNetwork.sendToServer(new LocateTargetPacket(
                    dimension, colonyId, LocateKind.CITIZEN, c.citizenId(), c.buildingPos(), c.citizenName()
            )));
        }
    }

    private void updateMessageRow(int index, Pane rowPane) {
        if (index < 0 || index >= citizenMessages.size() || !(rowPane instanceof View row)) return;
        var m = citizenMessages.get(index);
        if (row.findPaneByID("messageText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.message_row", m.kindName(), m.who(), m.text()));
        }
        if (row.findPaneByID("messageLocate") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.locate_btn"));
            boolean hasPos = m.buildingPos() != null && !BlockPos.ZERO.equals(m.buildingPos());
            btn.setEnabled(hasPos);
            btn.setHandler(clicked -> {
                if (hasPos) {
                    GovernorNetwork.sendToServer(new LocateTargetPacket(
                            dimension, colonyId, LocateKind.BUILDING, -1, m.buildingPos(), m.who()
                    ));
                }
            });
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
        for (String id : new String[]{
                "candidatesList", "planGoalsList", "proposalsList", "stocksList", "questsList",
                "blockersList", "coachedList", "messagesList", "inboxList", "logList", "guideList"
        }) {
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

    private void sendV1Setting(V1Action action) {
        GovernorNetwork.sendToServer(new GovernorV1SettingsPacket(dimension, colonyId, action));
    }

    private void sendDoctrine(GovernorDoctrinePacket.Action action, int arg) {
        GovernorNetwork.sendToServer(new GovernorDoctrinePacket(dimension, colonyId, action, arg));
    }

    private void setManageButtonsEnabled(boolean enabled) {
        setButtonEnabled("modeOff", enabled);
        setButtonEnabled("modeAdvise", enabled);
        setButtonEnabled("modeAuto", enabled);
        setButtonEnabled("notifyModeBtn", enabled);
        setButtonEnabled("doctrineBtn", enabled);
        for (String id : PILLAR_BTN_IDS) {
            setButtonEnabled(id, enabled);
        }
        setButtonEnabled("autoPlaceToggle", enabled);
        setButtonEnabled("autoClaimToggle", enabled);
        setButtonEnabled("autoPathsToggle", enabled);
        setButtonEnabled("buildPathsNow", enabled);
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
