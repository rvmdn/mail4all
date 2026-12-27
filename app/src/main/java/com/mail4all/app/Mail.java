package com.mail4all.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Mail {
    public final String id, account, sender, subject, preview, body;
    public final long timestamp;
    public final boolean unread;
    public Mail(String id, String account, String sender, String subject, String preview, String body, long timestamp, boolean unread) {
        this.id = id; this.account = account; this.sender = sender; this.subject = subject;
        this.preview = preview; this.body = body; this.timestamp = timestamp; this.unread = unread;
    }
    public static String otp(String text) {
        Matcher match = Pattern.compile("(?<![\\p{L}\\p{N}])([0-9]{4,8})(?![\\p{L}\\p{N}])").matcher(text);
        return match.find() ? match.group(1) : "";
    }
}
