"""Feed real, disposable SQLite journal headers to the Android restore policy."""
from contextlib import closing
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

JAVA = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main/java/net/gsantner/markor/knowledge"


def journal_prefix(folder, mode, page_size):
    db = folder / f"synthetic-{mode}-{page_size}.db"
    with closing(sqlite3.connect(db)) as con:
        con.execute(f"PRAGMA page_size={page_size}")
        if con.execute(f"PRAGMA journal_mode={mode}").fetchone()[0] != mode:
            raise unittest.SkipTest(f"SQLite lacks {mode} mode")
        con.execute("PRAGMA synchronous=FULL")
        con.execute("PRAGMA cache_size=3")
        con.execute("PRAGMA cache_spill=ON")
        con.execute("PRAGMA wal_autocheckpoint=0")
        con.execute("CREATE TABLE sample(payload BLOB)")
        con.executemany("INSERT INTO sample VALUES(zeroblob(?))", [(page_size,)] * 20)
        con.commit()
        if mode == "delete":
            # Spill dirty pages so SQLite syncs the journal magic before rollback.
            con.execute("UPDATE sample SET payload=zeroblob(?)", (page_size - 1,))
        suffix = "-wal" if mode == "wal" else "-journal"
        with Path(str(db) + suffix).open("rb") as stream:
            return stream.read(8)


@unittest.skipUnless(shutil.which("java"), "requires a JDK")
class SQLiteJournalTests(unittest.TestCase):
    def test_journal_headers_from_native_sqlite(self):
        modules = subprocess.run(["java", "--list-modules"], capture_output=True, text=True)
        if "jdk.compiler@" not in modules.stdout:
            self.skipTest("requires a modular JDK with a Java compiler")
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            headers = []
            for mode in ("wal", "delete"):
                for page_size in (512, 4096, 65536):
                    prefix = journal_prefix(folder, mode, page_size)
                    self.assertEqual(len(prefix), 8)
                    headers.append(prefix.hex())
            probe = folder / "JournalProbe.java"
            probe.write_text("""
package net.gsantner.markor.knowledge;
class JournalProbe {
    public static void main(String[] args) {
        for (String hex : args) {
            byte[] data = java.nio.ByteBuffer.allocate(8).putLong(Long.parseUnsignedLong(hex, 16)).array();
            if (!KnowledgePortableRestorePolicy.sqliteJournalHeader(data, data.length)
                    || KnowledgePortableRestorePolicy.sqliteJournalHeader(data, data.length - 1)) {
                throw new AssertionError("Unexpected SQLite journal classification");
            }
        }
    }
}
""", encoding="utf-8")
            subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-d", folder,
                            JAVA / "KnowledgePortableRestorePolicy.java", probe], check=True, timeout=60)
            subprocess.run(["java", "-cp", folder, "net.gsantner.markor.knowledge.JournalProbe",
                            *headers], check=True, timeout=30)
