package com.mail4all.app;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class InboxMergeTest {
    private Mail mail(String account, String id, long time) {
        return new Mail(id, account, "Sender", id, "", "", time, false);
    }
    @Test public void refreshPreservesFailedAccountsAndReplacesSuccessfulOnes() {
        Mail oldA=mail("a", "old", 1), oldB=mail("b", "cached", 2), newA=mail("a", "new", 3);
        List<Mail> merged=InboxMerge.merge(Arrays.asList(oldA,oldB), Collections.singletonList(newA), Collections.singleton("a"), false);
        assertEquals(Arrays.asList(newA,oldB), merged);
    }
    @Test public void emptySuccessfulRefreshRemovesOldMessages() {
        assertTrue(InboxMerge.merge(Collections.singletonList(mail("a","old",1)), Collections.emptyList(), Collections.singleton("a"), false).isEmpty());
    }
    @Test public void paginationDeduplicatesByAccountAndId() {
        Mail a=mail("a","same-id",1), b=mail("b","same-id",2), updated=mail("a","same-id",3);
        List<Mail> merged=InboxMerge.merge(Arrays.asList(a,b),Collections.singletonList(updated),Collections.singleton("a"),true);
        assertEquals(Arrays.asList(updated,b),merged);
    }
    @Test public void failedFirstPageIsRetriedButExhaustedPageIsSkipped() {
        Map<String,String> cursors=new HashMap<>();
        cursors.put("retry",null); cursors.put("done",""); cursors.put("more","next");
        assertTrue(InboxMerge.shouldLoad(cursors,"retry"));
        assertTrue(InboxMerge.shouldLoad(cursors,"more"));
        assertFalse(InboxMerge.shouldLoad(cursors,"done"));
        assertFalse(InboxMerge.shouldLoad(cursors,"unknown"));
    }
}
