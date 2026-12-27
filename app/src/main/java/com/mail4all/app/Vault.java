package com.mail4all.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Token and pending-login storage encrypted with a non-exportable Android Keystore key. */
public final class Vault {
    private final SharedPreferences prefs;
    private static final String ALIAS = "mail4all.v1";
    public Vault(Context context) { prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE); }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    public synchronized JSONObject read() throws Exception {
        String encoded = prefs.getString("data", null);
        if (encoded == null) return new JSONObject().put("accounts", new JSONArray());
        JSONObject record = new JSONObject(encoded);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(record.getString("iv"), Base64.NO_WRAP)));
        return new JSONObject(new String(cipher.doFinal(Base64.decode(record.getString("ciphertext"), Base64.NO_WRAP)), StandardCharsets.UTF_8));
    }

    public synchronized void write(JSONObject value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        JSONObject record = new JSONObject()
            .put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
            .put("ciphertext", Base64.encodeToString(cipher.doFinal(value.toString().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP));
        if (!prefs.edit().putString("data", record.toString()).commit()) throw new Exception("Penyimpanan sesi gagal. Coba lagi.");
    }

    public synchronized JSONArray accounts() throws Exception { return read().optJSONArray("accounts"); }
    public synchronized void upsert(JSONObject account) throws Exception {
        JSONObject state = read();
        JSONArray accounts = state.getJSONArray("accounts");
        for (int i = 0; i < accounts.length(); i++) {
            if (accounts.getJSONObject(i).getString("email").equalsIgnoreCase(account.getString("email"))) {
                accounts.put(i, account); write(state); return;
            }
        }
        accounts.put(account); write(state);
    }
    public synchronized void setField(String key, Object value) throws Exception {
        JSONObject state = read(); state.put(key, value); write(state);
    }
    public synchronized void clearPending(String nonce) throws Exception {
        JSONObject state = read();
        JSONObject pending = state.optJSONObject("pending");
        if (pending != null && pending.optString("state").equals(nonce)) {
            state.remove("pending"); write(state);
        }
    }
    public synchronized void updateExisting(JSONObject account) throws Exception {
        JSONObject state = read(); JSONArray accounts = state.getJSONArray("accounts");
        for (int i = 0; i < accounts.length(); i++) {
            if (accounts.getJSONObject(i).getString("email").equalsIgnoreCase(account.getString("email"))) {
                accounts.put(i, account); write(state); return;
            }
        }
        throw new Exception("Akun sudah dihapus dari perangkat.");
    }
    public synchronized void remove(String email) throws Exception {
        JSONObject state = read();
        JSONArray old = state.getJSONArray("accounts"), next = new JSONArray();
        for (int i = 0; i < old.length(); i++)
            if (!old.getJSONObject(i).getString("email").equals(email)) next.put(old.getJSONObject(i));
        state.put("accounts", next); write(state);
    }
}
