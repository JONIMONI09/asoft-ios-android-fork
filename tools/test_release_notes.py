#!/usr/bin/env python3
"""Unit tests for tools/generate_release_notes.py (Writer + Critic deterministic gate)."""

import os
import tempfile
import unittest

import generate_release_notes as grn


class ReleaseNotesTests(unittest.TestCase):
    def test_validator_rejects_vague_fluff(self):
        bad = "- Various improvements and minor fixes across the app."
        ok, issues = grn.validate_notes(bad)
        self.assertFalse(ok)
        self.assertTrue(any("fluff" in i.lower() for i in issues))

    def test_validator_rejects_empty_and_non_bullets(self):
        ok, _ = grn.validate_notes("Just a paragraph without bullets.")
        self.assertFalse(ok)
        ok2, _ = grn.validate_notes("")
        self.assertFalse(ok2)

    def test_validator_accepts_precise_grounded_bullets(self):
        good = (
            "- Hide all log entries in Logs when Enable logging is turned off.\n"
            "- Persist SHA-256-verified APK updates across reboots and post a blue install notification.\n"
            "- Require double-press Back on the home screen to exit the app."
        )
        ok, issues = grn.validate_notes(good)
        self.assertTrue(ok, f"Expected valid bullets, got issues: {issues}")

    def test_deterministic_notes_extracts_commit_bullets(self):
        commits = [
            (
                "Harden Dev-Mode-OFF guard enforcement",
                "- Add atomic CompatConfig.exitDevMode() restoring all 9 flags.\n"
                "- Fix isAffectedKgslGpu() to check !r.system.",
            )
        ]
        notes = grn.deterministic_notes(commits)
        self.assertIn("CompatConfig.exitDevMode()", notes)
        ok, issues = grn.validate_notes(notes)
        self.assertTrue(ok, f"Deterministic notes must always pass validation: {issues}")

    def test_build_whats_new_file_format(self):
        text = grn.build_whats_new_file("v0.1.7-advanced-42", "- Verified SHA-256 update checks.")
        self.assertTrue(text.startswith("What's New in v0.1.7-advanced-42\n\n- "))

    def test_repo_commits_generate_valid_output(self):
        repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        commits = grn.collect_commits(max_commits=5, cwd=repo_root)
        self.assertTrue(len(commits) > 0, "Expected at least 1 commit in repo")
        notes = grn.deterministic_notes(commits)
        ok, issues = grn.validate_notes(notes)
        self.assertTrue(ok, f"Repo deterministic notes failed gate: {issues}")


if __name__ == "__main__":
    unittest.main()
