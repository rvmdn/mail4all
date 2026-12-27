package com.mail4all.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int INK = Color.rgb(28, 29, 48), MUTED = Color.rgb(113, 116, 137);
    private static final int PURPLE = Color.rgb(91, 76, 230), PAPER = Color.rgb(247, 248, 252);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Mail> messages = new ArrayList<>();
    private final Map<String, String> pages = new HashMap<>();
    private Vault vault;
    private Api api;
    private LinearLayout root;
    private TextView status, accountLabel, empty;
    private Button refresh, more;
    private ListView list;
    private MailAdapter adapter;
    private EditText search;
    private String selected = "", query = "", loadedSelection = null, loadedQuery = null;
    private boolean demo = false;
    private volatile int generation = 0;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        vault = new Vault(this); api = new Api(vault);
        if (state != null) { selected = state.getString("selected", ""); query = state.getString("query", ""); demo = state.getBoolean("demo"); }
        createUi();
        try {
            JSONArray accounts = vault.accounts();
            if (state == null && accounts.length() > 0) selected = accounts.getJSONObject(0).getString("email");
            updateAccountLabel();
            Uri data = getIntent().getData();
            if (data != null) callback(data);
            else if (demo) showDemo();
            else if (accounts.length() > 0) load(false);
            else showEmpty();
        } catch (Exception error) { fail(error); }
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("selected", selected); state.putString("query", query); state.putBoolean("demo", demo);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() { generation++; worker.shutdownNow(); super.onDestroy(); }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); if (intent.getData() != null) callback(intent.getData()); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }
    private GradientDrawable background(int color, int radius) {
        GradientDrawable value = new GradientDrawable(); value.setColor(color); value.setCornerRadius(dp(radius)); return value;
    }
    private Button button(String value, boolean primary) {
        Button view = new Button(this); view.setText(value); view.setAllCaps(false); view.setTextSize(14);
        view.setTextColor(primary ? Color.WHITE : PURPLE);
        view.setBackground(background(primary ? PURPLE : Color.rgb(237, 235, 255), 12));
        view.setPadding(dp(12), dp(4), dp(12), dp(4));
        view.setMinHeight(dp(44));
        return view;
    }
    private void createUi() {
        getWindow().setNavigationBarColor(PAPER);
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(PAPER);
        root.setPadding(dp(20), dp(16), dp(20), dp(12));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                view.setPadding(dp(20) + bars.left, dp(12) + bars.top, dp(20) + bars.right, dp(12) + bars.bottom);
            } else {
                view.setPadding(dp(20), dp(12), dp(20), dp(12));
            }
            return insets;
        });
        setContentView(root);
        LinearLayout brand = new LinearLayout(this); brand.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo = text("M", 23, Color.WHITE, true); logo.setGravity(Gravity.CENTER); logo.setBackground(background(PURPLE, 14));
        brand.addView(logo, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout titles = new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL); titles.setPadding(dp(12), 0, 0, 0);
        titles.addView(text("Mail4All", 24, INK, true)); titles.addView(text("Semua email. Satu tempat.", 12, MUTED, false));
        brand.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = button("Setelan", false); brand.addView(settings); settings.setOnClickListener(v -> settings());
        root.addView(brand);

        LinearLayout accountRow = new LinearLayout(this); accountRow.setGravity(Gravity.CENTER_VERTICAL); accountRow.setPadding(0, dp(22), 0, dp(16));
        accountLabel = text("Belum ada akun", 14, INK, true);
        accountLabel.setMaxLines(2); accountRow.addView(accountLabel, new LinearLayout.LayoutParams(0, -2, 1));
        Button accounts = button("Akun", false); accounts.setOnClickListener(v -> accounts()); accountRow.addView(accounts);
        Button add = button("+ Google", true); add.setOnClickListener(v -> login());
        LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(-2, -2); addParams.leftMargin = dp(8); accountRow.addView(add, addParams);
        root.addView(accountRow);

        TextView heading = text("Kotak masuk", 28, INK, true); root.addView(heading);
        search = new EditText(this); search.setSingleLine(true); search.setTextSize(15);
        search.setText(query); search.setHint("Cari email, pengirim, atau subjek");
        search.setPadding(dp(14), dp(8), dp(14), dp(8)); search.setBackground(background(Color.WHITE, 12));
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(-1, dp(50)); searchParams.topMargin = dp(14);
        root.addView(search, searchParams);
        search.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || (event != null && event.getAction() == android.view.KeyEvent.ACTION_UP && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                query = search.getText().toString().trim();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(), 0);
                if (demo) showDemo(); else load(false);
                return true;
            }
            return false;
        });

        LinearLayout sync = new LinearLayout(this); sync.setGravity(Gravity.CENTER_VERTICAL); sync.setPadding(0, dp(12), 0, dp(12));
        status = text("Siap", 12, MUTED, false); sync.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = button("Segarkan", false); refresh.setOnClickListener(v -> { if (demo) showDemo(); else load(false); }); sync.addView(refresh);
        root.addView(sync);
        FrameLayout content = new FrameLayout(this);
        list = new ListView(this); list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); list.setDividerHeight(dp(8)); list.setSelector(android.R.color.transparent);
        adapter = new MailAdapter(); list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> openMessage(messages.get(position)));
        content.addView(list, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout blank = new LinearLayout(this); blank.setOrientation(LinearLayout.VERTICAL); blank.setGravity(Gravity.CENTER);
        empty = text("Selamat datang di Mail4All\n\nTambahkan akun Google untuk mulai membaca email.", 18, MUTED, false);
        empty.setGravity(Gravity.CENTER); empty.setPadding(dp(12), dp(20), dp(12), dp(20)); blank.addView(empty);
        content.addView(blank, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(blank);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        more = button("Muat email berikutnya", false); more.setVisibility(View.GONE); more.setOnClickListener(v -> load(true));
        root.addView(more, new LinearLayout.LayoutParams(-1, dp(46)));
        TextView demoLink = text("Coba tampilan demo", 13, PURPLE, true); demoLink.setGravity(Gravity.CENTER); demoLink.setPadding(0, dp(12), 0, dp(8));
        demoLink.setOnClickListener(v -> { generation++; demo = true; refresh.setEnabled(true); showDemo(); }); root.addView(demoLink);
    }

    private void showEmpty() {
        messages.clear(); adapter.notifyDataSetChanged(); more.setVisibility(View.GONE);
        status.setText("Tambahkan akun untuk memulai");
        empty.setText("Emailmu, lebih teratur.\n\nLogin dengan Google untuk membaca kotak masuk.\nAkun disimpan terpisah dari akun sistem HP.");
    }
    private void updateAccountLabel() throws Exception {
        if (demo) { accountLabel.setText("Mode demo • data contoh"); return; }
        int total = vault.accounts().length();
        accountLabel.setText(total == 0 ? "Belum ada akun" : selected.isEmpty() ? "Semua akun • " + total : selected + "\n" + total + " akun terhubung");
    }
    private void settings() {
        try {
            JSONObject state = vault.read();
            LinearLayout body = new LinearLayout(this); body.setPadding(dp(24), dp(8), dp(24), 0); body.setOrientation(LinearLayout.VERTICAL);
            body.addView(text("Alamat layanan login Google milikmu. Gunakan HTTPS. Setelan ini berlaku untuk akun baru.", 14, MUTED, false));
            EditText input = new EditText(this); input.setSingleLine(true); input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
            input.setHint("https://mail.example.com"); input.setText(state.optString("bridge")); body.addView(input);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Layanan OAuth").setView(body).setNegativeButton("Batal", null).setPositiveButton("Simpan", null).create();
            dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    String url = input.getText().toString().trim().replaceAll("/+$", "");
                    Uri uri = Uri.parse(url);
                    if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null || (uri.getPath() != null && !uri.getPath().isEmpty())) {
                        input.setError("Gunakan alamat dasar HTTPS tanpa path, query, atau kredensial."); return;
                    }
                    vault.setField("bridge", url);
                    dialog.dismiss(); toast("Alamat layanan disimpan.");
                } catch (Exception error) { fail(error); }
            }));
            dialog.show();
        } catch (Exception error) { fail(error); }
    }
    private String random() {
        byte[] value = new byte[32]; new SecureRandom().nextBytes(value);
        return Base64.encodeToString(value, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }
    private void login() {
        try {
            JSONObject state = vault.read(); String bridge = state.optString("bridge");
            if (bridge.isEmpty()) {
                new AlertDialog.Builder(this).setTitle("Siapkan koneksi Google")
                    .setMessage("Isi alamat layanan OAuth terlebih dahulu. Panduan dan kode layanan ada di folder backend proyek Mail4All.")
                    .setPositiveButton("Buka setelan", (d,w) -> settings()).setNegativeButton("Tutup", null).show(); return;
            }
            String verifier = random(), nonce = random();
            String challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            vault.setField("pending", new JSONObject().put("verifier", verifier).put("state", nonce).put("bridge", bridge).put("created", System.currentTimeMillis()));
            String url = bridge + "/auth/start?challenge=" + Uri.encode(challenge) + "&app_state=" + Uri.encode(nonce);
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (Exception error) { fail(error); }
    }
    private void callback(Uri uri) {
        getIntent().setData(null);
        try {
            if (!"com.mail4all.app".equals(uri.getScheme()) || !"oauth".equals(uri.getHost())) return;
            JSONObject pending = vault.read().optJSONObject("pending");
            if (pending == null || System.currentTimeMillis() - pending.optLong("created") > 600000 ||
                !pending.optString("state").equals(uri.getQueryParameter("state"))) throw new Exception("Sesi login tidak valid atau kedaluwarsa. Coba login lagi.");
            if (uri.getQueryParameter("error") != null) {
                vault.clearPending(pending.getString("state"));
                throw new Exception("Login Google dibatalkan atau izin tidak diberikan.");
            }
            String ticket = uri.getQueryParameter("ticket");
            if (ticket == null || !ticket.matches("[A-Za-z0-9_-]{32,128}")) throw new Exception("Respons login tidak valid.");
            status.setText("Menghubungkan akun Google…"); demo = false;
            worker.execute(() -> {
                try {
                    JSONObject token = Api.request(pending.getString("bridge") + "/auth/exchange",
                        new JSONObject().put("ticket", ticket).put("verifier", pending.getString("verifier")), null);
                    String email = api.profile(token.getString("access_token")).getString("emailAddress");
                    if (token.optString("refresh_token").isEmpty()) throw new Exception("Google tidak memberi sesi offline. Cabut izin Mail4All di akun Google, lalu login ulang.");
                    token.put("email", email).put("bridge", pending.getString("bridge"))
                        .put("expires_at", System.currentTimeMillis() + token.optLong("expires_in", 3600) * 1000);
                    vault.upsert(token);
                    vault.clearPending(pending.getString("state"));
                    runOnUiThread(() -> { if (!isDestroyed()) { selected = email; toast("Akun berhasil ditambahkan."); load(false); } });
                } catch (Exception error) { runOnUiThread(() -> { if (!isDestroyed()) fail(error); }); }
            });
        } catch (Exception error) { fail(error); }
    }
    private void accounts() {
        try {
            JSONArray data = vault.accounts();
            if (data.length() == 0) { toast("Belum ada akun. Tekan + Google untuk login."); return; }
            List<String> options = new ArrayList<>(); options.add("Semua akun");
            for (int i=0; i<data.length(); i++) options.add(data.getJSONObject(i).getString("email"));
            LinearLayout body = new LinearLayout(this); body.setPadding(dp(20), 0, dp(20), 0); body.setOrientation(LinearLayout.VERTICAL);
            EditText filter = new EditText(this); filter.setSingleLine(true); filter.setHint("Cari akun…"); body.addView(filter);
            body.addView(text("Tekan lama akun untuk menghapus sesi dari perangkat.", 12, MUTED, false));
            ListView choices = new ListView(this);
            ArrayAdapter<String> values = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, options);
            choices.setAdapter(values); body.addView(choices, new LinearLayout.LayoutParams(-1, dp(320)));
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(data.length() + " akun terhubung").setView(body).setNegativeButton("Tutup", null).create();
            filter.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
                public void onTextChanged(CharSequence s,int start,int before,int count) { values.getFilter().filter(s); }
                public void afterTextChanged(Editable e) {}
            });
            choices.setOnItemClickListener((p,v,pos,id) -> {
                String value = values.getItem(pos); selected = "Semua akun".equals(value) ? "" : value; demo = false; dialog.dismiss(); load(false);
            });
            choices.setOnItemLongClickListener((p,v,pos,id) -> {
                String value = values.getItem(pos); if ("Semua akun".equals(value)) return true;
                new AlertDialog.Builder(this).setTitle("Hapus sesi akun?")
                    .setMessage(value + "\n\nSesi akun dihapus dari Mail4All pada perangkat ini. Untuk mencabut izin aplikasi juga, gunakan pengaturan keamanan akun Google.")
                    .setNegativeButton("Batal", null).setPositiveButton("Hapus sesi", (d,w) -> {
                        try {
                            generation++; vault.remove(value); pages.remove(value); selected = ""; demo = false; dialog.dismiss();
                            messages.removeIf(m -> m.account.equals(value)); adapter.notifyDataSetChanged();
                            updateAccountLabel(); load(false);
                        } catch (Exception error) { fail(error); }
                    }).show(); return true;
            });
            dialog.show();
        } catch (Exception error) { fail(error); }
    }
    private void load(boolean append) {
        try {
            JSONArray all = vault.accounts(); demo = false; updateAccountLabel();
            if (all.length() == 0) { generation++; refresh.setEnabled(true); showEmpty(); return; }
            List<JSONObject> targets = new ArrayList<>();
            for (int i=0; i<all.length(); i++) {
                JSONObject account = all.getJSONObject(i);
                if (selected.isEmpty() || selected.equals(account.getString("email"))) targets.add(account);
            }
            int request = ++generation; String term = query;
            boolean sameContext = Objects.equals(selected, loadedSelection) && Objects.equals(query, loadedQuery);
            List<Mail> previous = sameContext ? new ArrayList<>(messages) : new ArrayList<>();
            loadedSelection = selected; loadedQuery = query;
            Map<String,String> next = append ? new HashMap<>(pages) : new HashMap<>();
            if (!append) { if (!sameContext) messages.clear(); pages.clear(); adapter.notifyDataSetChanged(); }
            refresh.setEnabled(false); more.setEnabled(false); status.setText("Mengambil email dari " + targets.size() + " akun…");
            empty.setText("Mengambil email…");
            worker.execute(() -> {
                List<Mail> result = new ArrayList<>(); List<String> errors = new ArrayList<>(); Set<String> successful = new HashSet<>(); int complete = 0;
                for (JSONObject account : targets) {
                    if (request != generation || Thread.currentThread().isInterrupted()) return;
                    String email = account.optString("email");
                    if (append && !InboxMerge.shouldLoad(next, email)) continue;
                    try {
                        Api.Page page = api.inbox(account, term, append ? next.get(email) : null);
                        result.addAll(page.messages); next.put(email, page.next); successful.add(email);
                    } catch (Exception error) { errors.add(email + ": " + readable(error)); if (!next.containsKey(email)) next.put(email, null); }
                    int done = ++complete;
                    runOnUiThread(() -> { if (!isDestroyed() && request == generation) status.setText("Memuat " + done + "/" + targets.size() + " akun…"); });
                }
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    refresh.setEnabled(true); more.setEnabled(true);
                    List<Mail> combined = InboxMerge.merge(append ? messages : previous, result, successful, append);
                    messages.clear(); messages.addAll(combined);
                    pages.clear(); pages.putAll(next);
                    adapter.notifyDataSetChanged();
                    boolean hasMore = next.values().stream().anyMatch(s -> s == null || !s.isEmpty());
                    more.setVisibility(hasMore ? View.VISIBLE : View.GONE);
                    more.setText(next.containsValue(null) ? "Coba lagi / muat berikutnya" : "Muat email berikutnya");
                    status.setText(messages.size() + " email dimuat" + (errors.isEmpty() ? "" : " • " + errors.size() + " akun gagal"));
                    empty.setText(errors.isEmpty() ? "Tidak ada email yang cocok.\nCoba kata pencarian lain atau segarkan." : "Email belum bisa dimuat.\nPeriksa koneksi atau login ulang akun.");
                    if (!errors.isEmpty()) new AlertDialog.Builder(this).setTitle("Beberapa akun belum tersinkron")
                        .setMessage(String.join("\n\n", errors)).setPositiveButton("Mengerti", null).show();
                });
            });
        } catch (Exception error) { refresh.setEnabled(true); fail(error); }
    }
    private void showDemo() {
        messages.clear(); pages.clear(); loadedSelection = null; loadedQuery = null; more.setVisibility(View.GONE);
        long now = System.currentTimeMillis();
        List<Mail> samples = Arrays.asList(
            new Mail("demo1", "pribadi@example.com", "Tim Keamanan", "Kode verifikasi akunmu", "Kode verifikasi kamu adalah 812405. Berlaku selama 10 menit.", "Kode verifikasi kamu adalah 812405.\n\nBerlaku selama 10 menit. Jangan bagikan kode ini kepada siapa pun.\n\nIni email contoh untuk demonstrasi Mail4All.", now, true),
            new Mail("demo2", "kerja@example.com", "Studio Design", "Siap untuk ide selanjutnya?", "Catatan diskusi dan inspirasi baru untuk minggu ini.", "Halo!\n\nBerikut catatan diskusi minggu ini.\n\nSemua isi email dalam mode demo adalah data contoh.", now-3600000, true),
            new Mail("demo3", "pribadi@example.com", "Mail4All", "Ruang baru untuk semua emailmu", "Kelola banyak akun tanpa berpindah aplikasi.", "Selamat datang di Mail4All!\n\nTambahkan akun Google melalui tombol + Google. Setiap akun tetap terpisah dan kamu bisa membaca kotak masuk gabungan.", now-7200000, false));
        for (Mail mail : samples) if ((mail.sender+" "+mail.subject+" "+mail.body).toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) messages.add(mail);
        adapter.notifyDataSetChanged(); status.setText("DEMO • Data contoh, belum terhubung ke Gmail");
        empty.setText("Tidak ada data contoh yang cocok.");
        try { updateAccountLabel(); } catch (Exception error) { fail(error); }
    }
    private void openMessage(Mail preview) {
        Dialog dialog = new Dialog(this); dialog.setTitle("Email");
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(22), dp(20), dp(22), dp(16));
        TextView subject = text(preview.subject, 23, INK, true); body.addView(subject);
        TextView from = text(preview.sender + "\nKe: " + preview.account, 13, MUTED, false); from.setPadding(0,dp(12),0,dp(16)); body.addView(from);
        ScrollView scroll = new ScrollView(this);
        TextView content = text(demo ? preview.body : "Memuat isi email…", 16, INK, false); content.setTextIsSelectable(true);
        content.setLineSpacing(dp(5),1); scroll.addView(content); body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        Button copy = button("Salin angka terdeteksi", true); copy.setVisibility(View.GONE); body.addView(copy);
        Button close = button("Tutup", false); close.setOnClickListener(v -> dialog.dismiss()); body.addView(close);
        dialog.setContentView(body); dialog.show(); dialog.getWindow().setLayout(-1, (int)(getResources().getDisplayMetrics().heightPixels * .88));
        java.util.function.Consumer<Mail> render = mail -> {
            content.setText(mail.body.trim().isEmpty() ? mail.preview : mail.body);
            String code = Mail.otp(mail.subject + "\n" + mail.body);
            if (!code.isEmpty()) {
                copy.setVisibility(View.VISIBLE); copy.setText("Salin angka: " + code);
                copy.setOnClickListener(v -> {
                    ClipboardManager clipboard = (ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    ClipData clip = ClipData.newPlainText("Kode email", code);
                    android.os.PersistableBundle extras = new android.os.PersistableBundle();
                    extras.putBoolean("android.content.extra.IS_SENSITIVE", true); clip.getDescription().setExtras(extras);
                    clipboard.setPrimaryClip(clip); toast("Angka disalin. Pastikan sesuai kode yang diminta.");
                });
            }
        };
        if (demo) render.accept(preview);
        else worker.execute(() -> {
            try {
                JSONObject account = null; JSONArray accounts = vault.accounts();
                for(int i=0;i<accounts.length();i++) if(preview.account.equals(accounts.getJSONObject(i).getString("email"))) account=accounts.getJSONObject(i);
                if(account==null) throw new Exception("Akun sudah dihapus.");
                Mail full = api.detail(account,preview.id);
                runOnUiThread(() -> { if(!isDestroyed() && dialog.isShowing()) render.accept(full); });
            } catch(Exception error) { runOnUiThread(() -> { if(!isDestroyed() && dialog.isShowing()) content.setText(readable(error)); }); }
        });
    }
    private String readable(Exception error) {
        if (error instanceof Api.HttpError) {
            int code = ((Api.HttpError)error).status;
            if (code==400 || code==401) return "Sesi tidak valid. Tambahkan kembali akun.";
            if (code==403) return "Akses Gmail belum diizinkan atau API belum diaktifkan.";
            if (code==502) return "Layanan login belum siap atau memberi respons tidak valid. Periksa konfigurasi layanan.";
            if (code==503 || code==504) return "Layanan sedang tidak tersedia. Coba lagi nanti; akun tidak perlu dihapus.";
            if (code==429) return "Batas permintaan tercapai. Tunggu lalu coba lagi.";
        }
        if (error instanceof java.io.IOException) return "Koneksi gagal. Periksa internet dan alamat layanan.";
        return error.getMessage()==null ? "Terjadi kesalahan. Coba lagi." : error.getMessage();
    }
    private void fail(Exception error) {
        status.setText("Perlu perhatian");
        new AlertDialog.Builder(this).setTitle("Belum berhasil").setMessage(readable(error)).setPositiveButton("Tutup",null).show();
    }
    private void toast(String value) { Toast.makeText(this,value,Toast.LENGTH_SHORT).show(); }
    private final class MailAdapter extends BaseAdapter {
        public int getCount(){return messages.size();}
        public Object getItem(int position){return messages.get(position);}
        public long getItemId(int position){return position;}
        public View getView(int position, View convert, ViewGroup parent) {
            Mail mail=messages.get(position);
            LinearLayout row=new LinearLayout(MainActivity.this); row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16),dp(16),dp(16),dp(16)); row.setBackground(background(Color.WHITE,16));
            LinearLayout top=new LinearLayout(MainActivity.this); top.setGravity(Gravity.CENTER_VERTICAL);
            TextView sender=text((mail.unread ? "●  " : "")+mail.sender,14,mail.unread?PURPLE:INK,true);
            sender.setSingleLine(true); sender.setEllipsize(android.text.TextUtils.TruncateAt.END);
            top.addView(sender,new LinearLayout.LayoutParams(0,-2,1));
            TextView date=text(new SimpleDateFormat("dd MMM",Locale.getDefault()).format(new Date(mail.timestamp)),11,MUTED,false);
            top.addView(date); row.addView(top);
            TextView subject=text(mail.subject,16,INK,mail.unread); subject.setMaxLines(2); subject.setPadding(0,dp(8),0,dp(5)); row.addView(subject);
            TextView snippet=text(android.text.Html.fromHtml(mail.preview,android.text.Html.FROM_HTML_MODE_LEGACY).toString(),13,MUTED,false);
            snippet.setMaxLines(2); snippet.setEllipsize(android.text.TextUtils.TruncateAt.END); row.addView(snippet);
            TextView email=text(mail.account,11,PURPLE,false); email.setPadding(0,dp(10),0,0); row.addView(email);
            return row;
        }
    }
}
