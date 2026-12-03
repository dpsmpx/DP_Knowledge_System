"""Synthetic, local-only POLICY-34 acceptance tests."""
import copy
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from ksys.core.errors import KSError
from ksys.source.markdown import parse_document
from ksys.store.review_policy import (apply_policy_batch, load_request, preview_policy_batch,
                                      apply_registry_change, list_policy_grants,
                                      preview_registry_change)
from tests.helpers import TempKB


class ReviewPolicyTests(unittest.TestCase):
    def setUp(self):
        self.t = TempKB()
        self.addCleanup(self.t.close)
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.vault = Path(self.tmp.name)
        (self.vault / "approved").mkdir()
        self.request = {
            "policy": {"version": 1, "id": "local-claims", "revision": 1,
                       "enabled": True, "scope": "approved",
                       "predicates": ["causes"], "max_batch": 2},
            "selections": [self.source("approved/one.md", "Стресс приводит к бессоннице."),
                           self.source("approved/two.md", "Кофе вызывает усталость.")],
        }

    def source(self, name, sentence):
        data = (sentence + "\n").encode("utf-8")
        (self.vault / name).write_bytes(data)
        fragment = parse_document(name, data.decode()).fragments[0]
        return {"path": name, "sha256": hashlib.sha256(data).hexdigest(),
                "fragment_id": fragment.id}

    def preview(self, request=None):
        return preview_policy_batch(self.t.kb, self.vault,
                                    self.request if request is None else request)

    def test_preview_commit_and_replay_claim_only(self):
        kb = self.t.kb
        before = kb.ws.journal_path.read_bytes()
        first = self.preview()
        self.assertEqual(first, self.preview())
        self.assertTrue(first["read_only"])
        self.assertFalse(first["automatic"])
        self.assertEqual(before, kb.ws.journal_path.read_bytes())
        self.assertEqual([], kb.state.authoritative())
        with self.assertRaises(KSError):
            apply_policy_batch(kb, self.vault, self.request, first["preview_sha256"])
        result = apply_policy_batch(kb, self.vault, self.request,
                                    first["preview_sha256"], confirmed=True)
        self.assertEqual(2, result["count"])
        self.assertEqual(["batch_accept"], [e.op for e in kb.journal.entries()])
        self.assertEqual([], kb.journal.verify())
        for view in (kb, self.t.reopen()):
            self.assertEqual([], view.state.authoritative())
            self.assertEqual(2, len(view.state.claims()))
            for record in view.state.claims():
                self.assertEqual(first["policy_sha256"],
                                 record.provenance[0]["review_policy"]["sha256"])
        with self.assertRaises(KSError):
            apply_policy_batch(kb, self.vault, self.request,
                               first["preview_sha256"], confirmed=True)

    def test_disabled_out_of_scope_stale_invalid_and_duplicate_fail_closed(self):
        before = self.t.kb.ws.journal_path.read_bytes()
        cases = []
        for field, value in (("enabled", False), ("version", True), ("max_batch", 1),
                             ("scope", "elsewhere"), ("predicates", ["unknown"]),
                             ("predicates", ["has"]), ("revision", 0)):
            changed = copy.deepcopy(self.request)
            changed["policy"][field] = value
            cases.append(changed)
        for field, value in (("path", "../escape.md"), ("sha256", "0" * 64),
                             ("fragment_id", "f_" + "0" * 16)):
            changed = copy.deepcopy(self.request)
            changed["selections"][1][field] = value
            cases.append(changed)
        duplicate = copy.deepcopy(self.request)
        duplicate["selections"][1] = duplicate["selections"][0]
        cases.append(duplicate)
        for request in cases:
            with self.subTest(request=request), self.assertRaises(KSError):
                self.preview(request)
        self.assertEqual(before, self.t.kb.ws.journal_path.read_bytes())

    def test_revision_and_source_changes_invalidate_confirmation(self):
        token = self.preview()["preview_sha256"]
        self.request["policy"]["revision"] += 1
        with self.assertRaises(KSError):
            apply_policy_batch(self.t.kb, self.vault, self.request, token, confirmed=True)
        self.request["policy"]["revision"] -= 1
        path = self.vault / "approved/two.md"
        path.write_bytes(path.read_bytes() + b"\n")
        with self.assertRaises(KSError):
            apply_policy_batch(self.t.kb, self.vault, self.request, token, confirmed=True)
        self.assertEqual([], self.t.kb.journal.entries())

    def test_symlink_and_duplicate_json_key(self):
        source = self.vault / "approved/two.md"
        actual = self.vault / "outside.md"
        actual.write_bytes(source.read_bytes())
        source.unlink()
        try:
            source.symlink_to(actual)
        except (OSError, NotImplementedError):
            self.skipTest("symlinks unavailable")
        with self.assertRaises(KSError):
            self.preview()
        request = self.vault / "request.json"
        request.write_text('{"policy": {}, "policy": {}}', encoding="utf-8")
        with self.assertRaises(KSError):
            load_request(request)
        self.assertEqual([], self.t.kb.journal.entries())


    def registry_change(self, kb, op, **kwargs):
        report = preview_registry_change(kb, op, **kwargs)
        return apply_registry_change(kb, op, report["preview_sha256"], confirmed=True, **kwargs)

    def test_registered_grant_replay_revoke_and_revision(self):
        kb = self.t.kb
        policy = self.request["policy"]
        kwargs = {"policy": policy, "vault": self.vault}
        grant_preview = preview_registry_change(kb, "policy_grant", **kwargs)
        self.assertEqual([], list_policy_grants(kb)["policies"])
        self.assertEqual([], kb.journal.entries())
        with self.assertRaises(KSError):
            apply_registry_change(kb, "policy_grant", grant_preview["preview_sha256"], **kwargs)
        grant = self.registry_change(kb, "policy_grant", **kwargs)
        registered = {"policy_id": policy["id"], "selections": self.request["selections"]}
        with self.assertRaises(KSError):
            self.preview()  # registered ID cannot be substituted by local JSON
        fresh = self.t.reopen()
        report = preview_policy_batch(fresh, self.vault, registered)
        self.assertEqual(grant["journal_id"], report["grant_id"])
        self.assertEqual(list_policy_grants(kb), list_policy_grants(fresh))
        self.registry_change(kb, "policy_revoke", policy_id=policy["id"])
        with self.assertRaises(KSError):
            apply_policy_batch(fresh, self.vault, registered, report["preview_sha256"], confirmed=True)
        fresh = self.t.reopen()
        with self.assertRaises(KSError):
            preview_policy_batch(fresh, self.vault, registered)
        with self.assertRaises(KSError):
            preview_registry_change(fresh, "policy_grant", **kwargs)
        revised = {**policy, "revision": 2}
        grant2 = self.registry_change(fresh, "policy_grant", policy=revised, vault=self.vault)
        updated = preview_policy_batch(fresh, self.vault, registered)
        self.assertNotEqual(report["preview_sha256"], updated["preview_sha256"])
        self.assertEqual(grant2["journal_id"], updated["grant_id"])
        result = apply_policy_batch(fresh, self.vault, registered,
                                    updated["preview_sha256"], confirmed=True)
        self.assertEqual(2, result["count"])
        replay = self.t.reopen()
        self.assertEqual([], replay.state.diagnostics)
        self.assertEqual([], replay.state.authoritative())
        self.assertEqual(2, len(replay.state.claims()))
        for record in replay.state.claims():
            self.assertEqual(grant2["journal_id"],
                             record.provenance[0]["review_policy"]["grant_id"])
        self.assertEqual(["policy_grant", "policy_revoke", "policy_grant", "batch_accept"],
                         [e.op for e in replay.journal.entries()])

    def test_registry_stale_confirmation_and_vault_binding(self):
        kb = self.t.kb
        kwargs = {"policy": self.request["policy"], "vault": self.vault}
        stale = preview_registry_change(kb, "policy_grant", **kwargs)
        self.registry_change(kb, "policy_grant", **kwargs)
        with self.assertRaises(KSError):
            apply_registry_change(kb, "policy_grant", stale["preview_sha256"],
                                  confirmed=True, **kwargs)
        other = self.vault / "other"
        other.mkdir()
        (other / "approved").mkdir()
        request = {"policy_id": kwargs["policy"]["id"], "selections": self.request["selections"]}
        with self.assertRaises(KSError):
            preview_policy_batch(kb, other, request)
        with self.assertRaises(KSError):
            preview_registry_change(kb, "policy_grant",
                                    policy={**kwargs["policy"], "revision": 2}, vault=other)
        self.assertEqual(1, len(kb.journal.entries()))

    def test_invalid_registry_replay_fails_closed(self):
        kb = self.t.kb
        kb.journal.append("policy_revoke", {"version": 1, "policy_id": "missing", "grant_id": "fake"})
        reopened = self.t.reopen()
        self.assertTrue(reopened.state.diagnostics)
        with self.assertRaises(KSError):
            list_policy_grants(reopened)
        self.assertEqual({}, reopened.state.review_policies)
