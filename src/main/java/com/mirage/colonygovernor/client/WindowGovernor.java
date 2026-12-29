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

/** Fenetre BlockUI v1.2 (Registre MineColonies 420x248, 7 onglets, onglet Gouverneur dedie & Guide chapitre). */
public class WindowGovernor extends BOWindow {

    private static final ResourceLocation XML_LOCATION =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "gui/window_governor.xml");
    private static final ResourceLocation TEX_BTN_NORMAL =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_normal.png");
    private static final ResourceLocation TEX_BTN_ACTIVE =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_active.png");
    private static final ResourceLocation TEX_BTN_GREEN =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/btn_green.png");
    private static final ResourceLocation TEX_TAB_NORMAL =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/tab_normal.png");
    private static final ResourceLocation TEX_TAB_ACTIVE =
            ResourceLocation.fromNamespaceAndPath(ColonyGovernorMod.MODID, "textures/gui/tab_active.png");

    private static final String[] TAB_IDS = {
            "tabOverview", "tabGovernor", "tabPlan", "tabLogistics", "tabCitizens", "tabJournal", "tabGuide"
    };
    private static final String[] VIEW_IDS = {
            "viewOverview", "viewGovernor", "viewPlan", "viewLogistics", "viewCitizens", "viewJournal", "viewGuide"
    };
    private static final String[] PRESET_BTN_IDS = {"preset0", "preset1", "preset2", "preset3", "preset4", "preset5"};
    private static final String[] PILLAR_BTN_IDS = {"pillarRes", "pillarLog", "pillarPop", "pillarDef", "pillarSci"};
    private static final String[] GUIDE_CHAP_BTN_IDS = {
            "guideChap0", "guideChap1", "guideChap2", "guideChap3", "guideChap4", "guideChap5", "guideChap6"
    };
    private static final int[] GUIDE_CHAPTER_LINE_COUNTS = {12, 12, 12, 12, 12, 12, 12};

    private final ResourceLocation dimension;
    private final int colonyId;
    private final String initialColonyName;

    private StateResponsePacket currentState;
    private int selectedGuideChapter = 0;

    private List<StateResponsePacket.PlanGoalView> planGoals = List.of();
    private List<StateResponsePacket.StockView> stocks = List.of();
    private List<StateResponsePacket.BlockerView> blockers = List.of();
    private List<StateResponsePacket.QuestView> quests = List.of();
    private List<StateResponsePacket.CoachedView> coached = List.of();
    private java.util.Map<Integer, StateResponsePacket.BoostedCitizenView> boostedById = java.util.Map.of();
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
        selectGuideChapter(0);
        renderLoading();
        GovernorNetwork.sendToServer(new RequestStatePacket(dimension, colonyId));
    }

    @Override
    public void onClosed() {
        ClientGovernorBridge.clearActiveWindow(this);
        super.onClosed();
    }

    private void setupControls() {
        bindButton("tabOverview", "com.colonygovernor.gui.tab.v2.overview", () -> selectTab(0));
        bindButton("tabGovernor", "com.colonygovernor.gui.tab.v2.governor", () -> selectTab(1));
        bindButton("tabPlan", "com.colonygovernor.gui.tab.v2.plan", () -> selectTab(2));
        bindButton("tabLogistics", "com.colonygovernor.gui.tab.v2.logistics", () -> selectTab(3));
        bindButton("tabCitizens", "com.colonygovernor.gui.tab.v2.citizens", () -> selectTab(4));
        bindButton("tabJournal", "com.colonygovernor.gui.tab.v2.journal", () -> selectTab(5));
        bindButton("tabGuide", "com.colonygovernor.gui.tab.v2.guide", () -> selectTab(6));

        bindButton("modeOff", "com.colonygovernor.gui.mode_off",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.OFF.ordinal()));
        bindButton("modeAdvise", "com.colonygovernor.gui.mode_advise",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.ADVISE.ordinal()));
        bindButton("modeAuto", "com.colonygovernor.gui.mode_auto",
                () -> sendAction(ActionType.SET_MODE, AutonomyLevel.AUTO.ordinal()));
        bindButton("quickAppointBtn", "com.colonygovernor.gui.v2.cta_choose_gov", () -> selectTab(1));

        GovernorDoctrine.Preset[] presets = GovernorDoctrine.Preset.values();
        for (int i = 0; i < PRESET_BTN_IDS.length && i < presets.length; i++) {
            final int idx = i;
            bindButton(PRESET_BTN_IDS[i], presets[i].titleKey(),
                    () -> sendDoctrine(GovernorDoctrinePacket.Action.SET_PRESET, idx));
        }
        for (int i = 0; i < PILLAR_BTN_IDS.length; i++) {
            final int idx = i;
            bindButton(PILLAR_BTN_IDS[i], "com.colonygovernor.pillar.short." + i,
                    () -> sendDoctrine(GovernorDoctrinePacket.Action.CYCLE_WEIGHT, idx));
        }

        bindButton("fireGov", "com.colonygovernor.gui.fire",
                () -> sendAction(ActionType.FIRE, 0));

        bindButton("autoPlaceToggle", "com.colonygovernor.gui.auto_place_short_off",
                () -> sendSetting(SettingAction.TOGGLE_AUTO_PLACE));
        bindButton("autoClaimToggle", "com.colonygovernor.gui.auto_claim_off",
                () -> sendV1Setting(V1Action.TOGGLE_AUTO_CLAIM));
        bindButton("autoPathsToggle", "com.colonygovernor.gui.auto_paths_off",
                () -> sendV1Setting(V1Action.TOGGLE_AUTO_PATHS));
        bindButton("buildPathsNow", "com.colonygovernor.gui.build_paths_now",
                () -> sendV1Setting(V1Action.BUILD_PATHS_NOW));
        bindButton("previewDistricts", "com.colonygovernor.gui.preview_districts",
                () -> sendV1Setting(V1Action.PREVIEW_DISTRICTS));
        bindButton("cyclePathWidth", "com.colonygovernor.gui.path_width_btn",
                () -> sendV1Setting(V1Action.CYCLE_PATH_WIDTH));
        bindButton("rotateDistricts", "com.colonygovernor.gui.rotate_districts",
                () -> sendV1Setting(V1Action.ROTATE_DISTRICTS));

        bindButton("approveAll", "com.colonygovernor.gui.approve_all",
                () -> sendAction(ActionType.APPROVE, -1));
        bindButton("coachingToggle", "com.colonygovernor.gui.coaching_btn_on",
                () -> sendSetting(SettingAction.TOGGLE_COACHING));
        bindButton("boostToggle", "com.colonygovernor.gui.boost_btn_on",
                () -> sendV1Setting(V1Action.TOGGLE_OVERLOAD_BOOST));
        bindButton("notifyModeBtn", "com.colonygovernor.gui.notify_mode.once",
                () -> sendSetting(SettingAction.CYCLE_NOTIFY_MODE));
        bindButton("markReadBtn", "com.colonygovernor.gui.mark_read",
                () -> sendSetting(SettingAction.MARK_INBOX_READ));
        bindButton("clearInboxBtn", "com.colonygovernor.gui.clear_inbox",
                () -> sendSetting(SettingAction.CLEAR_INBOX));

        for (int i = 0; i < GUIDE_CHAP_BTN_IDS.length; i++) {
            final int ch = i;
            bindButton(GUIDE_CHAP_BTN_IDS[i], "com.colonygovernor.guide.v2.chap." + ch + ".btn",
                    () -> selectGuideChapter(ch));
        }

        bindButton("runCycle", "com.colonygovernor.gui.run_cycle",
                () -> sendAction(ActionType.RUN_CYCLE, 0));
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
        setupList("guideLinesList", "com.colonygovernor.guide.v2.toc",
                () -> GUIDE_CHAPTER_LINE_COUNTS[selectedGuideChapter], this::updateGuideLineRow);
    }

    private void selectTab(int index) {
        for (int i = 0; i < TAB_IDS.length; i++) {
            boolean active = (i == index);
            if (findPaneByID(TAB_IDS[i]) instanceof ButtonImage btn) {
                btn.setImage(active ? TEX_TAB_ACTIVE : TEX_TAB_NORMAL, false);
                btn.setPosition(active ? 0 : 2, 26 + i * 26);
                btn.setSize(active ? 60 : 58, 24);
            }
            Pane view = findPaneByID(VIEW_IDS[i]);
            if (view != null) {
                view.setVisible(active);
            }
        }
        refreshLists();
    }

    private void selectGuideChapter(int chapter) {
        this.selectedGuideChapter = Math.max(0, Math.min(GUIDE_CHAP_BTN_IDS.length - 1, chapter));
        for (int i = 0; i < GUIDE_CHAP_BTN_IDS.length; i++) {
            if (findPaneByID(GUIDE_CHAP_BTN_IDS[i]) instanceof ButtonImage btn) {
                btn.setImage(i == selectedGuideChapter ? TEX_BTN_ACTIVE : TEX_BTN_NORMAL, false);
            }
        }
        setText("guideTocHeader", Component.translatable("com.colonygovernor.guide.v2.toc"));
        setText("guideChapterTitle", Component.translatable("com.colonygovernor.guide.v2.chap." + selectedGuideChapter + ".title"));
        ScrollingList list = findList("guideLinesList");
        if (list != null) {
            list.refreshElementPanes();
        }
    }

    private void renderLoading() {
        setText("title", Component.translatable("com.colonygovernor.gui.title", initialColonyName));
        setText("governorLabel", Component.translatable("com.colonygovernor.gui.loading"));
        setText("modeHeader", Component.translatable("com.colonygovernor.gui.v2.mode_header"));
        setText("cardColonyTitle", Component.translatable("com.colonygovernor.gui.v2.card_colony"));
        setText("cardWorkTitle", Component.translatable("com.colonygovernor.gui.v2.card_work"));
        setText("personalityHeader", Component.translatable("com.colonygovernor.gui.v2.personality_header"));
        setText("customHeader", Component.translatable("com.colonygovernor.gui.v2.custom_header"));
        setText("nominationHeader", Component.translatable("com.colonygovernor.gui.nomination_header"));
        setText("activeGovInfo", Component.translatable("com.colonygovernor.gui.loading"));
        setText("overviewStyleLine", Component.empty());
        setText("doctrineDesc", Component.empty());
        setText("summaryLine1", Component.empty());
        setText("summaryLine2", Component.empty());
        setText("vitalsLine", Component.empty());
        setText("vitalsLine2", Component.empty());
        setText("complaintsLine", Component.empty());
        setText("complaintsLine2", Component.empty());
        setText("boostLine", Component.empty());
        setText("nativeHireLine", Component.empty());
        setText("statsLine", Component.empty());
        setText("diagBuildersOverview", Component.empty());
        setText("diagCouriersOverview", Component.empty());
        setText("planLine", Component.empty());
        setText("planNextLine", Component.empty());
        setText("blockerLine", Component.empty());
        setText("toolsLine", Component.empty());
        setText("toolsHintLine", Component.empty());
        setText("feedbackLabel", Component.empty());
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
        java.util.Map<Integer, StateResponsePacket.BoostedCitizenView> bMap = new java.util.HashMap<>();
        for (var bc : state.boostedCitizens()) {
            bMap.put(bc.citizenId(), bc);
        }
        this.boostedById = bMap;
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
        boolean hasGov = !state.governorName().isBlank();
        if (!hasGov) {
            setText("governorLabel", Component.translatable("com.colonygovernor.gui.governor_none", modeLabel));
            setText("activeGovInfo", Component.translatable("com.colonygovernor.gui.v2.no_gov_banner"));
        } else {
            setText("governorLabel", Component.translatable(
                    "com.colonygovernor.gui.governor_assigned", state.governorName(), modeLabel));
            setText("activeGovInfo", Component.translatable(
                    "com.colonygovernor.gui.v2.active_gov_banner",
                    state.governorName(), state.governorInt(), state.governorKno()));
        }

        if (findPaneByID("quickAppointBtn") instanceof ButtonImage cta) {
            cta.setText(Component.translatable(hasGov
                    ? "com.colonygovernor.gui.v2.cta_edit_gov"
                    : "com.colonygovernor.gui.v2.cta_choose_gov"));
            cta.setImage(hasGov ? TEX_BTN_NORMAL : TEX_BTN_GREEN, false);
        }

        updateModeButton("modeOff", state.mode() == AutonomyLevel.OFF);
        updateModeButton("modeAdvise", state.mode() == AutonomyLevel.ADVISE);
        updateModeButton("modeAuto", state.mode() == AutonomyLevel.AUTO);

        GovernorDoctrine.Preset preset = GovernorDoctrine.Preset.fromId(state.doctrineId());
        setText("overviewStyleLine", Component.translatable(
                "com.colonygovernor.gui.v2.style_line", Component.translatable(preset.titleKey())));
        setText("doctrineDesc", Component.translatable(preset.descKey()));

        GovernorDoctrine.Preset[] allPresets = GovernorDoctrine.Preset.values();
        for (int i = 0; i < PRESET_BTN_IDS.length && i < allPresets.length; i++) {
            updateModeButton(PRESET_BTN_IDS[i], allPresets[i] == preset);
        }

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

        // Dashboard Left Card: Colony & Vitals
        setText("summaryLine1", Component.translatable(
                "com.colonygovernor.gui.v2.pop_line",
                state.citizens(), state.maxCitizens(), state.childrenCount()));
        setText("summaryLine2", Component.translatable(
                "com.colonygovernor.gui.v2.jobs_line",
                state.unemployed(), state.vacantSlots(), String.format(Locale.ROOT, "%.1f", state.happiness())));
        setText("vitalsLine", Component.translatable(
                "com.colonygovernor.gui.v2.guards_line",
                state.guardCount(), state.recommendedGuards(), Component.translatable(state.vitalsStatusKey())));
        setText("vitalsLine2", Component.translatable(
                "com.colonygovernor.gui.v2.food_line",
                state.foodStock(), state.injuredCitizens()));
        setText("complaintsLine", Component.translatable(
                "com.colonygovernor.gui.v2.complaints_1",
                state.securityComplaints(), state.unprotectedBuildings(), state.housingComplaints()));
        setText("complaintsLine2", Component.translatable(
                "com.colonygovernor.gui.v2.complaints_2",
                state.healthComplaints(), state.foodComplaints(), state.usedBeds(), state.totalBeds()));

        if (!state.overloadBoostEnabled()) {
            setText("boostLine", Component.translatable("com.colonygovernor.gui.boost_disabled", state.citizenMessages().size()));
        } else if (state.permanentBoostActive() && state.boostedWorkersCount() > 0) {
            setText("boostLine", Component.translatable(
                    "com.colonygovernor.gui.boost_permanent",
                    state.boostedWorkersCount(), state.boostAmplifier() + 1));
        } else if (state.boostedWorkersCount() > 0 && !state.boostReasonKey().isBlank()) {
            setText("boostLine", Component.translatable(
                    "com.colonygovernor.gui.boost_active",
                    state.boostedWorkersCount(), state.boostAmplifier() + 1,
                    Component.translatable(state.boostReasonKey())));
        } else {
            setText("boostLine", Component.translatable("com.colonygovernor.gui.boost_idle", state.citizenMessages().size()));
        }
        Component nativeState = Component.translatable(
                state.nativeAutoHiring() ? "com.colonygovernor.gui.state_on" : "com.colonygovernor.gui.state_off");
        setText("nativeHireLine", Component.translatable(
                "com.colonygovernor.gui.summary_2", nativeState, state.nativeAutoModules()));

        // Dashboard Right Card: Work, Plan & Tools
        setText("statsLine", Component.translatable(
                "com.colonygovernor.gui.v2.gov_stats",
                state.actionBudget(), state.coachingStatBonus(), state.maxCoachingBonus()));
        Component builderStatus = Component.translatable(state.builderStatusKey(), state.builderReqLevel());
        Component courierStatus = Component.translatable(state.courierStatusKey());
        setText("diagBuildersOverview", Component.translatable(
                "com.colonygovernor.gui.v2.diag_builders",
                state.builderStaffed(), state.builderBuilt(), builderStatus));
        setText("diagCouriersOverview", Component.translatable(
                "com.colonygovernor.gui.v2.diag_couriers",
                state.courierStaffed(), state.courierBuilt(), courierStatus));

        if (state.planTotalStages() > 0 && state.planCompletedStages() >= state.planTotalStages()) {
            setText("planLine", Component.translatable(
                    "com.colonygovernor.gui.plan_complete", state.planCompletedStages(), state.planTotalStages()));
            setText("planNextLine", Component.empty());
        } else if (state.planTotalStages() > 0) {
            setText("planLine", Component.translatable(
                    "com.colonygovernor.gui.v2.plan_stage",
                    state.planCompletedStages(), state.planTotalStages(), state.planStageName()));
            setText("planNextLine", Component.translatable(
                    "com.colonygovernor.gui.v2.plan_next", state.planNextGoal()));
        } else {
            setText("planLine", Component.empty());
            setText("planNextLine", Component.empty());
        }

        if (state.blockedRequestsCount() > 0) {
            setText("blockerLine", Component.translatable(
                    "com.colonygovernor.gui.v2.blockers_some",
                    state.blockedRequestsCount(), state.firstBlockerItem()));
        } else {
            setText("blockerLine", Component.translatable(
                    "com.colonygovernor.gui.blockers_none", state.warehouseCount(), state.warehouseItems()));
        }

        setText("toolsLine", Component.translatable(
                "com.colonygovernor.gui.tools_line",
                toolBadge(state.hasClipboard()),
                toolBadge(state.hasResourceScroll()),
                toolBadge(state.hasBuildTool()),
                toolBadge(state.hasCraftingTable())));
        Component act = state.liveActivity();
        if (act != null && !act.getString().isBlank()) {
            setText("toolsHintLine", act);
        } else {
            setText("toolsHintLine", Component.translatable("com.colonygovernor.gui.v2.tools_hint"));
        }

        setText("feedbackLabel", state.canManage()
                ? state.feedback()
                : Component.translatable("com.colonygovernor.gui.no_permission"));

        // Toggles & Detail Tabs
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
        updateToggleBtn("boostToggle", state.overloadBoostEnabled(),
                "com.colonygovernor.gui.boost_btn_on", "com.colonygovernor.gui.boost_btn_off");
        if (findPaneByID("cyclePathWidth") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.path_width_val", state.pathWidth()));
        }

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

        setManageButtonsEnabled(state.canManage());
        setButtonEnabled("fireGov", state.canManage() && hasGov);
        refreshLists();
    }

    private void updateCandidateRow(int index, Pane rowPane) {
        if (index < 0 || index >= candidates.size() || !(rowPane instanceof View row)) return;
        var c = candidates.get(index);
        boolean canManage = currentState != null && currentState.canManage();
        if (row.findPaneByID("candidateName") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.v2.cand_name", c.name()));
        }
        if (row.findPaneByID("candidateStats") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.v2.cand_stats", c.intel(), c.kno(), c.currentJob()));
        }
        if (row.findPaneByID("candidateAppoint") instanceof ButtonImage btn) {
            btn.setText(Component.translatable(c.isCurrentGovernor()
                    ? "com.colonygovernor.gui.candidate_active"
                    : "com.colonygovernor.gui.candidate_appoint"));
            btn.setImage(c.isCurrentGovernor() ? TEX_BTN_ACTIVE : TEX_BTN_GREEN, false);
            btn.setEnabled(canManage && !c.isCurrentGovernor());
            btn.setHandler(clicked -> sendDoctrine(GovernorDoctrinePacket.Action.HIRE_CITIZEN, c.citizenId()));
        }
    }

    private void updateGuideLineRow(int index, Pane rowPane) {
        int count = GUIDE_CHAPTER_LINE_COUNTS[selectedGuideChapter];
        if (index < 0 || index >= count || !(rowPane instanceof View row)) return;
        if (row.findPaneByID("guideLineText") instanceof Text t) {
            t.setText(Component.translatable("com.colonygovernor.guide.v2.chap." + selectedGuideChapter + ".l" + index));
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
                        ellipsizePlain(s.label().substring(9), 18), Math.abs(s.count()), (int) s.ratePerMin()));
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
        String itemLabel = ellipsizePlain(q.itemName(), 21);
        String reasonLabel = ellipsizePlain(cleanQuestReason(q.itemName(), q.reason()), 40);
        if (row.findPaneByID("questLine1") instanceof Text line1) {
            line1.setText(Component.translatable("com.colonygovernor.gui.quest_line1", q.amount(), itemLabel));
        }
        if (row.findPaneByID("questLine2") instanceof Text line2) {
            line2.setText(Component.translatable("com.colonygovernor.gui.quest_line2", reasonLabel));
        }
        if (row.findPaneByID("questDeliver") instanceof ButtonImage btn) {
            btn.setText(Component.translatable("com.colonygovernor.gui.deliver_btn"));
            btn.setEnabled(canManage);
            btn.setHandler(clicked -> GovernorNetwork.sendToServer(new DeliverQuestPacket(dimension, colonyId, q.id())));
        }
    }

    private static String cleanQuestReason(Component itemName, Component reason) {
        String raw = reason != null ? stripFormatCodes(reason.getString()).trim() : "";
        String item = itemName != null ? stripFormatCodes(itemName.getString()).trim() : "";
        for (String prefix : new String[]{"Pour poser " + item + " (", "To place " + item + " ("}) {
            if (!item.isEmpty() && raw.startsWith(prefix) && raw.endsWith(")")) {
                return raw.substring(prefix.length(), raw.length() - 1).trim();
            }
        }
        return raw;
    }

    private static String ellipsizePlain(Component comp, int maxChars) {
        return ellipsizePlain(comp != null ? comp.getString() : "", maxChars);
    }

    private static String ellipsizePlain(String input, int maxChars) {
        String clean = stripFormatCodes(input).replaceAll("\\s+", " ").trim();
        if (clean.length() <= maxChars || maxChars <= 3) {
            return clean;
        }
        return clean.substring(0, maxChars - 1).trim() + "…";
    }

    private static String stripFormatCodes(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
    }

    private void updateBlockerRow(int index, Pane rowPane) {
        if (index < 0 || index >= blockers.size() || !(rowPane instanceof View row)) return;
        var b = blockers.get(index);
        if (row.findPaneByID("blockerText") instanceof Text text) {
            text.setText(Component.translatable("com.colonygovernor.gui.blocker_row",
                    ellipsizePlain(b.buildingName(), 16), ellipsizePlain(b.itemDescription(), 22)));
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
        Component job = c.jobName() != null ? c.jobName() : Component.literal(c.buildingName());
        Component skills = c.skillsDisplay() != null ? c.skillsDisplay() : Component.literal(c.skillsLabel());
        if (row.findPaneByID("coachedLine1") instanceof Text line1) {
            line1.setText(Component.translatable("com.colonygovernor.gui.coached_line1",
                    c.citizenName(), job));
        }
        if (row.findPaneByID("coachedLine2") instanceof Text line2) {
            var boost = boostedById.get(c.citizenId());
            if (boost != null) {
                int tier = Math.max(boost.speedAmp(), boost.hasteAmp()) + 1;
                line2.setText(Component.translatable("com.colonygovernor.gui.coached_line2_boost",
                        c.statBonus(), skills, ClientCoachingCache.romanLevel(tier)));
            } else {
                line2.setText(Component.translatable("com.colonygovernor.gui.coached_line2",
                        c.statBonus(), skills));
            }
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
                "blockersList", "coachedList", "messagesList", "inboxList", "logList", "guideLinesList"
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
        for (String id : PRESET_BTN_IDS) {
            setButtonEnabled(id, enabled);
        }
        for (String id : PILLAR_BTN_IDS) {
            setButtonEnabled(id, enabled);
        }
        setButtonEnabled("autoPlaceToggle", enabled);
        setButtonEnabled("autoClaimToggle", enabled);
        setButtonEnabled("autoPathsToggle", enabled);
        setButtonEnabled("buildPathsNow", enabled);
        setButtonEnabled("previewDistricts", enabled);
        setButtonEnabled("cyclePathWidth", enabled);
        setButtonEnabled("rotateDistricts", enabled);
        setButtonEnabled("approveAll", enabled && !proposals.isEmpty());
        setButtonEnabled("coachingToggle", enabled);
        setButtonEnabled("boostToggle", enabled);
        setButtonEnabled("markReadBtn", enabled);
        setButtonEnabled("clearInboxBtn", enabled);
        setButtonEnabled("runCycle", enabled);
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
