#!/usr/bin/env python3
"""Aufgabe: Positiv- und Negativfälle des Push-Schutzes ausführen.
Ein-/Ausgabe: temporäre synthetische Historien -> unittest-Ergebnis.
Nebenwirkungen: nur ein temporäres lokales Git-Repository, keine Netzwerkverbindung.
Nicht zuständig: Hooks aktivieren, echte Identitäten prüfen oder GitHub kontaktieren.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

HOOK = Path(__file__).resolve().parent / "hooks/pre-push"
PUBLIC = "https://github.com/Tequilaar/TUM-calendar-control-public.git"
SAFE = "fixture" + "@users.noreply.github.com"
OTHER = "fixture" + "@invalid.test"


class PushTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1",
                        GIT_AUTHOR_NAME="Fixture", GIT_COMMITTER_NAME="Fixture",
                        GIT_AUTHOR_EMAIL=SAFE, GIT_COMMITTER_EMAIL=SAFE)
        self.git("init", "-q", "-b", "next-test")
        self.base = self.commit("README.md", "Start")
        self.git("update-ref", "refs/remotes/public/main", self.base)

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env, text=True).strip()

    def commit(self, path, value):
        file = self.root / path
        file.parent.mkdir(exist_ok=True, parents=True)
        file.write_text(value)
        self.git("add", "--", path)
        self.git("commit", "-qm", "Synthetic")
        return self.git("rev-parse", "HEAD")

    def check(self, allowed, remote="public", url=PUBLIC, ref="next-test", base=None, extra=""):
        tip = self.git("rev-parse", "HEAD")
        line = f"HEAD {tip} refs/heads/{ref} {base or self.base}\n"
        result = subprocess.run([HOOK, remote, url], cwd=self.root, env=self.env, text=True,
                                input=line + extra, capture_output=True)
        self.assertEqual(0 if allowed else 1, result.returncode, result.stderr)
        if not allowed:
            self.assertIn("Push abgelehnt", result.stderr)

    def test_normal_and_new_branch(self):
        self.commit("src/a.kt", "Synthetic")
        self.check(True)
        self.check(True, base="0" * 40)

    def test_private_identity_in_intermediate_commit(self):
        self.env["GIT_AUTHOR_EMAIL"] = OTHER
        self.commit("src/a.kt", "Old")
        self.env["GIT_AUTHOR_EMAIL"] = SAFE
        self.commit("src/a.kt", "New")
        self.check(False)

    def test_committer(self):
        self.env["GIT_COMMITTER_EMAIL"] = OTHER
        self.commit("a", "Synthetic")
        self.check(False)

    def test_hidden_history(self):
        self.commit(".local-audit/plan.md", "Synthetic")
        self.git("rm", "-q", ".local-audit/plan.md")
        self.git("commit", "-qm", "Synthetic removal")
        self.check(False)

    def test_legacy_plan(self):
        self.commit("执行计划-合成.md", "Synthetic")
        self.check(False)

    def test_merge_from_archive(self):
        self.git("switch", "-q", "-c", "local/pre-plan-cleanup")
        self.commit("archive", "Synthetic")
        self.git("switch", "-q", "next-test")
        self.commit("current", "Current")
        self.git("merge", "-q", "--no-edit", "local/pre-plan-cleanup")
        self.check(False)

    def test_content(self):
        self.commit("notes", "refresh_token=" + "synthetic" * 2)
        self.check(False)

    def test_target(self):
        self.check(False, remote="origin")
        self.check(False, url="file:///synthetic")
        self.check(False, ref="main")
        self.check(False, extra=f"(delete) {'0' * 40} refs/heads/another {self.base}\n")
        self.git("branch", "-m", "main")
        self.check(False, ref="main")

    def test_unrelated_or_rewritten(self):
        self.git("switch", "-q", "-c", "temporary")
        other = self.commit("a", "Other")
        self.git("switch", "-q", "next-test")
        self.commit("b", "Current")
        self.check(False, base=other)


if __name__ == "__main__":
    unittest.main()
