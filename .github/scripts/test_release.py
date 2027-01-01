#!/usr/bin/env python3
"""The release notes and the Discord post start from the same previous release. Needs git, no network."""
import contextlib
import io
import os
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import changelog  # noqa: E402
import devlog  # noqa: E402


class PreviousRelease(unittest.TestCase):

    def setUp(self):
        self.before = os.getcwd()
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.addCleanup(os.chdir, self.before)
        os.chdir(folder.name)
        self.git("init", "-q")
        self.releases = []
        self.addCleanup(setattr, devlog, "gh", devlog.gh)
        devlog.gh = self.gh

    @staticmethod
    def git(*args):
        subprocess.check_call(("git", "-c", "user.name=t", "-c", "user.email=test@users.noreply.github.com", "-c", "commit.gpgsign=false",
                               "-c", "tag.gpgsign=false") + args)

    def merge(self, number):
        self.git("commit", "-q", "--allow-empty", "-m", "Change %d (#%d)" % (number, number))

    def release(self, tag, published=None):
        """Tags the newest commit; without a time the release is a draft."""
        self.git("tag", tag)
        self.releases.append({"tag_name": tag, "draft": published is None, "published_at": published})

    def gh(self, path):
        if "/releases?" in path:
            return self.releases
        if path.endswith("/files?per_page=100"):
            return [{"filename": "core/A.java"}]
        number = int(path.rsplit("/", 1)[1])
        return {"number": number, "title": "Change %d" % number, "merged_at": "x", "html_url": "u", "labels": []}

    def listed(self, tag):
        """The PR numbers in the release notes and in the Discord post."""
        env = {"RELEASE_VERSION": tag[1:], "RELEASE_REF": tag, "CHANGELOG_OUT": "notes.md", "PREVIOUS_TAG": "",
               "DEVLOG_MODE": "release", "DEVLOG_TAG": tag, "DRY_RUN": "1"}
        old = dict(os.environ)
        os.environ.update(env)
        post = io.StringIO()
        try:
            with contextlib.redirect_stdout(post):
                changelog.main()
                devlog.main()
        finally:
            os.environ.clear()
            os.environ.update(old)
        with open("notes.md", encoding="utf-8") as f:
            notes = f.read()
        return [[n for n in range(1, 400) if "[#%d]" % n in text] for text in (notes, post.getvalue())]

    def test_an_unpublished_draft_is_skipped(self):
        self.merge(1)
        self.release("v0.1.0", "2027-01-01")
        self.merge(2)
        self.release("v0.2.0-beta.1")
        self.merge(3)
        self.release("v0.2.0")
        self.assertEqual([[2, 3]] * 2, self.listed("v0.2.0"))

    def test_a_published_beta_counts_and_later_releases_do_not(self):
        self.merge(1)
        self.release("v0.2.0-beta.1", "2027-01-01")
        self.merge(2)
        self.release("v0.2.0", "2027-01-02")
        self.merge(3)
        self.release("v0.3.0", "2027-01-03")
        self.assertEqual([[2]] * 2, self.listed("v0.2.0"))

    def test_a_release_on_another_branch_is_skipped(self):
        self.merge(1)
        self.release("v0.1.0", "2027-01-01")
        self.git("checkout", "-q", "-b", "side")
        self.merge(2)
        self.release("v0.1.1", "2027-01-02")
        self.git("checkout", "-q", "-")
        self.merge(3)
        self.release("v0.2.0")
        self.assertEqual([[3]] * 2, self.listed("v0.2.0"))

    def test_the_first_release_has_no_list(self):
        self.merge(1)
        self.release("v0.1.0")
        self.assertEqual([[]] * 2, self.listed("v0.1.0"))

    def test_more_changes_than_one_api_page(self):
        self.merge(1)
        self.release("v0.1.0", "2027-01-01")
        for number in range(2, 302):
            self.merge(number)
        self.release("v0.2.0")
        self.assertEqual([list(range(2, 302))] * 2, self.listed("v0.2.0"))


if __name__ == "__main__":
    unittest.main()
