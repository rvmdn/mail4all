package com.mail4all.app;

import android.net.Uri;
import android.text.Html;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class Api {
    private final Vault vault;
    public Api(Vault vault) { this.vault = vault; }
    public static final class HttpError extends Exception {
        public final int status;
        HttpError(int status) { super("Layanan mengembalikan HTTP " + status + "."); this.status = status; }
    }
    public static JSONObject request(String address, JSONObject payload, String token) throws Exception {
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol())) throw new Exception("Alamat layanan harus menggunakan HTTPS.");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(15000); connection.setReadTimeout(20000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (payload != null) {
                connection.setRequestMethod("POST"); connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream out = connection.getOutputStream()) { out.write(payload.toString().getBytes(StandardCharsets.UTF_8)); }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new HttpError(status);
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] block = new byte[8192]; int count;
                while ((count = in.read(block)) != -1) {
                    out.write(block, 0, count);
                    if (out.size() > 8 * 1024 * 1024) throw new Exception("Email terlalu besar untuk ditampilkan.");
                }
                return new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
            }
        } finally { connection.disconnect(); }
    }
    private void refresh(JSONObject account) throws Exception {
        String refresh = account.optString("refresh_token");
        if (refresh.isEmpty()) throw new Exception("Sesi berakhir. Tambahkan kembali akun " + account.optString("email") + ".");
        JSONObject result = request(account.getString("bridge") + "/auth/refresh", new JSONObject().put("refresh_token", refresh), null);
        account.put("access_token", result.getString("access_token"));
        account.put("expires_at", System.currentTimeMillis() + result.optLong("expires_in", 3600) * 1000);
        if (result.has("refresh_token")) account.put("refresh_token", result.getString("refresh_token"));
        vault.updateExisting(account);
    }
    private JSONObject gmail(JSONObject account, String path) throws Exception {
        if (account.optLong("expires_at") < System.currentTimeMillis() + 60000) refresh(account);
        try {
            return request("https://gmail.googleapis.com/gmail/v1/users/me/" + path, null, account.getString("access_token"));
        } catch (HttpError error) {
            if (error.status != 401) throw error;
            refresh(account);
            return request("https://gmail.googleapis.com/gmail/v1/users/me/" + path, null, account.getString("access_token"));
        }
    }
    public JSONObject profile(String token) throws Exception {
        return request("https://gmail.googleapis.com/gmail/v1/users/me/profile", null, token);
    }
    public static final class Page {
        public final List<Mail> messages; public final String next;
        Page(List<Mail> messages, String next) { this.messages = messages; this.next = next; }
    }
    public Page inbox(JSONObject account, String query, String page) throws Exception {
        String path = "messages?maxResults=15&q=" + Uri.encode("in:inbox " + query);
        if (page != null && !page.isEmpty()) path += "&pageToken=" + Uri.encode(page);
        JSONObject result = gmail(account, path);
        JSONArray messages = result.optJSONArray("messages");
        List<Mail> output = new ArrayList<>();
        if (messages != null) for (int i = 0; i < messages.length(); i++) {
            JSONObject message = gmail(account, "messages/" + Uri.encode(messages.getJSONObject(i).getString("id")) + "?format=metadata&metadataHeaders=From&metadataHeaders=Subject");
            output.add(parse(message, account.getString("email"), false));
        }
        return new Page(output, result.optString("nextPageToken"));
    }
    public Mail detail(JSONObject account, String id) throws Exception {
        return parse(gmail(account, "messages/" + Uri.encode(id) + "?format=full"), account.getString("email"), true);
    }
    private static String header(JSONObject payload, String name) {
        JSONArray headers = payload.optJSONArray("headers");
        if (headers != null) for (int i = 0; i < headers.length(); i++) {
            JSONObject item = headers.optJSONObject(i);
            if (item != null && name.equalsIgnoreCase(item.optString("name"))) return item.optString("value");
        }
        return "";
    }
    private static String part(JSONObject payload, boolean html) {
        if (payload == null) return "";
        String mime = payload.optString("mimeType");
        JSONObject body = payload.optJSONObject("body");
        if (mime.equals(html ? "text/html" : "text/plain") && body != null && body.has("data")) {
            try {
                java.nio.charset.Charset charset = StandardCharsets.UTF_8;
                java.util.regex.Matcher match = java.util.regex.Pattern.compile("charset\\s*=\\s*[\\\"']?([^;\\s\\\"']+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(header(payload, "Content-Type"));
                if (match.find()) {
                    try { charset = java.nio.charset.Charset.forName(match.group(1)); }
                    catch (IllegalArgumentException ignored) { /* Fallback to UTF-8 for unknown charset. */ }
                }
                String value = new String(Base64.decode(body.optString("data"), Base64.URL_SAFE | Base64.NO_WRAP), charset);
                return html ? Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString() : value;
            } catch (IllegalArgumentException ignored) { return ""; }
        }
        JSONArray parts = payload.optJSONArray("parts");
        if (parts != null) {
            StringBuilder value = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject child = parts.optJSONObject(i);
                if (child != null && child.optString("filename").isEmpty()) {
                    String text = part(child, html);
                    if (!text.isEmpty()) value.append(text).append("\n");
                }
            }
            return value.toString();
        }
        return "";
    }
    static Mail parse(JSONObject json, String email, boolean full) {
        JSONObject payload = json.optJSONObject("payload");
        if (payload == null) payload = new JSONObject();
        String body = full ? part(payload, false) : "";
        if (full && body.trim().isEmpty()) body = part(payload, true);
        String subject = header(payload, "Subject");
        JSONArray labels = json.optJSONArray("labelIds");
        boolean unread = false;
        if (labels != null) for (int i = 0; i < labels.length(); i++) if ("UNREAD".equals(labels.optString(i))) unread = true;
        return new Mail(json.optString("id"), email, header(payload, "From"), subject.isEmpty() ? "(Tanpa subjek)" : subject,
            json.optString("snippet"), body, json.optLong("internalDate"), unread);
    }
}
