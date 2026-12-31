"""Tests for xk-sync; run with python3 cli-tools/test_xk_sync.py.

The hub server is a stand-in here, with the hub's merge rule (a row the device saw takes the device's
value; one written meanwhile keeps the larger count, or the later of a count and a deletion), and one
test runs the real command against it over HTTP. Every word is made up.
"""
import base64
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "xk-sync.py")
spec = importlib.util.spec_from_file_location("xk_sync", SCRIPT)
xk_sync = importlib.util.module_from_spec(spec)
spec.loader.exec_module(xk_sync)

NOW = 1_800_000_000_000


class FakeHub:
    """The hub's keyboard words, in memory."""

    def __init__(self):
        self.rows = {}  # key -> [count, at, seq]
        self.seq = 0
        self.pushes = []
        self.allowed = []  # each push's clearAll, the owner's say-so past the hub's guard
        self.purged = 0  # the newest seq a purge of old tombstones dropped
        self.pulls = 0

    def check(self, cursor):
        if 0 < cursor < self.purged:
            raise xk_sync.Purged()

    def purge(self):
        """Old tombstones go, and a cursor from before them is answered 410."""
        self.purged = self.seq
        self.rows = {k: r for k, r in self.rows.items() if r[0] is not None}

    def push(self, base, changes, allow_deletions=False):
        self.check(base)
        self.pushes.append(changes)
        self.allowed.append(allow_deletions)
        before = self.seq
        for key, count, at in changes:
            old = self.rows.get(key)
            if old is None or old[2] <= base:
                new = (count, at)
            elif count is not None and old[0] is not None:
                new = (max(count, old[0]), max(at, old[1]))
            elif count is None and old[0] is None:
                new = (None, max(at, old[1]))
            elif at > old[1] or (at == old[1] and count is not None):
                new = (count, at)
            else:
                new = (old[0], old[1])
            if old is not None and new == (old[0], old[1]):
                continue
            self.seq += 1
            self.rows[key] = [new[0], new[1], self.seq]
        return {"from": before, "seq": self.seq}

    def pull(self, since, limit=2):
        self.pulls += 1
        self.check(since)
        rows = sorted((r[2], k, r[0], r[1]) for k, r in self.rows.items() if r[2] > since)
        page = rows[:limit]
        return {"seq": self.seq, "next": page[-1][0] if page else since, "more": len(rows) > limit,
                "words": [[k, c, at] for _, k, c, at in page]}

    def phone(self, *changes, base=None):
        """The phone's hub app pushing, having seen everything so far unless told otherwise."""
        return self.push(self.seq if base is None else base, [list(c) for c in changes])

    def live(self):
        return {k: r[0] for k, r in self.rows.items() if r[0] is not None}


class Sync(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dict = os.path.join(self.tmp.name, "xrnkey", "user-dict.txt")
        self.state = os.path.join(self.tmp.name, "state", "words-sync.json")
        self.hub = FakeHub()
        self.said = []

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, text):
        os.makedirs(os.path.dirname(self.dict), exist_ok=True)
        with open(self.dict, "w", encoding="utf-8") as f:
            f.write(text)

    def read(self):
        with open(self.dict, encoding="utf-8") as f:
            return f.read()

    @staticmethod
    def raw(path):
        with open(path, "rb") as f:
            return f.read()

    def sync(self, now=NOW, **kw):
        return xk_sync.sync(self.hub, self.dict, self.state, now_ms=now, say=self.said.append, **kw)

    def pairs(self):
        """word-pairs.txt's lines less its header, or None when there is none."""
        try:
            with open(os.path.join(os.path.dirname(self.dict), "word-pairs.txt"), encoding="utf-8") as f:
                text = f.read()
        except FileNotFoundError:
            return None
        self.assertTrue(text.startswith(xk_sync.PAIRS_HEADER))
        return text[len(xk_sync.PAIRS_HEADER):]

    def test_a_first_sync_adds_both_ways_and_leaves_the_phones_pairs_off(self):
        self.hub.phone(("phở", 3, 0), ("ăn phở", 2, 0), ("<s> phở", 2, 0))
        self.write("bún\t9000\n")
        self.assertTrue(self.sync())
        self.assertEqual(self.read(), "bún\t9000\nphở\t3000\n")
        self.assertEqual(self.hub.pushes[-1], [["bún", 9.0, 0]])  # at 0: a first sync only adds
        self.assertEqual(self.hub.live(), {"phở": 3, "ăn phở": 2, "<s> phở": 2, "bún": 9.0})

    def test_the_phones_pairs_come_into_word_pairs_txt_and_go_nowhere_else(self):
        # The addon weighs words with them, as the phone does: "ngắn tủn" typed twice on the phone
        # makes "ngawns turn" "ngắn tủn" on the laptop too.
        self.hub.phone(("tủn", 2, 0), ("ngắn tủn", 2, 0), ("<s> ngắn", 2.5, 0), ("<p> vâng", 3, 0),
                       ("Hà Nội", 2, 0), ("a b c", 2, 0))  # not pairs the phone makes: left out
        self.write("bún\t2000\n")
        self.assertTrue(self.sync())
        self.assertEqual(self.pairs(), "<p> vâng\t3\n<s> ngắn\t2.5\nngắn tủn\t2\n")
        self.assertEqual(self.read(), "bún\t2000\ntủn\t2000\n")
        self.assertEqual(self.hub.pushes[-1], [["bún", 2.0, 0]])  # never sent back
        # The phone types on, fades a pair to nothing and forgets a word: only what changed.
        self.hub.phone(("ngắn tủn", 5, NOW + 5), ("<p> vâng", None, NOW + 5), ("ăn bún", 2, NOW + 5))
        self.assertTrue(self.sync(NOW + 10))  # changed: xk-sync has the addon read it again
        self.assertEqual(self.pairs(), "<s> ngắn\t2.5\nngắn tủn\t5\năn bún\t2\n")
        self.hub.pushes.clear()
        pulls = self.hub.pulls
        self.assertFalse(self.sync(NOW + 20))  # nothing new: nothing written, no reload
        self.assertEqual((self.hub.pushes, self.hub.pulls - pulls), ([], 1))
        self.assertIn("pairs from the phone: 3", self.said[-1])

    def test_a_fix_refused_on_the_phone_comes_as_one_more_pair(self):
        # The phone keeps "never fix teh" as the pair "!fix teh", which no text ever makes: it is
        # carried like any other, and goes when the phone forgets the word.
        self.hub.phone(("teh", 2, 0), ("!fix teh", 1000, 0), ("<s> teh", 2, 0))
        self.assertTrue(self.sync())
        self.assertEqual((self.read(), self.pairs()), ("teh\t2000\n", "!fix teh\t1000\n<s> teh\t2\n"))
        self.assertFalse(self.sync(NOW + 10))
        self.hub.phone(("teh", None, NOW + 20), ("!fix teh", None, NOW + 20), ("<s> teh", None, NOW + 20))
        self.sync(NOW + 30)
        self.assertEqual((self.read(), self.pairs()), ("", ""))

    def test_a_state_from_before_the_pairs_reads_them_from_the_start_once(self):
        self.hub.phone(("tủn", 2, 0), ("ngắn tủn", 2, 0))
        self.write("bún\t2000\n")
        self.sync()
        with open(self.state, encoding="utf-8") as f:
            old = json.load(f)
        del old["pairs"]  # what 1.2.2's xk-sync left: its cursor is past every pair
        os.remove(os.path.join(os.path.dirname(self.dict), "word-pairs.txt"))
        with open(self.state, "w", encoding="utf-8") as f:
            json.dump(old, f)
        self.hub.phone(("chè", 4, NOW + 5))
        self.assertTrue(self.sync(NOW + 10))
        self.assertEqual(self.pairs(), "ngắn tủn\t2\n")
        self.assertIn("chè\t4000\n", self.read())
        pulls = self.hub.pulls
        self.assertFalse(self.sync(NOW + 20))
        self.assertEqual(self.hub.pulls - pulls, 1)  # from then on the pairs ride on the words' pages

    def test_a_pairs_file_gone_missing_is_read_afresh(self):
        self.hub.phone(("tủn", 2, 0), ("ngắn tủn", 2, 0), ("<s> ngắn", 3, 0))
        self.write("bún\t2000\n")
        self.sync()
        os.remove(os.path.join(os.path.dirname(self.dict), "word-pairs.txt"))
        self.assertTrue(self.sync(NOW + 10))
        self.assertEqual(self.pairs(), "<s> ngắn\t3\nngắn tủn\t2\n")
        self.hub.phone(("ngắn tủn", None, NOW + 15), ("<s> ngắn", None, NOW + 15))
        self.assertTrue(self.sync(NOW + 20))
        self.assertEqual(self.pairs(), "")  # emptied by the hub, and known to be so
        os.remove(os.path.join(os.path.dirname(self.dict), "word-pairs.txt"))
        pulls = self.hub.pulls
        self.assertFalse(self.sync(NOW + 30))  # none held: nothing to read again
        self.assertEqual(self.hub.pulls - pulls, 1)

    def test_a_stale_pairs_file_read_afresh_loses_what_the_hub_deleted(self):
        self.hub.phone(("tủn", 2, 0), ("ngắn tủn", 2, 0))
        self.write("bún\t2000\n")
        self.sync()
        with open(self.state, encoding="utf-8") as f:
            old = json.load(f)
        del old["pairs"]
        with open(self.state, "w", encoding="utf-8") as f:
            json.dump(old, f)
        self.hub.phone(("ngắn tủn", None, NOW + 5))
        self.assertTrue(self.sync(NOW + 10))
        self.assertEqual(self.pairs(), "")

    def test_a_word_added_or_removed_here_goes_to_the_phone(self):
        self.write("bún\t2000\n")
        self.sync()
        self.write("bún\t2000\nchè\t4000\n")
        self.sync(NOW + 10)
        self.assertEqual(self.hub.live()["chè"], 4.0)
        self.write("chè\t4000\n")  # xk-dict remove bún
        self.sync(NOW + 20)
        self.assertNotIn("bún", self.hub.live())
        self.assertEqual(self.hub.rows["bún"][:2], [None, NOW + 20])

    def test_a_word_removed_or_changed_on_the_phone_goes_here(self):
        self.write("bún\t2000\nphở\t3000\n")
        self.sync()
        self.hub.phone(("phở", None, NOW + 5), ("bún", 2.7, NOW + 5))  # deleted, and the month's fade
        self.assertTrue(self.sync(NOW + 10))
        self.assertEqual(self.read(), "bún\t2700\n")

    def test_nothing_changed_sends_nothing_and_writes_nothing(self):
        self.hub.phone(("phở", 2.71828, 0))
        self.write("bún\t2000\n")
        self.sync()
        self.hub.pushes.clear()
        self.assertFalse(self.sync(NOW + 10))  # 2718 on the laptop is still the phone's 2.71828
        self.assertEqual(self.hub.pushes, [])

    def test_an_hour_with_nothing_new_leaves_the_state_file_alone(self):
        # It was written again, and flushed to the disk, every hour: every word the owner has.
        self.hub.phone(("phở", 2.71828, 0), ("ăn phở", 2, 0))
        self.write("bún\t2000\n")
        self.sync()
        files = [self.state, self.dict, os.path.join(os.path.dirname(self.dict), "word-pairs.txt")]
        before = [(os.stat(f).st_ino, os.stat(f).st_mtime_ns) for f in files]
        self.sync(NOW + 10)
        self.assertEqual([(os.stat(f).st_ino, os.stat(f).st_mtime_ns) for f in files], before)
        self.hub.phone(("xôi", None, NOW + 15))  # only the cursor moves: that is kept
        self.sync(NOW + 20)
        with open(self.state, encoding="utf-8") as f:
            self.assertEqual(json.load(f)["cursor"], self.hub.seq)

    def test_a_file_saved_by_hand_during_the_sync_is_not_written_over(self):
        self.write("bún\t2000\n")
        self.sync()
        self.hub.phone(("phở", 3, NOW + 5))
        pull = self.hub.pull
        def saved_meanwhile(since):
            self.write("bún\t2000\nchè\t4000\n")  # an editor saves while the hub answers
            return pull(since)
        self.hub.pull = saved_meanwhile
        with self.assertRaises(xk_sync.Problem):
            self.sync(NOW + 10)
        self.assertEqual(self.read(), "bún\t2000\nchè\t4000\n")
        self.hub.pull = pull
        self.sync(NOW + 20)
        self.assertEqual(self.read(), "bún\t2000\nchè\t4000\nphở\t3000\n")
        self.assertEqual(self.hub.live(), {"bún": 2.0, "chè": 4.0, "phở": 3})

    def test_both_sides_changing_one_word_keep_the_larger(self):
        self.write("phở\t3000\n")
        self.sync()
        self.hub.phone(("phở", 7, NOW + 5))
        self.write("phở\t5000\n")
        self.sync(NOW + 10)
        self.assertEqual(self.read(), "phở\t7000\n")
        self.assertEqual(self.hub.live()["phở"], 7)

    def test_a_deletion_beats_an_older_count_and_loses_to_a_newer_one(self):
        self.write("phở\t3000\nbún\t2000\n")
        self.sync()
        self.hub.phone(("phở", None, NOW + 5), ("bún", None, NOW + 50))
        self.write("phở\t4000\nbún\t6000\n")  # changed here before hearing of either deletion
        self.sync(NOW + 10)
        self.assertEqual(self.read(), "phở\t4000\n")

    def test_a_missing_file_is_lost_not_emptied(self):
        self.write("bún\t2000\n")
        self.sync()
        os.remove(self.dict)
        self.sync(NOW + 10)
        self.assertEqual(self.hub.live(), {"bún": 2.0})
        self.assertEqual(self.read(), "bún\t2000\n")

    def test_an_empty_file_is_lost_too_and_deletes_nothing(self):
        # A power cut while the file was being rewritten leaves it empty, or with its first lines
        # only. That used to send every word as deleted, on every device.
        self.write("".join(f"từ{i}\t2000\n" for i in range(30)))
        self.sync()
        for left in ("", "\n", "# my words\ntừ mới\t9000\n"):
            self.write(left)
            self.hub.pushes.clear()
            self.sync(NOW + 10)
            self.assertEqual(self.hub.pushes, [])
            self.assertEqual(len(self.hub.live()), 30)
            self.assertIn("từ7\t2000\n", self.read())  # the words come back
            self.assertTrue(self.read().startswith(left))
        self.assertIn("--clear-all", self.said[-2])

    def test_a_file_that_doesnt_read_changes_nothing(self):
        self.write("bún\t2000\nphở\t3000\n")
        self.sync()
        with open(self.dict, "wb") as f:
            f.write("bún\t2000\n".encode("latin-1") + b"ph\xe1\t3000\n")  # Latin-1, edited by hand
        before = self.raw(self.dict)
        self.hub.phone(("chè", 4, NOW + 5))
        self.hub.pushes.clear()
        with self.assertRaises(xk_sync.Problem):
            self.sync(NOW + 10)
        self.assertEqual((self.hub.pushes, self.raw(self.dict)), ([], before))
        self.assertEqual(self.hub.live(), {"bún": 2.0, "phở": 3.0, "chè": 4})

    def test_a_round_deleting_too_many_is_refused_unless_allowed(self):
        self.write("".join(f"từ{i}\t2000\n" for i in range(100)))
        self.sync()
        state = self.raw(self.state)
        self.write("".join(f"từ{i}\t2000\n" for i in range(74)))  # 26 gone: more than 20, more than a quarter
        self.hub.pushes.clear()
        self.hub.allowed.clear()
        with self.assertRaises(xk_sync.Problem) as said:
            self.sync(NOW + 10)
        self.assertIn("26", str(said.exception))
        self.assertIn("--allow-deletions", str(said.exception))
        self.assertEqual((self.hub.pushes, self.raw(self.state), len(self.hub.live())), ([], state, 100))
        self.assertEqual(self.read().count("\n"), 74)  # nothing written either
        self.sync(NOW + 20, allow_deletions=True)
        self.assertEqual((len(self.hub.live()), self.hub.allowed), (74, [True]))
        self.write("".join(f"từ{i}\t2000\n" for i in range(54)))  # 20 of 74: a quarter is 18.5, but 20 may go
        self.sync(NOW + 30)
        self.assertEqual((len(self.hub.live()), self.hub.allowed[-1]), (54, False))
        self.write("".join(f"từ{i}\t2000\n" for i in range(33)))  # 21 of 54
        with self.assertRaises(xk_sync.Problem):
            self.sync(NOW + 40)

    def test_a_small_table_can_lose_a_few_words_by_hand(self):
        self.write("bún\t2000\nphở\t3000\nchè\t1000\n")
        self.sync()
        self.write("chè\t1000\n")  # two of three
        self.sync(NOW + 10)
        self.assertEqual(self.hub.live(), {"chè": 1.0})
        self.assertEqual(self.hub.allowed[-1], False)

    def test_clear_all_deletes_every_synced_word_here_and_everywhere(self):
        self.write("# my words\ntừ mới\t9000\n" + "".join(f"từ{i}\t2000\n" for i in range(40)))
        self.sync()
        self.hub.phone(("ăn phở", 2, 0))
        self.write("# my words\ntừ mới\t9000\n")  # emptying the words alone doesn't clear them: the flag does
        self.sync(NOW + 10)
        self.assertEqual(len(self.hub.live()), 41)
        self.sync(NOW + 20, clear_all=True)
        self.assertEqual(self.hub.live(), {"ăn phở": 2})  # the phone's pairs aren't the laptop's
        self.assertEqual(self.read(), "# my words\ntừ mới\t9000\n")
        self.assertEqual(self.hub.allowed[-1], True)
        self.hub.pushes.clear()
        self.assertFalse(self.sync(NOW + 30))  # and after it, nothing more to say
        self.assertEqual(self.hub.pushes, [])

    def test_a_cursor_from_before_a_purge_syncs_once_as_if_for_the_first_time(self):
        self.write("bún\t2000\nphở\t3000\n")
        self.sync()
        self.hub.phone(("phở", None, NOW + 5), ("chè", 4, NOW + 5))
        self.hub.purge()  # 90 days on: the deletion of phở is gone from the hub
        self.hub.phone(("cơm", 2, NOW + 6))
        self.write("bún\t2000\nphở\t3000\nxôi\t1000\n")
        self.assertTrue(self.sync(NOW + 10))
        # Only adds, at 0: phở, deleted that long ago, comes back, as on a phone that lost its words.
        self.assertEqual(self.hub.pushes[-1], [["bún", 2.0, 0], ["phở", 3.0, 0], ["xôi", 1.0, 0]])
        self.assertEqual(self.read(), "bún\t2000\nphở\t3000\nxôi\t1000\nchè\t4000\ncơm\t2000\n")
        self.assertTrue(any("first time" in line for line in self.said), self.said)
        self.hub.pushes.clear()
        self.assertFalse(self.sync(NOW + 20))  # and from there on, as before
        self.assertEqual(self.hub.pushes, [])

    def test_a_purge_answered_again_on_the_retry_stops_the_sync(self):
        self.write("bún\t2000\n")
        self.sync()
        hub = self.hub
        hub.check = lambda cursor: (_ for _ in ()).throw(xk_sync.Purged()) if cursor > 0 else None
        hub.phone = None
        for i in range(5):
            hub.rows[f"từ{i}"] = [1.0, NOW, 10 + i]  # pages of 2: the second page asks from a seq
        hub.seq = 20
        pulls = hub.pulls
        with self.assertRaises(xk_sync.Problem):
            self.sync(NOW + 10)
        self.assertEqual(hub.pulls - pulls, 3)  # the 410, then one first sync: its first page, and the 410

    def test_the_files_reach_the_disk_before_they_replace_the_old_ones(self):
        synced, real = [], os.fsync
        def fsync(fd):
            synced.append(os.readlink(f"/proc/self/fd/{fd}"))
            real(fd)
        xk_sync.os.fsync = fsync
        self.addCleanup(setattr, xk_sync.os, "fsync", real)
        self.hub.phone(("phở", 3, 0))
        self.write("bún\t2000\n")
        self.sync()
        folder, state = os.path.dirname(self.dict), os.path.dirname(self.state)
        self.assertEqual([os.path.dirname(p) if p.startswith(folder + "/.") or p.startswith(state + "/.") else p
                          for p in synced], [folder, folder, state, state])

    def test_phrases_capitals_and_other_lines_stay_as_they_are(self):
        self.write("# my words\ntừ mới\t9000\nHà\t5000\n\nbún\t2000\nnot a line\n")
        self.sync()
        self.assertEqual(self.hub.live(), {"bún": 2.0})
        self.hub.phone(("bún", None, NOW + 5), ("phở", 3, NOW + 5), ("Hà", 4, NOW + 5))
        self.sync(NOW + 10)
        self.assertEqual(self.read(), "# my words\ntừ mới\t9000\nHà\t5000\n\nnot a line\nphở\t3000\n")

    def test_a_dry_run_sends_and_writes_nothing(self):
        self.hub.phone(("phở", 3, 0))
        self.write("bún\t2000\n")
        self.assertFalse(self.sync(dry_run=True))
        self.assertEqual((self.read(), self.hub.pushes[1:]), ("bún\t2000\n", []))
        self.assertFalse(os.path.exists(self.state))
        self.assertIn("dry run", self.said[-1])
        self.hub.phone(("ngắn tủn", 2, 0))
        self.assertFalse(self.sync(dry_run=True))
        self.assertIsNone(self.pairs())
        self.assertIn("pairs from the phone: 1 (changed) (dry run", self.said[-1])

    def test_a_big_push_goes_in_parts_the_server_takes(self):
        changes = [[f"từ{i}", 1.0, NOW] for i in range(xk_sync.MAX_CHANGES + 3)]
        parts = list(xk_sync.chunks(changes))
        self.assertEqual([len(p) for p in parts], [xk_sync.MAX_CHANGES, 3])
        long = [["x" * 60, 1.0, NOW]] * 4000
        for part in xk_sync.chunks(long):
            self.assertLessEqual(len(json.dumps(part).encode()), xk_sync.MAX_PUSH_BYTES + len(part))

    def test_frequencies_and_counts(self):
        self.assertEqual((xk_sync.freq_of(9), xk_sync.freq_of(2.7), xk_sync.freq_of(0.0001)), (9000, 2700, 1))
        self.assertEqual((xk_sync.count_of(9000), xk_sync.count_of(0)), (9.0, 0.001))
        self.assertEqual(xk_sync.freq_of(1e9), 2**31 - 1)


class Config(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.secret = os.path.join(self.tmp.name, "password")
        with open(self.secret, "w") as f:
            f.write("made up\n")

    def tearDown(self):
        self.tmp.cleanup()

    def config(self, **doc):
        path = os.path.join(self.tmp.name, "sync.json")
        with open(path, "w") as f:
            json.dump({k: v for k, v in {"server": "https://hub.example/hub/", "user": "alex", "password_file": self.secret,
                                         **doc}.items() if v is not None}, f)
        return xk_sync.read_config(path)

    def test_a_whole_config_reads(self):
        self.assertEqual(self.config(), ("https://hub.example/hub", {"user": "alex", "password": "made up"}, [self.secret]))
        self.assertEqual(self.config(server="http://127.0.0.1:9/hub")[0], "http://127.0.0.1:9/hub")

    def test_a_device_login_is_used_when_its_file_is_there(self):
        token = "xrndev_1a2b3c4d_" + "A" * 43  # made up
        path = os.path.join(self.tmp.name, "token")
        self.assertEqual(self.config(token_file=path)[1], {"user": "alex", "password": "made up"})  # not there yet
        for text in (token + "\n", f"Authorization: Bearer {token}\n"):  # the token, or curl's header file
            with open(path, "w") as f:
                f.write(text)
            self.assertEqual(self.config(token_file=path)[1:], ({"token": token}, [path]))
        with open(path, "w") as f:
            f.write("not a token")
        with self.assertRaises(xk_sync.Problem):
            self.config(token_file=path)
        self.assertEqual(xk_sync.Hub("https://hub.example", token=token).auth, f"Bearer {token}")

    def test_without_a_password_file_the_login_comes_from_the_runtime_netrc(self):
        runtime = os.path.join(self.tmp.name, "run")
        os.makedirs(os.path.join(runtime, "xrn-secret"))
        with open(os.path.join(runtime, "xrn-secret", "hub.netrc"), "w") as f:
            f.write("machine hub.example login alex password made-up\n")
        os.chmod(os.path.join(runtime, "xrn-secret", "hub.netrc"), 0o600)
        old = os.environ.get("XDG_RUNTIME_DIR")
        os.environ["XDG_RUNTIME_DIR"] = runtime
        self.addCleanup(lambda: os.environ.__setitem__("XDG_RUNTIME_DIR", old) if old else os.environ.pop("XDG_RUNTIME_DIR"))
        self.assertEqual(self.config(password_file=None)[1], {"user": "alex", "password": "made-up"})
        with self.assertRaises(xk_sync.Problem):
            self.config(password_file=None, server="https://other.example/hub")  # no line for that host
        # "$XDG_RUNTIME_DIR" in a path reads as the shell would have it.
        with open(os.path.join(runtime, "pw"), "w") as f:
            f.write("from runtime")
        self.assertEqual(self.config(password_file="$XDG_RUNTIME_DIR/pw")[1]["password"], "from runtime")

    def test_plain_http_elsewhere_and_missing_parts_are_refused(self):
        for over in ({"server": "http://hub.example"}, {"server": ""}, {"user": ""}, {"user": "a:b"},
                     {"password_file": os.path.join(self.tmp.name, "none")}):
            with self.assertRaises(xk_sync.Problem, msg=over):
                self.config(**over)
        with self.assertRaises(xk_sync.Problem):
            xk_sync.read_config(os.path.join(self.tmp.name, "missing.json"))


class OverHttp(unittest.TestCase):
    """The command itself, against a stand-in hub on this machine that wants the login."""

    def test_only_an_allowed_sync_asks_the_hub_past_its_guard_and_its_answers_are_told_apart(self):
        bodies = []

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                self.send_response(410)  # a cursor from before the hub purged old deletions
                self.send_header("Content-Length", "0")
                self.end_headers()

            def do_POST(self):
                bodies.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
                self.send_response(409 if not bodies[-1].get("clearAll") else 200)
                body = b'{"from": 0, "seq": 1}'
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(srv.server_close)
        self.addCleanup(srv.shutdown)
        hub = xk_sync.Hub(f"http://127.0.0.1:{srv.server_address[1]}", "alex", "made up")
        with self.assertRaises(xk_sync.Problem) as said:
            hub.push(3, [["bún", None, NOW]])
        self.assertIn("--allow-deletions", str(said.exception))
        self.assertEqual(hub.push(3, [["bún", None, NOW]], True), {"from": 0, "seq": 1})
        with self.assertRaises(xk_sync.Purged):
            hub.pull(3)
        self.assertEqual(bodies, [{"base": 3, "changes": [["bún", None, NOW]]},
                                  {"base": 3, "changes": [["bún", None, NOW]], "clearAll": True}])

    def test_a_redirect_is_refused_and_the_login_goes_nowhere_else(self):
        got = []

        class Elsewhere(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                got.append(self.headers.get("Authorization"))
                body = b'{"seq": 0, "next": 0, "more": false, "words": []}'
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        class Redirects(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                self.send_response(302)
                self.send_header("Location", f"http://127.0.0.1:{other.server_address[1]}{self.path}")
                self.send_header("Content-Length", "0")
                self.end_headers()

        servers = [ThreadingHTTPServer(("127.0.0.1", 0), h) for h in (Elsewhere, Redirects)]
        other, first = servers
        for srv in servers:
            threading.Thread(target=srv.serve_forever, daemon=True).start()
            self.addCleanup(srv.server_close)
            self.addCleanup(srv.shutdown)
        with self.assertRaises(xk_sync.Problem) as said:
            xk_sync.Hub(f"http://127.0.0.1:{first.server_address[1]}", "alex", "made up").pull(0)
        self.assertIn("302", str(said.exception))
        self.assertEqual(got, [])

    def test_it_signs_in_syncs_and_keeps_its_state(self):
        hub = FakeHub()
        hub.phone(("phở", 3, 0))
        login = "Basic " + base64.b64encode(b"alex:made up").decode()
        requests = []

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def answer(self, doc):
                requests.append(self.path)
                if self.headers.get("Authorization") != login:
                    self.send_response(401)
                    self.end_headers()
                    return
                body = json.dumps(doc()).encode()
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                since = int(self.path.partition("since=")[2] or 0)
                self.answer(lambda: hub.pull(since))

            def do_POST(self):
                doc = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                self.answer(lambda: hub.push(doc["base"], doc["changes"]))

        srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(srv.server_close)
        self.addCleanup(srv.shutdown)
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, XDG_CONFIG_HOME=os.path.join(tmp, "config"), XDG_DATA_HOME=os.path.join(tmp, "data"),
                       XDG_STATE_HOME=os.path.join(tmp, "state"), PATH="/nonexistent")  # no fcitx5-remote to call
            os.makedirs(os.path.join(tmp, "config", "xrnkey"))
            with open(os.path.join(tmp, "secret"), "w") as f:
                f.write("made up")
            config = {"server": f"http://127.0.0.1:{srv.server_address[1]}/hub", "user": "alex",
                      "password_file": os.path.join(tmp, "secret")}
            with open(os.path.join(tmp, "config", "xrnkey", "sync.json"), "w") as f:
                json.dump(config, f)
            run = lambda: subprocess.run([sys.executable, SCRIPT], env=env, capture_output=True, text=True)
            first = run()
            self.assertEqual(first.returncode, 0, first.stderr)
            with open(os.path.join(tmp, "data", "xrnkey", "user-dict.txt"), encoding="utf-8") as f:
                self.assertEqual(f.read(), "phở\t3000\n")
            with open(os.path.join(tmp, "state", "xrnkey", "words-sync.json"), encoding="utf-8") as f:
                self.assertEqual(json.load(f), {"cursor": 1, "words": {"phở": [3, 3000]},
                                            "pairs": {"since": 1, "held": 0}})
            config["password_file"] = os.path.join(tmp, "config", "xrnkey", "sync.json")  # the wrong password
            with open(os.path.join(tmp, "config", "xrnkey", "sync.json"), "w") as f:
                json.dump(config, f)
            refused = run()
            self.assertEqual(refused.returncode, 1)
            self.assertIn("refused the login", refused.stderr)
            # Refused once, it doesn't ask again (each try counts toward the hub's lockout) until the
            # login changes.
            asked = len(requests)
            again = run()
            self.assertEqual((again.returncode, len(requests)), (1, asked))
            self.assertIn("sign in again", again.stderr)
            config["password_file"] = os.path.join(tmp, "secret")
            with open(os.path.join(tmp, "config", "xrnkey", "sync.json"), "w") as f:
                json.dump(config, f)
            self.assertEqual(run().returncode, 0)
            self.assertGreater(len(requests), asked)


class Timer(unittest.TestCase):
    def test_it_goes_by_the_clock_so_there_is_always_a_next_run(self):
        """One that counts from boot and from its own last run has no next run once that chain breaks."""
        with open(os.path.join(HERE, "xk-sync.timer"), encoding="utf-8") as f:
            settings = dict(line.strip().split("=", 1) for line in f if "=" in line)
        self.assertEqual(settings.get("OnCalendar"), "hourly")
        self.assertEqual(settings.get("Persistent"), "true")  # an hour slept through is made up for
        self.assertFalse({"OnBootSec", "OnUnitActiveSec"} & set(settings))


if __name__ == "__main__":
    unittest.main()
