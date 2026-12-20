package com.mirage.colonygovernor.core;

import net.minecraft.network.chat.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Etat transitoire d'une colonie : propositions en attente, journal des decisions. Non sauvegarde. */
public final class ColonyRuntime {

    public enum LogKind {
        EXECUTED, PROPOSED, APPROVED, REJECTED, EXPIRED, FAILED;

        public String translationKey() {
            return "com.colonygovernor.log." + name().toLowerCase(Locale.ROOT);
        }
    }

    public record Proposal(int id, GovernorAction action, long createdTick) {
    }

    public record LogEntry(long tick, LogKind kind, Component text) {
    }

    private static final int MAX_LOG_ENTRIES = 50;

    private final Map<Integer, Proposal> proposals = new LinkedHashMap<>();
    private final Map<String, Long> suppressedUntil = new HashMap<>();
    private final Deque<LogEntry> log = new ArrayDeque<>();
    private int nextId = 1;

    public static String keyOf(GovernorAction action) {
        return action.policyId() + ":" + action.dedupKey();
    }

    public void log(long tick, LogKind kind, Component text) {
        log.addFirst(new LogEntry(tick, kind, text));
        while (log.size() > MAX_LOG_ENTRIES) {
            log.removeLast();
        }
    }

    /** Entrees les plus recentes en premier. */
    public List<LogEntry> recentLog(int limit) {
        List<LogEntry> out = new ArrayList<>();
        for (LogEntry entry : log) {
            if (out.size() >= limit) {
                break;
            }
            out.add(entry);
        }
        return out;
    }

    public List<Proposal> pending() {
        return new ArrayList<>(proposals.values());
    }

    public int pendingCount() {
        return proposals.size();
    }

    public Proposal find(int id) {
        return proposals.get(id);
    }

    public Proposal remove(int id) {
        return proposals.remove(id);
    }

    public void expire(long now, long lifetimeTicks) {
        Iterator<Proposal> it = proposals.values().iterator();
        while (it.hasNext()) {
            Proposal proposal = it.next();
            if (now - proposal.createdTick() >= lifetimeTicks) {
                it.remove();
                log(now, LogKind.EXPIRED, proposal.action().description());
            }
        }
        suppressedUntil.values().removeIf(until -> until <= now);
    }

    /** @return la proposition creee, ou null si doublon, refusee recemment ou file pleine. */
    public Proposal propose(GovernorAction action, long now, int maxPending) {
        String key = keyOf(action);
        Long until = suppressedUntil.get(key);
        if (until != null && until > now) {
            return null;
        }
        if (proposals.size() >= maxPending) {
            return null;
        }
        for (Proposal existing : proposals.values()) {
            if (keyOf(existing.action()).equals(key)) {
                return null;
            }
        }
        Proposal proposal = new Proposal(nextId++, action, now);
        proposals.put(proposal.id(), proposal);
        return proposal;
    }

    /** Apres un refus, la meme proposition n'est plus refaite avant untilTick. */
    public void suppress(GovernorAction action, long untilTick) {
        suppressedUntil.put(keyOf(action), untilTick);
    }
}
