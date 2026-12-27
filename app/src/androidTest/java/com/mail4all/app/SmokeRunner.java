package com.mail4all.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Dependency-free instrumented regression tests. Run only on a disposable emulator. */
public final class SmokeRunner extends Instrumentation {
    private Vault vault;
    private MainActivity activity;
    private int current = 0, failures = 0;
    private static final int TOTAL = 6;
    interface Case { void run() throws Exception; }
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private void test(String name, Case task) {
        Bundle status = new Bundle();
        status.putString("class", "com.mail4all.app.DeviceRegression");
        status.putString("test", name);
        status.putInt("numtests", TOTAL); status.putInt("current", ++current);
        sendStatus(1, status);
        try { task.run(); sendStatus(0, status); }
        catch (Throwable error) {
            failures++; status.putString("stack", android.util.Log.getStackTraceString(error));
            sendStatus(-2, status);
        }
    }
    @Override public void onStart() {
        JSONObject saved = null;
        try {
            vault = new Vault(getTargetContext()); saved = vault.read();
            vault.write(new JSONObject().put("accounts", new JSONArray()));
            test("encryptedVaultRoundTrip", () -> {
                JSONObject account = new JSONObject().put("email", "test@example.test").put("access_token", "dummy-secret-regression");
                vault.upsert(account);
                check(vault.accounts().getJSONObject(0).getString("access_token").equals("dummy-secret-regression"), "Token round trip failed");
                String stored = getTargetContext().getSharedPreferences("vault", 0).getString("data", "");
                check(!stored.contains("dummy-secret-regression") && !stored.contains("test@example.test"), "Plaintext token or email persisted");
                vault.remove("test@example.test");
            });
            test("removedAccountCannotBeResurrectedByRefresh", () -> {
                JSONObject account = new JSONObject().put("email", "removed@example.test");
                vault.upsert(account); vault.remove("removed@example.test");
                boolean rejected = false;
                try { vault.updateExisting(account); } catch (Exception expected) { rejected = true; }
                check(rejected && vault.accounts().length() == 0, "Refresh recreated a removed account");
            });
            test("clearingOldLoginPreservesNewLogin", () -> {
                vault.setField("pending", new JSONObject().put("state", "new-login"));
                vault.clearPending("old-login");
                check(vault.read().getJSONObject("pending").getString("state").equals("new-login"), "New pending login was removed");
                vault.clearPending("new-login"); check(!vault.read().has("pending"), "Completed login wasn't cleared");
            });
            test("mimeDecodesDeclaredCharset", () -> {
                String encoded = Base64.encodeToString("café".getBytes(java.nio.charset.Charset.forName("ISO-8859-1")), Base64.URL_SAFE | Base64.NO_WRAP);
                JSONObject payload = new JSONObject().put("mimeType", "text/plain")
                    .put("headers", new JSONArray().put(new JSONObject().put("name", "Content-Type").put("value", "text/plain; charset=\t\"ISO-8859-1\"")))
                    .put("body", new JSONObject().put("data", encoded));
                Mail mail = Api.parse(new JSONObject().put("id","charset").put("payload",payload), "test@example.test", true);
                check(mail.body.equals("café"), "Declared MIME charset ignored: " + mail.body);
            });
            test("mimePrefersPlainTextAndIgnoresAttachment", () -> {
                JSONObject plain = new JSONObject().put("mimeType", "text/plain").put("body", new JSONObject().put("data", Base64.encodeToString("Code: 812405".getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP)));
                JSONObject attachment = new JSONObject(plain.toString()).put("filename", "secret.txt");
                JSONObject payload = new JSONObject().put("mimeType", "multipart/mixed").put("parts",new JSONArray().put(plain).put(attachment));
                Mail mail = Api.parse(new JSONObject().put("payload",payload), "test@example.test",true);
                check(mail.body.trim().equals("Code: 812405"), "Attachment leaked into rendered text");
            });
            test("demoStartsFiltersAndDoesNotCreateAccounts", () -> {
                activity = (MainActivity)startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                waitForIdleSync();
                runOnMainSync(() -> {
                    TextView demo = findText(activity.getWindow().getDecorView(), "Coba tampilan demo");
                    check(demo != null, "Demo control missing"); demo.performClick();
                });
                waitForIdleSync();
                runOnMainSync(() -> {
                    View root = activity.getWindow().getDecorView();
                    ListView list = find(root,ListView.class); EditText search = find(root,EditText.class);
                    check(list != null && list.getAdapter().getCount()==3, "Demo messages missing");
                    search.setText("812405"); search.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
                    check(list.getAdapter().getCount()==1, "Demo search failed");
                    search.setText("no-match-xyz"); search.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
                    check(list.getAdapter().getCount()==0, "Empty search result failed");
                });
                check(vault.accounts().length()==0, "Demo persisted fake accounts");
            });
        } catch (Throwable error) {
            failures++; Bundle status = new Bundle(); status.putString("stream", android.util.Log.getStackTraceString(error)); sendStatus(-1,status);
        } finally {
            if (activity != null) runOnMainSync(() -> activity.finish());
            if (saved != null) { try { vault.write(saved); } catch (Exception error) { failures++; } }
        }
        Bundle result = new Bundle();
        result.putString("stream", "\nMail4All device regressions: " + current + " run, " + failures + " failures.\n");
        finish(failures==0 ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private TextView findText(View view, String value) {
        if (view instanceof TextView && value.contentEquals(((TextView)view).getText())) return (TextView)view;
        if (view instanceof ViewGroup) for(int i=0; i<((ViewGroup)view).getChildCount();i++) {
            TextView found=findText(((ViewGroup)view).getChildAt(i),value); if(found!=null) return found;
        }
        return null;
    }
    private <T> T find(View view, Class<T> type) {
        if(type.isInstance(view)) return type.cast(view);
        if(view instanceof ViewGroup) for(int i=0;i<((ViewGroup)view).getChildCount();i++) {
            T found=find(((ViewGroup)view).getChildAt(i),type); if(found!=null) return found;
        }
        return null;
    }
}
