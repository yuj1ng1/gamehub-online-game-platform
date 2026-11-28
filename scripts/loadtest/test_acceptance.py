"""核对客户端与服务端压测报告的验收条件。"""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import patch

from reporting import git_commit_sha
from run import ROOMS, SESSIONS, Scenario, parse_args
from server_metrics import covers_window, joint_report
from transport import Broadcast, BroadcastEvidence, MinesweeperThrottle, RequestTiming


SHA = "a" * 40
START = "2026-11-28T01:00:00.000000Z"
END = "2026-11-28T01:30:00.000000Z"
BEFORE = "2026-11-28T00:59:59.999999Z"
AFTER = "2026-11-28T01:30:00.000001Z"


def progress(elapsed, remaining):
    return {
        "actorId": "player", "status": "RACING", "elapsedMs": elapsed,
        "revealedSafeCount": 0, "remainingMines": remaining, "mineHits": 0,
    }


def passing_mines(evidence):
    evidence.probe([progress(100, 9), progress(112, 8), progress(125, 7)], [progress(100, 9), progress(400, 7)])
    for index in range(11):
        evidence.progress("room", "match_1", progress(index * 300, 7))


class BroadcastTest(unittest.TestCase):
    def test_对端先到和续局不会错配(self):
        evidence = BroadcastEvidence()
        first = Broadcast("receiver", "room", "stroke", ("match_1", 1, 1), 1.0)
        next_round = Broadcast("receiver", "room", "stroke", ("match_2", 1, 1), 1.0)
        evidence.send("first", first)
        evidence.send("next", next_round)

        evidence.receive("receiver", "other_room", 7, "stroke", None, 1.002)
        evidence.receive("receiver", "room", 11, "stroke", None, 1.003)
        evidence.receive("sender", "room", 7, "stroke", "first", 1.004)
        evidence.receive("sender", "room", 11, "stroke", "next", 1.005)
        evidence.receive("receiver", "room", 11, "stroke", None, 1.006)

        _, metrics = evidence.report(required_samples=1)
        batches = metrics["stroke"]["by_match"]
        self.assertEqual([0, 1], [batch["matched"] for batch in batches])
        self.assertEqual([1.0, 0.0], [batch["unmatched_rate"] for batch in batches])
        self.assertFalse(metrics["stroke"]["passed"])


class ClientScoringTest(unittest.IsolatedAsyncioTestCase):
    async def test_即时广播发出千条仅匹配一条时客户端判失败(self):
        run = Scenario(SimpleNamespace(
            base_url="https://localhost", source_ip=[], insecure=True,
            mode="load", duration_sec=90, http_interval_sec=15, success_login_samples=1,
            git_commit_sha=SHA,
        ))
        self.addAsyncCleanup(run.close)
        run.finished = True
        run.steady_started, run.steady_ended = START, END
        run.evidence.active_room_samples.append(ROOMS)
        run.evidence.live_wss_samples.append(SESSIONS)
        run.evidence.actions["UNDERCOVER_VOTES_REVEALED"] = 1
        for name, samples in run.http.items():
            if name == "login_success":
                samples.append(RequestTiming(1, END, AFTER))
            else:
                samples.append(RequestTiming(1, START, END))
        passing_mines(run.evidence.mines)
        evidence = run.evidence.broadcasts
        for stream in ("chat", "stroke", "stone"):
            for index in range(10):
                self.send(evidence, stream, index, matched=True)
        self.assertTrue(run.report()["client_checks_passed"])

        # 一笔缺失即使仍达到最小样本数和 P95 门槛，也会判失败。
        self.send(evidence, "stroke", 10, matched=False)
        self.assertFalse(run.report()["client_checks_passed"])

        evidence = BroadcastEvidence()
        for stream in ("chat", "stone"):
            for index in range(10):
                self.send(evidence, stream, index, matched=True)
        for index in range(1000):
            self.send(evidence, "stroke", index, matched=index == 0)
        run.evidence.broadcasts = evidence
        report = run.report()
        stroke = report["ws"]["by_event"]["stroke"]
        self.assertEqual(
            (1000, 1, 999, 0.999),
            (stroke["sent"], stroke["matched"], stroke["unmatched"], stroke["unmatched_rate"]),
        )
        self.assertLess(stroke["p95_ms"], stroke["p95_limit_ms"])
        self.assertFalse(report["client_checks_passed"])

    @staticmethod
    def send(evidence, stream, seq, *, matched):
        req = f"{stream}_{seq}"
        evidence.send(req, Broadcast("receiver", "room", stream, ("match_1", None, None), 1.0))
        if matched:
            evidence.receive("sender", "room", seq, stream, req, 1.001)
            evidence.receive("receiver", "room", seq, stream, None, 1.002)


class MinesweeperTest(unittest.TestCase):
    def test_同局最小间隔且短突发合并(self):
        evidence = MinesweeperThrottle()
        passing_mines(evidence)
        evidence.progress("room", "match_2", progress(0, 9))
        result = evidence.report()
        self.assertEqual(12, result["public_progress_samples"])
        self.assertEqual(10, result["interval_samples"])
        self.assertEqual(300, result["minimum_interval_ms"])
        self.assertEqual(1, result["bursts_coalesced"])
        self.assertTrue(result["passed"])

        evidence.progress("room", "match_2", progress(299, 8))
        self.assertEqual(1, evidence.report()["intervals_below_limit"])
        self.assertFalse(evidence.report()["passed"])

    def test_没有合并末次更新时判失败(self):
        evidence = MinesweeperThrottle()
        passing_mines(evidence)
        evidence.probe([progress(100, 9), progress(112, 8), progress(125, 7)], [progress(100, 9), progress(400, 8)])
        result = evidence.report()
        self.assertEqual(2, result["bursts_within_limit"])
        self.assertEqual(1, result["bursts_coalesced"])
        self.assertFalse(result["passed"])


class GitCommitShaTest(unittest.TestCase):
    def test_浅层独立目录使用显式提交号(self):
        script = Path(Path.cwd().anchor) / "audit" / "reporting.py"
        argv = ["run.py", "--base-url", "https://localhost", "--git-commit-sha", SHA]
        with (
            patch("reporting.__file__", str(script)),
            patch.object(Path, "exists", return_value=False),
            patch("sys.argv", argv),
        ):
            self.assertEqual(SHA, parse_args().git_commit_sha)

    def test_读取最近的祖先仓库并拒绝不匹配的提交号(self):
        with TemporaryDirectory() as directory:
            parent = Path(directory).resolve()
            (parent / ".git").mkdir()
            root = parent / "worktree"
            root.mkdir()
            (root / ".git").touch()
            script = root / "bundle" / "scripts" / "loadtest" / "reporting.py"
            with (
                patch("reporting.__file__", str(script)),
                patch("reporting.subprocess.run", return_value=SimpleNamespace(stdout=SHA)) as rev_parse,
            ):
                self.assertEqual(SHA, git_commit_sha(None))
                with self.assertRaisesRegex(ValueError, "Git HEAD 与报告版本不一致"):
                    git_commit_sha("b" * 40)
                self.assertEqual(
                    ["git", "-C", str(root), "rev-parse", "--verify", "HEAD"],
                    rev_parse.call_args.args[0],
                )


class WindowTest(unittest.TestCase):
    def test_仅完全覆盖的有效UTC窗口可通过(self):
        self.assertTrue(covers_window(BEFORE, AFTER, START, END))
        self.assertTrue(covers_window(START, END, START, END))
        self.assertFalse(covers_window(BEFORE, "2026-11-28T01:01:00Z", START, END))
        self.assertFalse(covers_window(END, AFTER, START, END))
        self.assertFalse(covers_window(BEFORE, AFTER, END, START))
        self.assertFalse(covers_window(BEFORE, AFTER, START, START))
        self.assertFalse(covers_window(BEFORE, AFTER, "2026-11-28T01:00:00", END))
        self.assertFalse(covers_window(BEFORE, AFTER, None, END))

    def test_联合摘要要求同提交和两端通过(self):
        client = dict(gitCommitSha=SHA, steadyStartedAtUtc=START, steadyEndedAtUtc=END,
                      client_checks_passed=True, formal_duration_reached=True, parameters={"mode": "both"})
        server = dict(gitCommitSha=SHA, samplingStartedAtUtc=BEFORE, samplingEndedAtUtc=AFTER,
                      observed_checks_passed=True, formal_window=False)
        result = joint_report(client, server)
        self.assertTrue(result["joint_checks_passed"])
        self.assertFalse(result["formal_checks_passed"])
        self.assertTrue(joint_report(client, {**server, "formal_window": True})["formal_checks_passed"])
        self.assertFalse(joint_report(client, {**server, "gitCommitSha": "b" * 40})["joint_checks_passed"])
        self.assertFalse(joint_report(client, {**server, "observed_checks_passed": False})["joint_checks_passed"])


if __name__ == "__main__":
    unittest.main()
