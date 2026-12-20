package com.mirage.colonygovernor.core;

import com.minecolonies.api.colony.IColony;
import net.minecraft.network.chat.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Boite de reception anti-spam par colonie :
 * - OFF    : aucun message dans le chat (stocke uniquement dans l'onglet Journal/Messages)
 * - ONCE   : un seul message chat par sujet (dedupKey) tant que non efface
 * - NORMAL : envoi systematique dans le chat
 */
public final class NotificationInbox {

    public enum ChatNotifyMode {
        OFF("com.colonygovernor.gui.notify_mode.off"),
        ONCE("com.colonygovernor.gui.notify_mode.once"),
        NORMAL("com.colonygovernor.gui.notify_mode.normal");

        private final String translationKey;

        ChatNotifyMode(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }

        public ChatNotifyMode next() {
            ChatNotifyMode[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    public record InboxEntry(long tick, String dedupKey, Component text, boolean unread) {
        public InboxEntry asRead() {
            return new InboxEntry(tick, dedupKey, text, false);
        }
    }

    private static final int MAX_MESSAGES = 25;

    private static final class ColonyInbox {
        ChatNotifyMode mode = ChatNotifyMode.ONCE;
        final Deque<InboxEntry> messages = new ArrayDeque<>();
        final Set<String> sentKeys = new HashSet<>();
    }

    private static final Map<String, ColonyInbox> INBOXES = new ConcurrentHashMap<>();

    private NotificationInbox() {
    }

    private static ColonyInbox of(IColony colony) {
        return INBOXES.computeIfAbsent(ColonyFacade.keyOf(colony), k -> new ColonyInbox());
    }

    public static ChatNotifyMode getMode(IColony colony) {
        return of(colony).mode;
    }

    public static ChatNotifyMode cycleMode(IColony colony) {
        ColonyInbox box = of(colony);
        synchronized (box) {
            box.mode = box.mode.next();
            return box.mode;
        }
    }

    public static void push(IColony colony, String dedupKey, Component message) {
        if (colony == null || message == null) {
            return;
        }
        ColonyInbox box = of(colony);
        long now = ColonyFacade.gameTime(colony);
        boolean shouldSendChat;

        synchronized (box) {
            box.messages.addFirst(new InboxEntry(now, dedupKey != null ? dedupKey : "", message, true));
            while (box.messages.size() > MAX_MESSAGES) {
                box.messages.removeLast();
            }
            shouldSendChat = switch (box.mode) {
                case OFF -> false;
                case NORMAL -> true;
                case ONCE -> dedupKey == null || dedupKey.isBlank() || box.sentKeys.add(dedupKey);
            };
        }

        if (shouldSendChat) {
            ColonyFacade.notifyOfficers(colony, message);
        }
    }

    public static List<InboxEntry> recent(IColony colony, int maxCount) {
        ColonyInbox box = of(colony);
        synchronized (box) {
            List<InboxEntry> out = new ArrayList<>();
            for (InboxEntry e : box.messages) {
                out.add(e);
                if (out.size() >= maxCount) {
                    break;
                }
            }
            return out;
        }
    }

    public static int unreadCount(IColony colony) {
        ColonyInbox box = of(colony);
        synchronized (box) {
            int count = 0;
            for (InboxEntry e : box.messages) {
                if (e.unread()) {
                    count++;
                }
            }
            return count;
        }
    }

    public static void markAllRead(IColony colony) {
        ColonyInbox box = of(colony);
        synchronized (box) {
            List<InboxEntry> updated = new ArrayList<>(box.messages.size());
            for (InboxEntry e : box.messages) {
                updated.add(e.asRead());
            }
            box.messages.clear();
            box.messages.addAll(updated);
        }
    }

    public static void clear(IColony colony) {
        ColonyInbox box = of(colony);
        synchronized (box) {
            box.messages.clear();
            box.sentKeys.clear();
        }
    }

    public static void resetAll() {
        INBOXES.clear();
    }
}
