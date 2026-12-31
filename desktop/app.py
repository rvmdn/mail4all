"""Mail4All desktop GUI (tkinter, stdlib only). Run: python app.py [--demo]"""
from __future__ import annotations

import argparse
import sys
import threading
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from tkinter import END, Listbox, StringVar, Tk, messagebox, ttk
from tkinter.scrolledtext import ScrolledText
from urllib.parse import urlparse

sys.path.insert(0, str(Path(__file__).resolve().parent))
import core  # noqa: E402

HERE = Path(__file__).resolve().parent
CONFIG = HERE / "config.local.json"
TOKENS = HERE / "tokens.local.bin"


def oauth_login(client_id: str, client_secret: str) -> dict:
    """System-browser login with loopback redirect; returns token dict."""
    verifier, challenge = core.pkce_pair()
    state = core.new_state()
    result: dict = {}

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):  # noqa: N802
            parsed = urlparse(self.path)
            if parsed.path != "/callback":
                self.send_response(404)
                self.end_headers()
                return
            try:
                result["code"] = core.parse_callback(parsed.query, state)
                body = b"Login diterima. Tutup tab ini, kembali ke Mail4All."
            except ValueError as exc:
                result["error"] = str(exc)
                body = f"Login gagal: {exc}".encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):  # keep callback query out of logs
            pass

    server = HTTPServer(("127.0.0.1", 0), Handler)
    redirect_uri = f"http://127.0.0.1:{server.server_port}/callback"
    webbrowser.open(core.build_auth_url(client_id, redirect_uri, state, challenge))
    server.timeout = 300
    server.handle_request()
    server.server_close()
    if "code" not in result:
        raise RuntimeError(result.get("error", "login timeout / dibatalkan"))
    return core.exchange_code(client_id, client_secret, result["code"],
                              verifier, redirect_uri)


class App:
    def __init__(self, root: Tk, demo: bool):
        self.root = root
        self.demo = demo
        self.store = core.TokenStore(TOKENS)
        self.clients: dict[str, object] = {}
        self.mails: list[core.Mail] = []
        root.title("Mail4All Desktop" + (" (Demo)" if demo else ""))
        root.geometry("980x620")

        top = ttk.Frame(root, padding=8)
        top.pack(fill="x")
        ttk.Button(top, text="Tambah akun", command=self.add_account).pack(side="left")
        ttk.Button(top, text="Hapus sesi akun", command=self.remove_account).pack(side="left", padx=4)
        ttk.Button(top, text="Muat ulang", command=lambda: self.load(reset=True)).pack(side="left")
        self.filter_var = StringVar(value="Semua akun")
        self.filter_box = ttk.Combobox(top, textvariable=self.filter_var,
                                       state="readonly", width=28)
        self.filter_box.pack(side="left", padx=8)
        self.filter_box.bind("<<ComboboxSelected>>", lambda _e: self.load(reset=True))
        self.search_var = StringVar()
        ttk.Entry(top, textvariable=self.search_var, width=30).pack(side="left")
        ttk.Button(top, text="Cari", command=lambda: self.load(reset=True)).pack(side="left", padx=4)
        ttk.Button(top, text="Muat lagi", command=lambda: self.load(reset=False)).pack(side="left")

        self.status = StringVar(value=self._initial_status())
        ttk.Label(root, textvariable=self.status, padding=(8, 0)).pack(fill="x")

        body = ttk.PanedWindow(root, orient="horizontal")
        body.pack(fill="both", expand=True, padx=8, pady=8)
        self.listbox = Listbox(body, width=52)
        self.listbox.bind("<<ListboxSelect>>", self.show_selected)
        body.add(self.listbox)
        right = ttk.Frame(body)
        self.codes = ttk.Frame(right)
        self.codes.pack(fill="x")
        self.text = ScrolledText(right, wrap="word")
        self.text.pack(fill="both", expand=True)
        body.add(right)

        self.refresh_accounts()
        self.load(reset=True)

    def _initial_status(self) -> str:
        if self.demo:
            return "Mode demo: data contoh, tanpa kredensial dan tanpa jaringan."
        if not self.store.encrypted:
            return ("Peringatan: OS ini bukan Windows, token tidak terenkripsi "
                    "DPAPI (file izin 0600 saja). Di Windows token terenkripsi.")
        return "Token tersimpan terenkripsi DPAPI untuk pengguna Windows ini."

    def refresh_accounts(self) -> None:
        emails = ["demo1@example.com", "demo2@example.com"] if self.demo \
            else self.store.emails()
        self.filter_box["values"] = ["Semua akun"] + emails
        if self.filter_var.get() not in self.filter_box["values"]:
            self.filter_var.set("Semua akun")

    def _client(self, email: str):
        if email not in self.clients:
            if self.demo:
                self.clients[email] = core.DemoClient(email)
            else:
                cid, secret = core.load_config(CONFIG)
                self.clients[email] = core.GmailClient(email, self.store, cid, secret)
        return self.clients[email]

    def _selected_emails(self) -> list[str]:
        chosen = self.filter_var.get()
        all_emails = ["demo1@example.com", "demo2@example.com"] if self.demo \
            else self.store.emails()
        return all_emails if chosen == "Semua akun" else [chosen]

    def load(self, reset: bool) -> None:
        emails = self._selected_emails()
        if not emails:
            self.status.set("Belum ada akun. Klik Tambah akun untuk login Gmail.")
            self.mails = []
            self.listbox.delete(0, END)
            return

        def work():
            try:
                per_account = [self._client(e).list_page(self.search_var.get().strip(),
                                                         reset=reset) for e in emails]
                mails = core.merge_inbox(per_account)
                self.root.after(0, lambda: self._show(mails, reset))
            except Exception as exc:  # honest error, incl. dead session
                self.root.after(0, lambda: messagebox.showerror("Mail4All", str(exc)))

        threading.Thread(target=work, daemon=True).start()

    def _show(self, mails: list[core.Mail], reset: bool) -> None:
        self.mails = mails if reset else self.mails + mails
        self.listbox.delete(0, END)
        for mail in self.mails:
            self.listbox.insert(END, f"[{mail.account}] {mail.subject} — {mail.sender}")
        self.status.set(f"{len(self.mails)} email ditampilkan.")

    def show_selected(self, _event=None) -> None:
        sel = self.listbox.curselection()
        if not sel:
            return
        mail = self.mails[sel[0]]
        self.text.delete("1.0", END)
        self.text.insert(END, f"Dari: {mail.sender}\nAkun: {mail.account}\n"
                              f"Subjek: {mail.subject}\n\n{mail.body_text or mail.snippet}")
        for child in self.codes.winfo_children():
            child.destroy()
        for code in core.detect_codes(mail.body_text or mail.snippet):
            ttk.Button(self.codes, text=f"Salin kode {code}",
                       command=lambda c=code: self._copy(c)).pack(side="left", padx=2)

    def _copy(self, code: str) -> None:
        self.root.clipboard_clear()
        self.root.clipboard_append(code)
        self.status.set(f"Kode {code} disalin.")

    def add_account(self) -> None:
        if self.demo:
            messagebox.showinfo("Mail4All", "Mode demo memakai akun contoh.")
            return
        try:
            cid, secret = core.load_config(CONFIG)
        except core.ConfigMissing as exc:
            messagebox.showerror("Konfigurasi belum diisi", str(exc))
            return
        self.status.set("Browser dibuka untuk login Google...")

        def work():
            try:
                tokens = oauth_login(cid, secret)
                email = tokens.pop("email")
                self.store.put(email, tokens)
                self.root.after(0, lambda: (self.refresh_accounts(),
                                            self.load(reset=True),
                                            self.status.set(f"Akun {email} ditambahkan.")))
            except Exception as exc:
                self.root.after(0, lambda: messagebox.showerror("Login gagal", str(exc)))

        threading.Thread(target=work, daemon=True).start()

    def remove_account(self) -> None:
        chosen = self.filter_var.get()
        if self.demo or chosen == "Semua akun":
            messagebox.showinfo("Mail4All", "Pilih satu akun di filter dulu.")
            return
        if messagebox.askyesno("Hapus sesi", f"Hapus sesi {chosen} dari komputer ini?\n"
                               "Izin Google tidak ikut tercabut; cabut manual di "
                               "myaccount.google.com/connections bila perlu."):
            self.store.remove(chosen)
            self.clients.pop(chosen, None)
            self.refresh_accounts()
            self.load(reset=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Mail4All Desktop")
    parser.add_argument("--demo", action="store_true",
                        help="mode demo/mock tanpa kredensial")
    args = parser.parse_args()
    root = Tk()
    App(root, demo=args.demo)
    root.mainloop()


if __name__ == "__main__":
    main()
