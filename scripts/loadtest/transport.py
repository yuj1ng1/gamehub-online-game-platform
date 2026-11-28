"""真实 HTTPS/WSS 连接、入站节流和同房消息计时。"""

import asyncio
import json
import math
import ssl
import time
from collections import Counter, defaultdict
from statistics import fmean
from uuid import uuid4

import aiohttp

AUTH_INTERVAL = 6.25  # 单个真实来源保持在 10 次/分钟以下，并给同 IP 抖动留余量
HTTP_AVG_LIMIT = 200
HTTP_P95_LIMIT = 500
HTTP_MIN_SAMPLES = 100
WS_P95_LIMIT = 150


class RunError(Exception):
    """只输出安全的上下文和业务码，避免异常展开含凭证的握手 URL。"""


def latency(samples):
    if not samples:
        return {"samples": 0, "mean_ms": None, "p95_ms": None}
    ordered = sorted(samples)
    rank = math.ceil(len(ordered) * 0.95)
    return {
        "samples": len(ordered),
        "mean_ms": round(fmean(ordered), 3),
        "p95_ms": round(ordered[rank - 1], 3),
    }


class Evidence:
    def __init__(self):
        self.measuring = False
        self.sent = Counter()
        self.ws = defaultdict(list)
        self.actions = Counter()
        self.errors = Counter()
        self.disconnects = 0
        self.wire_failures = Counter()
        self.live_wss_samples = []
        self.active_room_samples = []
        self.playing_room_samples = []
        self.listed_room_samples = []

    def report_ws(self):
        metrics = {}
        for stream in ("stone", "chat", "stroke", "mines_public_progress"):
            summary = latency(self.ws[stream])
            threshold = None if stream == "mines_public_progress" else WS_P95_LIMIT
            metrics[stream] = {
                **summary,
                "sent": self.sent[stream],
                "unmatched": self.sent[stream] - summary["samples"],
                "p95_limit_ms": threshold,
                "passed": (
                    None if threshold is None
                    else bool(summary["samples"] and summary["p95_ms"] <= threshold)
                ),
            }
        immediate = latency(self.ws["stone"] + self.ws["chat"] + self.ws["stroke"])
        return {
            "immediate": {**immediate, "p95_limit_ms": WS_P95_LIMIT},
            "by_event": metrics,
            "unexpected_disconnects": self.disconnects,
            "transport_errors": dict(self.wire_failures),
            "business_errors": dict(self.errors),
            "accepted_workload_events": dict(self.actions),
        }


class Lane:
    """以实际绑定的源地址发请求。由代理填充 X-Real-IP，不设置转发头。"""

    def __init__(self, origin, address, insecure):
        self.origin = origin
        ssl_context = False if insecure else ssl.create_default_context()
        self.session = aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(
                limit=0,
                ssl=ssl_context,
                local_addr=(address, 0) if address else None,
            ),
            timeout=aiohttp.ClientTimeout(total=12, sock_connect=8),
            cookie_jar=aiohttp.DummyCookieJar(),
        )
        self.auth_lock = asyncio.Lock()
        self.next_auth = 0.0

    async def request(self, method, path, *, body=None, token=None, status=200, code=0):
        headers = {"Authorization": f"Bearer {token}"} if token else {}
        started = time.perf_counter()
        try:
            async with self.session.request(
                method,
                self.origin + path,
                json=body,
                headers=headers,
                allow_redirects=False,
            ) as response:
                http_status = response.status
                result = await response.json(content_type=None)
        except (aiohttp.ClientError, TimeoutError, ValueError) as exc:
            raise RunError(f"{method} {path} 请求失败（{type(exc).__name__}）") from None
        actual_code = result.get("code") if isinstance(result, dict) else None
        if actual_code != code or http_status != status:
            raise RunError(f"{method} {path} 返回 HTTP {http_status}、业务码 {actual_code}")
        return result.get("data"), (time.perf_counter() - started) * 1000

    async def enter(self, path, body, *, status=200, code=0):
        async with self.auth_lock:
            await asyncio.sleep(max(0, self.next_auth - time.monotonic()))
            try:
                return await self.request("POST", path, body=body, status=status, code=code)
            finally:
                self.next_auth = time.monotonic() + AUTH_INTERVAL


class Peer:
    """每个参与者有一条独立 WSS，接收任务持续消费并应用公开和本人快照。"""

    def __init__(self, lane, identity, evidence):
        self.lane = lane
        self.actor = identity["actorId"]
        self.token = identity["accessToken"]
        self.evidence = evidence
        self.socket = None
        self.reader = None
        self.heartbeat = None
        self.planned = False
        self.room = {}
        self.game = {}
        self.own_progress = {}
        self.seat_by_actor = {}
        self.changed = asyncio.Event()
        self.watchers = []
        self.pending = {}
        self.public_progress = {}
        self.first_pong = False
        self.commands = {}
        self.clock_offset_ms = 0
        self.observe_workload = False

    @property
    def live(self):
        return self.reader is not None and not self.reader.done() and not self.socket.closed

    def server_now_ms(self):
        return time.time_ns() // 1_000_000 + self.clock_offset_ms

    async def connect(self):
        ws_url = "wss://" + self.lane.origin.removeprefix("https://") + "/ws"
        self.planned = False
        self.first_pong = False
        try:
            self.socket = await asyncio.wait_for(
                self.lane.session.ws_connect(
                    ws_url + "?token=" + self.token,
                    origin=self.lane.origin,
                ),
                10,
            )
        except aiohttp.WSServerHandshakeError as exc:
            raise RunError(f"WSS 握手返回 HTTP {exc.status}") from None
        except (aiohttp.ClientError, TimeoutError) as exc:
            raise RunError(f"WSS 握手失败（{type(exc).__name__}）") from None
        self.reader = asyncio.create_task(self.read())
        try:
            await self.send("PING")
            await self.wait_state(lambda: self.first_pong, "心跳响应", timeout=8)
        except RunError:
            await self.close()
            raise
        self.heartbeat = asyncio.create_task(self.heartbeats())

    async def heartbeats(self):
        try:
            while self.live:
                await asyncio.sleep(15)
                if self.live:
                    await self.send("PING")
        except RunError:
            self.evidence.wire_failures["heartbeat_send"] += 1

    async def close(self):
        self.planned = True
        if self.heartbeat is not None:
            self.heartbeat.cancel()
            await asyncio.gather(self.heartbeat, return_exceptions=True)
        if self.socket is not None and not self.socket.closed:
            await self.socket.close()
        if self.reader is not None:
            await self.reader

    async def send(self, kind, data=None, *, request_id=None, measurement=None):
        if not self.live:
            raise RunError(f"WSS 已断开，无法执行 {kind}")
        req = request_id or uuid4().hex
        wire = {
            "v": 1,
            "type": kind,
            "reqId": req,
            "ts": time.time_ns() // 1_000_000,
            "data": data if data is not None else {},
        }
        if kind in ("GAME_CMD", "CHAT_SEND"):
            # 有界保存近期请求，用业务错误码定位具体压测动作。
            self.commands[req] = wire["data"].get("cmd", kind)
            if len(self.commands) > 128:
                del self.commands[next(iter(self.commands))]
        encoded = json.dumps(wire, ensure_ascii=False, separators=(",", ":"))
        if measurement and self.evidence.measuring:
            receiver, stream, key = measurement
            if len(receiver.pending) >= 512:
                del receiver.pending[next(iter(receiver.pending))]
            receiver.pending[key] = (stream, time.perf_counter())
            self.evidence.sent[stream] += 1
        try:
            await self.socket.send_str(encoded)
        except (aiohttp.ClientError, ConnectionError, RuntimeError) as exc:
            raise RunError(f"WSS 发送 {kind} 失败（{type(exc).__name__}）") from None
        return req

    async def wait_state(self, predicate, description, *, timeout=12):
        try:
            async with asyncio.timeout(timeout):
                while not predicate():
                    if not self.live:
                        raise RunError(f"等待{description}时 WSS 断开")
                    self.changed.clear()
                    await self.changed.wait()
        except TimeoutError:
            raise RunError(f"等待{description}超时") from None

    def watch(self, predicate):
        future = asyncio.get_running_loop().create_future()
        self.watchers.append((predicate, future))
        return future

    async def await_frame(self, future, description, *, timeout=10):
        try:
            return await asyncio.wait_for(future, timeout)
        except TimeoutError:
            raise RunError(f"等待{description}超时") from None
        finally:
            self.watchers = [(predicate, item) for predicate, item in self.watchers if item is not future]

    async def read(self):
        try:
            async for message in self.socket:
                arrived = time.perf_counter()
                if message.type == aiohttp.WSMsgType.ERROR:
                    raise RunError("WSS 接收异常")
                if message.type != aiohttp.WSMsgType.TEXT:
                    continue
                frame = json.loads(message.data)
                self.apply(frame, arrived)
        except (RunError, aiohttp.ClientError, ValueError, KeyError, TypeError) as exc:
            self.evidence.wire_failures[type(exc).__name__] += 1
        finally:
            self.changed.set()
            if not self.planned:
                self.evidence.disconnects += 1

    def apply(self, frame, arrived):
        kind = frame["type"]
        data = frame["data"] or {}
        sample_key = None
        if kind == "PONG":
            self.first_pong = True
            self.clock_offset_ms = data["serverTs"] - time.time_ns() // 1_000_000
        elif kind in ("ROOM_SNAPSHOT", "ROOM_UPDATED", "ROOM_STATE_CHANGED") and "roomCode" in data:
            self.room = data
            self.seat_by_actor = {seat["actorId"]: seat for seat in data["seats"]}
        elif (kind in ("ROOM_CLOSED", "ROOM_FORCE_DISMISSED") or data.get("reason") == "LEFT") and (
            data.get("roomInstanceId") == self.room.get("roomInstanceId")
        ):
            self.room = {}
            self.seat_by_actor = {}
        elif kind == "GAME_SNAPSHOT":
            data.pop("strokeStack", None)
            self.game = data
            if data["gameCode"] == "MINESWEEPER":
                self.own_progress = next(
                    (value for value in data["progress"] if value["actorId"] == self.actor), {},
                )
        elif kind == "GAME_EVENT":
            sample_key = self.apply_game_event(data)
            event = data["eventType"]
            if self.observe_workload and self.evidence.measuring:
                self.evidence.actions[event] += 1
            if event == "MINESWEEPER_PROGRESS":
                observations = self.public_progress.get(data["actorId"])
                if observations is not None:
                    observations[progress_key(data)] = arrived
        elif kind == "CHAT_MESSAGE":
            sample_key = ("chat", data.get("content"))
        elif kind == "ERROR_ACK":
            command = self.commands.pop(frame.get("reqId"), "控制指令")
            self.evidence.errors[f"{command}:{frame['code']}"] += 1

        if sample_key is not None:
            pending = self.pending.pop(sample_key, None)
            if pending:
                stream, started = pending
                self.evidence.ws[stream].append((arrived - started) * 1000)
        for predicate, future in self.watchers:
            if not future.done() and predicate(frame):
                future.set_result((data, arrived))
        self.changed.set()

    def apply_game_event(self, data):
        event = data["eventType"]
        if event == "STONE_PLACED":
            self.game.update(stepCount=data["stepNo"], currentTurnColor=data["nextTurnColor"])
            return ("stone", data["stepNo"])
        if event == "DRAW_STROKE_APPEND":
            return ("stroke", data["strokeId"], data["totalReceivedPoints"])
        if event in ("DRAW_ROUND_PICKING", "DRAW_ROUND_STARTED",
                     "DRAW_ROUND_SETTLED", "DRAW_WAITING_FOR_PLAYERS"):
            phases = {
                "DRAW_ROUND_PICKING": "PICKING_WORD",
                "DRAW_ROUND_STARTED": "DRAWING",
                "DRAW_ROUND_SETTLED": "SUB_SETTLING",
                "DRAW_WAITING_FOR_PLAYERS": "WAITING_FOR_PLAYERS",
            }
            self.game.update(data, phase=phases[event])
        elif event == "UNDERCOVER_STAGE_UPDATED":
            self.game["stage"] = data["stage"]
        elif event == "MINESWEEPER_CELLS_CHANGED" and self.game.get("myBoard"):
            cells = self.game["myBoard"]["cells"]
            for cell in data["changedCells"]:
                cells[cell["y"]][cell["x"]] = cell
            self.game["myBoard"]["firstRevealProtectionAvailable"] = data["firstRevealProtectionAvailable"]
            self.own_progress = data["progress"]
        elif event == "MINESWEEPER_PROGRESS" and data["actorId"] == self.actor:
            self.own_progress = data
        return None


def progress_key(data):
    """按同一选手的盘面摘要关联定向格子事件与公开进度，排除计时字段。"""
    return (
        data["revealedSafeCount"], data["remainingMines"], data["mineHits"], data["status"],
    )
