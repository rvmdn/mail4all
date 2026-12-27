package com.mail4all.app;

import java.util.*;

/** Keeps successful account refreshes separate from failed accounts and page retries. */
final class InboxMerge {
    private InboxMerge() {}
    static boolean shouldLoad(Map<String, String> pages, String email) {
        // A null cursor means the first page failed; an empty cursor means fully loaded.
        return pages.containsKey(email) && (pages.get(email) == null || !pages.get(email).isEmpty());
    }
    static List<Mail> merge(List<Mail> previous, List<Mail> incoming, Set<String> successful, boolean append) {
        Map<String, Mail> unique = new LinkedHashMap<>();
        for (Mail mail : previous)
            if (append || !successful.contains(mail.account)) unique.put(mail.account + ":" + mail.id, mail);
        for (Mail mail : incoming) unique.put(mail.account + ":" + mail.id, mail);
        List<Mail> result = new ArrayList<>(unique.values());
        result.sort((a, b) -> Long.compare(b.timestamp, a.timestamp));
        return result;
    }
}
