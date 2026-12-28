"""An isolated HTTPS fixture. Every run creates its own CA, clients and database."""
from contextlib import closing, contextmanager
from http.server import ThreadingHTTPServer
import json
import sqlite3
import ssl
import subprocess
from threading import Event, Thread

from fixture import Slot
from coordinator import Handler


def certificates(root):
    def openssl(*args):
        subprocess.run(["openssl", *args], cwd=root, check=True, stdout=subprocess.DEVNULL)

    key = ["-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes"]
    for ca in ("ca", "unrelated"):
        openssl("req", "-x509", *key, "-days", "1", "-subj", f"/CN={ca}",
                "-addext", "basicConstraints=critical,CA:TRUE", "-keyout", ca + ".key", "-out", ca + ".crt")
    for name in ("server", "east", "west"):
        openssl("req", "-new", *key, "-subj", f"/CN={name}", "-keyout", name + ".key", "-out", name + ".csr")
        usage = "serverAuth\nsubjectAltName=IP:127.0.0.1" if name == "server" else "clientAuth"
        (root / "extensions").write_text("basicConstraints=CA:FALSE\nextendedKeyUsage=" + usage + "\n")
        openssl("x509", "-req", "-in", name + ".csr", "-CA", "ca.crt", "-CAkey", "ca.key",
                "-days", "1", "-extfile", "extensions", "-out", name + ".crt")


class PersistentSlot(Slot):
    """Single active coordinator. Each restart takes a new generation, preserving committed state."""
    def __init__(self, path, name):
        self.path, self.name = path, name
        with closing(sqlite3.connect(path)) as db, db:
            db.execute("CREATE TABLE IF NOT EXISTS slots (name TEXT PRIMARY KEY, generation, revision, value)")
            db.execute("INSERT OR IGNORE INTO slots VALUES (?, 0, 0, NULL)", (name,))
            db.execute("UPDATE slots SET generation=generation+1 WHERE name=?", (name,))
            generation, revision, value = db.execute(
                "SELECT generation,revision,value FROM slots WHERE name=?", (name,)).fetchone()
        super().__init__(generation, wait=True)
        self.revision, self.value = revision, value

    def execute(self, message):
        with self.lock:
            old = self.revision, self.value
            result = super().execute(message)
            if result["outcome"] == "committed":
                try:
                    with closing(sqlite3.connect(self.path)) as db, db:
                        update = db.execute(
                            "UPDATE slots SET revision=?, value=? WHERE name=? AND generation=? AND revision=?",
                            (self.revision, self.value, self.name, self.generation, old[0]))
                        if update.rowcount != 1:
                            raise RuntimeError("Generation changed")
                except Exception:
                    self.revision, self.value = old
                    raise
            return result


class Coordinator(Handler):
    def do_POST(self):
        env = self.server
        identity = env.clients.get(self.connection.getpeercert(binary_form=True))
        if not identity or self.path != "/slot/" + identity or "Authorization" in self.headers:
            env.denied += 1
            return self.answer(403)
        size = int(self.headers.get("Content-Length", 0))
        if not 0 < size <= 2_000_000:
            return self.answer(400)
        message = self.rfile.read(size).decode()
        if env.fault == "slow":
            env.blocked.set()
            env.release.wait(timeout=4)
            return
        try:
            result = env.slots[identity].execute(message)
        except (RuntimeError, sqlite3.Error):
            return self.answer(503)
        if env.fault == "disconnect" and result["outcome"] == "committed":
            return  # The connection closes before the guest can see the successful commit.
        self.answer(200, json.dumps(result).encode(), {"Content-Type": "text/plain", "Cache-Control": "no-store"})


@contextmanager
def coordinator(root, port=0):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(root / "server.crt", root / "server.key")
    context.load_verify_locations(root / "ca.crt")
    context.verify_mode = ssl.CERT_REQUIRED
    with ThreadingHTTPServer(("127.0.0.1", port), Coordinator) as server:
        server.socket = context.wrap_socket(server.socket, server_side=True)
        server.clients = {ssl.PEM_cert_to_DER_cert((root / (n + ".crt")).read_text()): n for n in ("east", "west")}
        server.slots = {n: PersistentSlot(root / "slots.db", n) for n in server.clients.values()}
        server.fault, server.denied = None, 0
        server.blocked, server.release = Event(), Event()
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield server
        finally:
            server.release.set()
            server.shutdown()
            worker.join()
