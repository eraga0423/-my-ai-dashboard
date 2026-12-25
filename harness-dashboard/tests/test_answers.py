"""Exercise the dashboard service with the queue's temporary worker fixture."""
import fcntl
import json
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

base = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(base / "backend"), str(base.parent / "harness-queue/tests")]
import test_switch
from app.harness_service import HarnessService, HarnessError


class AnswerTest(unittest.TestCase):
    def setUp(self):
        fixture = test_switch.QueueTest()
        fixture.setUp()
        self.addCleanup(fixture.doCleanups)
        self.fixture = fixture
        self.service = HarnessService(SimpleNamespace(
            harness_root=fixture.root, workspace_root=fixture.root / "workspace"))
        fixture.plan("a", 1, "WAITING_FOR_ANSWERS", ["q"])
        fixture.cli("tick")

    def test_submit_pending_and_applied(self):
        f = self.fixture
        with (f.root / "runs/a/supervisor.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            text = "--пример ответа\nв две строки"
            submitted = self.service.answer_question("a", "q", text)
            self.assertTrue(submitted["pending"])
            self.assertNotIn(text, submitted["output"])
            self.assertEqual(self.service.list_tasks()["tasks"][0]["questions_count"], 0)
            q = self.service.get_task_detail("a")["questions"][0]
            self.assertTrue(q["pending"])
            self.assertFalse(q["answered"])
            self.assertEqual(q["answer_data"]["answer"], text)
            with self.assertRaises(HarnessError) as err:
                self.service.answer_question("a", "q", "different")
            self.assertEqual(err.exception.status_code, 409)
        f.cli("--task-id", "a", "apply-answers")
        q = self.service.get_task_detail("a")["questions"][0]
        self.assertFalse(q["pending"])
        self.assertTrue(q["answered"])
        self.assertEqual(q["answer_data"]["answer"], text)

    def test_immediate_answer_and_duplicate(self):
        res = self.service.answer_question("a", "q", "example")
        self.assertFalse(res["pending"])
        self.assertEqual(self.fixture.state("a")["status"], "CONTINUE")
        with self.assertRaises(HarnessError) as err:
            self.service.answer_question("a", "q", "other")
        self.assertEqual(err.exception.status_code, 409)

    def test_runners_status_and_switching(self):
        status = self.service.get_runners_status()
        self.assertEqual(status["default_runner"], "codex")
        self.assertEqual({r["id"] for r in status["runners"]}, {"codex", "claude"})

        updated = self.service.set_default_runner("claude", "opus", "medium")
        self.assertEqual(updated["default_runner"], "claude")
        self.assertEqual(updated["default_model"]["claude"], "opus")
        self.assertEqual(updated["default_effort"]["claude"], "medium")

        tasks = self.service.list_tasks()["tasks"]
        by_id = {t["id"]: t for t in tasks}
        self.assertEqual(by_id["a"]["runner"], "claude")
        self.assertEqual(by_id["a"]["model"], "opus")
        self.assertEqual(by_id["a"]["effort"], "medium")

        detail = self.service.set_task_runner("a", "codex", None)
        self.assertEqual(detail["runner"], "codex")
        self.assertEqual(detail["configured_runner"], "codex")

    def test_resolve_approval_and_resume_paused(self):
        f = self.fixture
        f.plan("b", 1, "WAITING_FOR_APPROVAL", approval=True)
        f.cli("--task-id", "b", "run")
        self.assertEqual(f.state("b")["status"], "WAITING_FOR_APPROVAL")
        with self.assertRaises(HarnessError) as err:
            self.service.resolve_approval("b", "   ")
        self.assertEqual(err.exception.status_code, 400)
        res = self.service.resolve_approval("b", "Продолжай без PostGIS")
        self.assertTrue(res["ok"])
        self.assertEqual(f.state("b")["status"], "CONTINUE")
        self.assertEqual(f.state("b")["approval_requests"], [])

        # Simulate legacy ITERATION_LIMIT and resume via dashboard service
        f.plan("b", 2, "READY_FOR_REVIEW")
        f.cli("--task-id", "b", "run")
        state_path = f.root / "runs/b/state.json"
        st = json.loads(state_path.read_text())
        st["status"] = "ITERATION_LIMIT"
        state_path.write_text(json.dumps(st))
        resumed = self.service.resume_paused("b", "Продолжить с текущей точки")
        self.assertTrue(resumed["ok"])
        self.assertEqual(f.state("b")["status"], "CONTINUE")
        self.assertIn("Продолжить с текущей точки", f.state("b")["operator_notes"][-1]["note"])

    def test_resolve_approval_rejects_empty_claims_and_marks_repeats(self):
        """20.12.2026: «Среда предоставлена» без доставки дважды закрыла согласование вхолостую."""
        f = self.fixture
        f.plan("z", 1, "WAITING_FOR_APPROVAL", approval=True)
        f.cli("--task-id", "z", "run")
        self.assertEqual(f.state("z")["status"], "WAITING_FOR_APPROVAL")
        generic = "Запрошенная среда и данные предоставлены. Продолжай выполнение и проверки."
        template = ("Предоставлено: <что именно>.\nГде: <путь или доступ>.\n"
                    "Как использовать: <команды или порядок>.\nПродолжай выполнение и проверки.")
        for bad in (generic, "Среда предоставлена", template):
            with self.assertRaises(HarnessError) as err:
                self.service.resolve_approval("z", bad)
            self.assertEqual(err.exception.status_code, 400)
        self.assertEqual(f.state("z")["status"], "WAITING_FOR_APPROVAL")
        self.assertFalse(f.state("z").get("approval_resolutions"))

        concrete = ("Предоставлено: снимок shared-modules и приложений.\nГде: ветка sync-20261220 в workspace.\n"
                    "Как использовать: git merge --no-ff sync-20261220.\nПродолжай выполнение и проверки.")
        self.assertTrue(self.service.resolve_approval("z", concrete)["ok"])
        self.assertEqual(f.state("z")["status"], "CONTINUE")

        # Агент снова просит то же — панель помечает запрос как повтор прошлого закрытия.
        f.plan("z", 2, "WAITING_FOR_APPROVAL", approval=True)
        f.cli("--task-id", "z", "run")
        detail = self.service.get_task_detail("z")
        self.assertEqual(detail["status"], "WAITING_FOR_APPROVAL")
        self.assertEqual(len(detail["approval_repeats"]), len(detail["approval_requests"]))
        self.assertEqual(detail["approval_repeats"][0]["iteration"], 1)
        self.assertIn("sync-20261220", detail["approval_repeats"][0]["note"])
        # Решение «без среды» — не утверждение о доставке, оно проходит.
        self.assertTrue(self.service.resolve_approval(
            "z", "Запрошенная среда/логи сейчас не предоставляются. Продолжай без этих проверок.")["ok"])


if __name__ == "__main__":
    unittest.main()
