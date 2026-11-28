"""对独立、已获授权的聚玩环境运行 50 房 / 200 WSS 验证。"""

import argparse
import asyncio
import ipaddress
import json
import os
import sys
import time
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4

from games import DRAW_INTERVAL, DRAW_POINTS, GUESS_INTERVAL, MINE_INTERVAL, STONE_INTERVAL, GameRoom
from reporting import FORMAL_SECONDS, git_commit_sha, timestamp
from transport import (
    HTTP_AVG_LIMIT, HTTP_MIN_SAMPLES, HTTP_P95_LIMIT, WS_MIN_SAMPLES,
    Evidence, Lane, Peer, RunError, latency,
)

LAYOUT = (("GOMOKU", 15, 2), ("DRAW_GUESS", 15, 4), ("UNDERCOVER", 10, 5), ("MINESWEEPER", 10, 4))
ROOMS = sum(count for _, count, _ in LAYOUT)
PLAYERS = sum(count * seats for _, count, seats in LAYOUT)
SPECTATORS = 20
SESSIONS = PLAYERS + SPECTATORS
FULL_HTTP_METRICS = ("login_full", "rooms", "stats", "leaderboard")
FORMAL_WS_MIN_SAMPLES = 100


def note(message):
    print(message, file=sys.stderr, flush=True)


def guest(nickname):
    return {"nickname": nickname, "avatarCode": "avatar_01"}


def login_input(label):
    username = os.environ.get(f"JUWAN_LOADTEST_{label}_USERNAME")
    password = os.environ.get(f"JUWAN_LOADTEST_{label}_PASSWORD")
    if not username or not password:
        raise RunError(f"缺少 JUWAN_LOADTEST_{label}_USERNAME 或 JUWAN_LOADTEST_{label}_PASSWORD")
    return {"username": username, "password": password}


def capacity_room():
    return {"gameCode": "GOMOKU", "roomName": "容量验证", "maxPlayers": 2, "allowSpectate": True}


class Scenario:
    def __init__(self, args):
        self.started_at = timestamp()
        self.args = args
        self.lanes = [Lane(args.base_url, ip, args.insecure) for ip in args.source_ip or [None]]
        self.evidence = Evidence()
        self.peers = {}
        self.admitted = 0
        self.rooms = []
        self.capacity = {}
        self.http = {name: [] for name in (*FULL_HTTP_METRICS, "login_success")}
        self.duration = 0.0
        self.steady_started = None
        self.steady_ended = None
        self.finished = False
        self.cleanup_errors = 0
        self.suffix = uuid4().hex[:5]

    async def fill(self):
        stats = None
        if self.args.mode != "capacity":
            stats = login_input("STATS")
            self.login_probe = login_input("LOGIN")
            if stats["username"].lower() == self.login_probe["username"].lower():
                raise RunError("战绩账号和登录采样账号须为两个独立的普通账号")
            await self.login_once(self.lanes[0], retain_sample=False)

        async with asyncio.TaskGroup() as tasks:
            for i in range(SESSIONS):
                tasks.create_task(self.add_peer(i, stats if i == 0 else None))

        cursor = 0
        for game, count, seats in LAYOUT:
            for _ in range(count):
                players = [self.peers[i] for i in range(cursor, cursor + seats)]
                room = GameRoom(game, players, f"负载{self.suffix}{len(self.rooms):02d}")
                self.rooms.append(room)
                cursor += seats
        await self.rooms_step("setup")

        if self.args.mode != "load":
            idle = self.peers[PLAYERS]
            _, timing = await idle.lane.request(
                "POST", "/api/rooms", body=capacity_room(), token=idle.token, status=503, code=3001,
            )
            self.capacity["room_51"] = {"http_status": 503, "code": 3001, "ms": round(timing.elapsed_ms, 3)}
            note("第 51 房返回 3001")

        await self.rooms_step("start")
        async with asyncio.TaskGroup() as tasks:
            # 四类房间分别进入 6、6、4、4 个观战者。
            selected = self.rooms[:6] + self.rooms[15:21] + self.rooms[30:34] + self.rooms[40:44]
            for index, room in enumerate(selected, start=PLAYERS):
                tasks.create_task(room.spectate(self.peers[index]))

        await self.topology(retain_sample=False)
        note("已建立 50 个活跃房间和 200 条 WSS，20 名外部观战者已进入对局")

    async def add_peer(self, index, account):
        lane = self.lanes[index % len(self.lanes)]
        if account is not None:
            identity, _ = await lane.enter("/api/auth/login", account)
            if identity["role"] != "USER":
                raise RunError("战绩账号须为普通账号")
        else:
            identity, _ = await lane.enter("/api/auth/guest", guest(f"L{self.suffix}{index:03d}"))
        peer = Peer(lane, identity, self.evidence)
        self.peers[index] = peer
        await peer.connect()
        self.admitted += 1
        if self.admitted % 40 == 0:
            note(f"已入站 {self.admitted}/{SESSIONS} 个参与者")

    async def rooms_step(self, operation):
        pending = asyncio.Semaphore(12)

        async def update(room):
            async with pending:
                await getattr(room, operation)()

        async with asyncio.TaskGroup() as tasks:
            for room in self.rooms:
                tasks.create_task(update(room))

    async def topology(self, *, retain_sample):
        caller = self.peers[0]
        listed_rooms, timing = await caller.lane.request("GET", "/api/rooms", token=caller.token)
        # 大厅会省略结算中的房间，以房主连接看到的房间实例和席位计入仍活动的房间。
        present = [
            room.host.room for room in self.rooms if room.host.room.get("roomInstanceId") == room.instance
        ]
        expected = {room.code for room in self.rooms}
        seated = sum(len(room["seats"]) for room in present)
        spectators = sum(len(room["spectators"]) for room in present)
        sockets = sum(peer.live for peer in self.peers.values())
        playing = sum(room["state"] == "PLAYING" for room in present)
        if retain_sample:
            self.evidence.active_room_samples.append(len(present))
            self.evidence.live_wss_samples.append(sockets)
            self.evidence.playing_room_samples.append(playing)
            self.evidence.listed_room_samples.append(sum(room["roomCode"] in expected for room in listed_rooms))
            self.http["rooms"].append(timing)
        if len(present) != ROOMS or seated != PLAYERS or spectators != SPECTATORS or sockets != SESSIONS:
            raise RunError(
                f"拓扑变化（房间 {len(present)}、入座 {seated}、观战 {spectators}、WSS {sockets}）"
            )

    async def probe_capacity(self):
        lane = self.lanes[-1]
        _, timing = await lane.enter("/api/auth/guest", guest("容量探测"), status=503, code=3002)
        self.capacity["session_201"] = {"http_status": 503, "code": 3002, "ms": round(timing.elapsed_ms, 3)}

        room = self.rooms[0]
        peer = room.host
        observer = room.players[1]
        seat = peer.seat_by_actor[peer.actor]["seatNo"]
        match = peer.game["matchNo"]
        # 先等自己的入站采样配额，随后在同一个 10 秒窗口内核对宽限保留和原凭证恢复。
        await asyncio.sleep(max(0, lane.next_auth - time.monotonic()))

        def observed_offline(frame):
            data = frame["data"] or {}
            return (
                frame["type"] == "ROOM_PLAYER_OFFLINE" and data.get("actorId") == peer.actor
                and data.get("roomInstanceId") == room.instance and data.get("seatNo") == seat
                and data.get("graceDeadlineTs") is not None
            )

        started = time.perf_counter()
        try:
            async with asyncio.timeout(10):
                offline = observer.watch(observed_offline)
                await peer.close()
                await observer.await_frame(offline, "座位进入离线宽限期", timeout=5)
                await lane.enter("/api/auth/guest", guest("宽限探测"), status=503, code=3002)
                peer.room, peer.game, peer.seat_by_actor = {}, {}, {}
                await peer.connect()
                await peer.wait_state(
                    lambda: peer.room.get("roomInstanceId") == room.instance
                    and peer.room.get("state") == "PLAYING"
                    and peer.game.get("matchNo") == match
                    and peer.seat_by_actor.get(peer.actor, {}).get("seatNo") == seat
                    and peer.seat_by_actor[peer.actor]["connectionStatus"] == "ONLINE",
                    "原房间、对局和座位恢复",
                    timeout=5,
                )
        except TimeoutError:
            raise RunError("满额重连超过 10 秒") from None
        self.capacity["reconnect"] = {
            "offline_grace_observed": True,
            "new_guest_during_grace_code": 3002,
            "same_room_match_and_seat": True,
            "ms": round((time.perf_counter() - started) * 1000, 3),
            "limit_ms": 10000,
        }
        await self.topology(retain_sample=False)
        note("第 201 会话返回 3002，离线宽限仍保留名额且原座位恢复")

    async def steady(self):
        tasks = [asyncio.create_task(room.run()) for room in self.rooms]
        self.evidence.measuring = True
        self.steady_started = timestamp()
        started = time.monotonic()
        try:
            sampling = asyncio.create_task(self.sample_until(started + self.args.duration_sec))
            tasks.append(sampling)
            finished, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for task in finished:
                await task
                if task is not sampling:
                    raise RunError("房间负载提前结束")
            self.duration = time.monotonic() - started
            self.steady_ended = timestamp()
            self.evidence.measuring = False
            self.evidence.draining = True
            await asyncio.sleep(0.5)  # 只接收稳态末尾已发送的即时广播
            self.evidence.draining = False
            await self.topology(retain_sample=False)

            if self.args.success_login_samples:
                dropped = self.peers[SESSIONS - 1]
                if not await self.release(dropped):
                    raise RunError("未能释放成功登录采样所需名额")
                del self.peers[SESSIONS - 1]
                note("已腾出一个观战名额，开始成功登录延迟采样")
                for i in range(self.args.success_login_samples):
                    if sum(peer.live for peer in self.peers.values()) != SESSIONS - 1:
                        raise RunError("成功登录采样要求保留 199 条 WSS")
                    await self.login_once(self.lanes[i % len(self.lanes)], retain_sample=True)
                    failed = next((task for task in tasks[:-1] if task.done()), None)
                    if failed is not None:
                        await failed
                        raise RunError("成功登录采样期间有房间负载提前结束")
        finally:
            if self.steady_ended is None:
                self.steady_ended = timestamp()
                self.duration = time.monotonic() - started
            self.evidence.measuring = False
            self.evidence.draining = False
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)

    async def sample_until(self, deadline):
        caller = self.peers[0]
        tick = time.monotonic()
        while time.monotonic() < deadline:
            _, _, stats, board = await asyncio.gather(
                self.topology(retain_sample=True),
                self.sample_login_at_capacity(),
                caller.lane.request("GET", "/api/stats/me", token=caller.token),
                caller.lane.request("GET", "/api/leaderboards/GOMOKU", token=caller.token),
            )
            self.http["stats"].append(stats[1])
            self.http["leaderboard"].append(board[1])
            tick = max(tick + self.args.http_interval_sec, time.monotonic())
            await asyncio.sleep(max(0, min(tick, deadline) - time.monotonic()))

    async def sample_login_at_capacity(self):
        # 有效账号先经过密码校验。满 200 个名额时新账号应在会话分配处返回 3002。
        _, timing = await self.lanes[0].enter(
            "/api/auth/login", self.login_probe, status=503, code=3002,
        )
        self.http["login_full"].append(timing)

    async def login_once(self, lane, *, retain_sample):
        profile, timing = await lane.enter("/api/auth/login", self.login_probe)
        await lane.request("POST", "/api/auth/logout", token=profile["accessToken"])
        if profile["role"] != "USER":
            raise RunError("登录采样账号须为普通账号")
        if retain_sample:
            self.http["login_success"].append(timing)

    async def release(self, peer):
        peer.planned = True
        try:
            await peer.lane.request("POST", "/api/auth/logout", token=peer.token)
            return True
        except RunError:
            self.cleanup_errors += 1
            return False
        finally:
            await peer.close()

    async def close(self):
        pending = asyncio.Semaphore(20)

        async def logout(peer):
            async with pending:
                await self.release(peer)

        for peer in self.peers.values():
            peer.planned = True
        results = await asyncio.gather(*(
            logout(peer) for peer in self.peers.values()
        ), return_exceptions=True)
        self.cleanup_errors += sum(isinstance(result, BaseException) for result in results)
        await asyncio.gather(*(lane.session.close() for lane in self.lanes))

    def report(self):
        http = {}
        for metric, samples in self.http.items():
            summary = latency([sample.elapsed_ms for sample in samples])
            started_at = min((sample.started_at for sample in samples), default=None)
            ended_at = max((sample.ended_at for sample in samples), default=None)
            full = metric != "login_success"
            http[metric] = {
                **summary,
                "startedAtUtc": started_at,
                "endedAtUtc": ended_at,
                "expected_open_wss": SESSIONS if full else SESSIONS - 1,
                "expected_http_status": 503 if metric == "login_full" else 200,
                "expected_business_code": 3002 if metric == "login_full" else 0,
                "window_passed": bool(samples and self.steady_started and self.steady_ended and (
                    self.steady_started <= started_at < ended_at <= self.steady_ended if full
                    else self.steady_ended <= started_at < ended_at
                )),
                "mean_limit_ms": HTTP_AVG_LIMIT,
                "p95_limit_ms": HTTP_P95_LIMIT,
                "required_samples": HTTP_MIN_SAMPLES,
                "enough_samples": len(samples) >= HTTP_MIN_SAMPLES,
                "latency_passed": bool(
                    samples and summary["mean_ms"] <= HTTP_AVG_LIMIT and summary["p95_ms"] <= HTTP_P95_LIMIT
                ),
            }
        formal = self.args.mode != "capacity" and self.args.duration_sec >= FORMAL_SECONDS
        ws = self.evidence.report_ws(FORMAL_WS_MIN_SAMPLES if formal else WS_MIN_SAMPLES)
        topology = {
            "expected": {
                "rooms": ROOMS, "players": PLAYERS, "external_spectators": SPECTATORS, "wss": SESSIONS,
                "games": {game: {"rooms": count, "players_per_room": seats} for game, count, seats in LAYOUT},
            },
            "minimum_active_rooms": min(self.evidence.active_room_samples, default=None),
            "minimum_playing_rooms": min(self.evidence.playing_room_samples, default=None),
            "minimum_listed_rooms": min(self.evidence.listed_room_samples, default=None),
            "minimum_open_wss": min(self.evidence.live_wss_samples, default=None),
            "steady_samples": len(self.evidence.live_wss_samples),
        }
        capacity_ok = self.args.mode == "load" or len(self.capacity) == 3
        required_http = (*FULL_HTTP_METRICS, "login_success") if self.args.success_login_samples else FULL_HTTP_METRICS
        load_ok = self.args.mode == "capacity" or (
            topology["minimum_active_rooms"] == ROOMS
            and topology["minimum_open_wss"] == SESSIONS
            and all(http[name]["latency_passed"] and http[name]["window_passed"] for name in required_http)
            and ws["immediate"]["passed"] and ws["minesweeper_throttle"]["passed"]
            and ws["accepted_workload_events"].get("UNDERCOVER_VOTES_REVEALED", 0) > 0
            and (not formal or (
                self.duration >= FORMAL_SECONDS and all(result["enough_samples"] for result in http.values())
            ))
        )
        return {
            "gitCommitSha": self.args.git_commit_sha,
            "startedAtUtc": self.started_at,
            "endedAtUtc": timestamp(),
            "steadyStartedAtUtc": self.steady_started,
            "steadyEndedAtUtc": self.steady_ended,
            "parameters": {
                "mode": self.args.mode,
                "requested_duration_seconds": self.args.duration_sec,
                "observed_steady_seconds": round(self.duration, 3),
                "insecure": self.args.insecure,
                "source_address_count": len(self.lanes),
                "http_interval_seconds": self.args.http_interval_sec,
                "success_login_samples_requested": self.args.success_login_samples,
                "stone_interval_ms": round(STONE_INTERVAL * 1000),
                "draw_interval_ms": round(DRAW_INTERVAL * 1000),
                "draw_points_per_batch": DRAW_POINTS,
                "draw_guess_interval_ms": round(GUESS_INTERVAL * 1000),
                "mines_interval_ms": round(MINE_INTERVAL * 1000),
            },
            "topology": topology,
            "http": http,
            "ws": ws,
            "capacity": self.capacity,
            "cleanup_errors": self.cleanup_errors,
            "formal_duration_reached": self.duration >= FORMAL_SECONDS,
            "client_checks_passed": (
                self.finished and capacity_ok and load_ok and not ws["unexpected_disconnects"]
                and not ws["transport_errors"] and not ws["business_errors"] and not self.cleanup_errors
            ),
        }


async def execute(args):
    run = Scenario(args)
    error = None
    try:
        await run.fill()
        if args.mode != "load":
            await run.probe_capacity()
        if args.mode != "capacity":
            note(f"开始 {args.duration_sec} 秒稳态采样")
            await run.steady()
        run.finished = True
    except Exception as exc:
        while isinstance(exc, BaseExceptionGroup):
            exc = exc.exceptions[0]
        error = str(exc) if isinstance(exc, RunError) else type(exc).__name__
        note(f"运行失败：{error}")
    finally:
        await run.close()
    summary = run.report()
    if error:
        summary["failure"] = error
    return summary


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True, help="目标 HTTPS 源地址，例如 https://localhost")
    parser.add_argument("--duration-sec", type=int, default=FORMAL_SECONDS)
    parser.add_argument("--mode", choices=("both", "load", "capacity"), default="both")
    parser.add_argument("--insecure", action="store_true", help="仅用于自签名证书的本地实验")
    parser.add_argument(
        "--source-ip", type=ipaddress.ip_address, action="append",
        help="绑定客户端已配置的本机地址。可重复填写以代表不同真实来源",
    )
    parser.add_argument("--http-interval-sec", type=float, default=15)
    parser.add_argument("--success-login-samples", type=int, help="另留一个空位时采到的成功登录次数")
    parser.add_argument("--git-commit-sha", help="只部署脚本时提供受测版本的完整 Git SHA")
    parser.add_argument("--output", type=Path, help="可选 JSON 输出路径")
    args = parser.parse_args()
    try:
        url = urlsplit(args.base_url)
        hostname, port = url.hostname, url.port
    except ValueError:
        parser.error("--base-url 须为有效 HTTPS 源地址")
    if (url.scheme != "https" or not hostname or url.path not in ("", "/")
            or url.query or url.fragment or url.username or url.password or port == 0):
        parser.error("--base-url 须为 HTTPS 源地址，且不带凭据、路径或查询参数")
    args.base_url = args.base_url.rstrip("/")
    if args.duration_sec < 1 or not 6.5 <= args.http_interval_sec <= 60:
        parser.error("时长至少 1 秒，HTTP 采样间隔须在 6.5 至 60 秒之间")
    if args.success_login_samples is None:
        if args.mode == "capacity":
            args.success_login_samples = 0
        else:
            args.success_login_samples = HTTP_MIN_SAMPLES if args.duration_sec >= FORMAL_SECONDS else 1
    if args.success_login_samples < 0:
        parser.error("--success-login-samples 须为非负数")
    args.source_ip = [str(address) for address in args.source_ip or []]
    if len(set(args.source_ip)) != len(args.source_ip):
        parser.error("--source-ip 每个实际源地址仅能指定一次")
    try:
        args.git_commit_sha = git_commit_sha(args.git_commit_sha)
    except ValueError as exc:
        parser.error(str(exc))
    return args


def main():
    args = parse_args()
    result = asyncio.run(execute(args))
    output = json.dumps(result, ensure_ascii=False, indent=2)
    print(output)
    if args.output:
        args.output.write_text(output + "\n", encoding="utf-8")
    return 0 if result["client_checks_passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
