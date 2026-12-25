from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parent.parent / "backend"
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.config import Settings  # noqa: E402
from app.harness_service import HarnessError, HarnessService  # noqa: E402


class TestDashboardMergeRequests(unittest.TestCase):
    def _make_service(self, root: Path) -> HarnessService:
        (root / "tasks").mkdir(parents=True, exist_ok=True)
        (root / "runs" / "demo-mr").mkdir(parents=True, exist_ok=True)
        (root / "scripts").mkdir(parents=True, exist_ok=True)
        (root / "tasks" / "demo-mr.md").write_text("# Demo MR Task\n", encoding="utf-8")
        (root / "tasks" / "demo-mr.json").write_text(
            json.dumps({
                "id": "demo-mr",
                "task_file": str(root / "tasks" / "demo-mr.md"),
                "workspace": str(root / "ws" / "demo-mr"),
                "profile": "generic",
                "created_at": "2026-12-20T05:00:00+00:00",
            }),
            encoding="utf-8",
        )
        (root / "runs" / "demo-mr" / "state.json").write_text(
            json.dumps({
                "task_id": "demo-mr",
                "status": "READY_FOR_REVIEW",
                "iteration": 3,
                "questions": {},
                "approval_requests": [],
                "history": [],
                "merge_requests": [
                    {
                        "repo": "geo-operations-platform",
                        "source_branch": "harness/demo-mr",
                        "target_branch": "dev",
                        "iid": 185,
                        "url": "https://gitlab.com/operation_server/geo-operations-platform/-/merge_requests/185",
                        "draft": True,
                        "status": "created",
                        "changed_files": 5,
                    }
                ],
                "mr_publish": {
                    "status": "published",
                    "trigger": "auto",
                    "count": 1,
                    "updated_at": "2026-12-20T06:00:00+00:00",
                    "error": None,
                },
            }),
            encoding="utf-8",
        )
        settings = Settings(
            harness_root=root,
            workspace_root=root / "ws",
            static_dir=root / "dist",
            secret_key="test-secret",
            username="admin",
            password_hash="unused",
            cookie_name="session",
            cookie_secure=False,
            token_ttl_seconds=3600,
            api_token=None,
            cors_origins=(),
        )
        return HarnessService(settings)

    def test_list_and_detail_expose_merge_requests(self):
        with tempfile.TemporaryDirectory() as td:
            svc = self._make_service(Path(td))
            listed = svc.list_tasks()
            self.assertEqual(len(listed["tasks"]), 1)
            task = listed["tasks"][0]
            self.assertEqual(len(task["merge_requests"]), 1)
            self.assertEqual(task["merge_requests"][0]["iid"], 185)
            self.assertEqual(task["mr_publish"]["status"], "published")

            detail = svc.get_task_detail("demo-mr")
            self.assertEqual(detail["merge_requests"][0]["url"],
                             "https://gitlab.com/operation_server/geo-operations-platform/-/merge_requests/185")
            self.assertEqual(detail["mr_publish"]["count"], 1)

    def test_publish_mr_invokes_supervisor(self):
        with tempfile.TemporaryDirectory() as td:
            svc = self._make_service(Path(td))

            class _FakeProc:
                returncode = 0
                stdout = "MR PUBLISH: ok\n"
                stderr = ""

            with patch("app.harness_service.subprocess.run", return_value=_FakeProc()) as mocked:
                res = svc.publish_mr("demo-mr")
                self.assertTrue(res["ok"])
                self.assertEqual(res["action"], "publish_mr")
                self.assertEqual(len(res["merge_requests"]), 1)
                cmd = mocked.call_args[0][0]
                self.assertIn("publish-mr", cmd)
                self.assertIn("demo-mr", cmd)

    def test_read_report_for_download_validates_and_returns_full_markdown(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            svc = self._make_service(root)
            ws = root / "ws" / "demo-mr"
            report_path = ws / "tests" / "demo-harness-report.md"

            def fake_ro(cmd, timeout=15):
                class _Res:
                    returncode = 0
                    stdout = ""
                    stderr = ""
                res = _Res()
                if cmd[0] == "/usr/bin/find" and cmd[1].endswith("/tests"):
                    res.stdout = f"{report_path}\n"
                elif cmd[0] == "/bin/cat":
                    res.stdout = "# Full Report\n\nDetails here.\n"
                return res

            with patch.object(svc, "_run_agent_ro", side_effect=fake_ro):
                fname, content = svc.read_report_for_download("demo-mr", "tests/demo-harness-report.md")
                self.assertEqual(fname, "demo-harness-report.md")
                self.assertIn("# Full Report", content)

                with self.assertRaises(HarnessError):
                    svc.read_report_for_download("demo-mr", "../secrets.md")


if __name__ == "__main__":
    unittest.main()
