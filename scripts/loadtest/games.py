"""按服务端当前阶段发送正常玩法操作，不使用测试夹具。"""

import asyncio
import time
from uuid import uuid4

from transport import MINES_THROTTLE_MS, RunError

DRAW_INTERVAL = 0.04
GUESS_INTERVAL = 3.0
STONE_INTERVAL = 3.0
MINE_INTERVAL = 0.4
DRAW_POINTS = 5


class GameRoom:
    """执行建房、开局和结算后的续局，玩家与观战者共用真实房间。"""

    def __init__(self, game, players, name):
        self.game = game
        self.players = players
        self.host = players[0]
        self.by_actor = {player.actor: player for player in players}
        self.host.observe_workload = True
        if game == "MINESWEEPER":
            for index, player in enumerate(players):
                players[(index + 1) % len(players)].observed_mines_actors.add(player.actor)
        self.mine_throttle_probed = False
        self.name = name
        self.code = None
        self.instance = None

    def create_body(self):
        return {
            "gameCode": self.game,
            "roomName": self.name,
            "maxPlayers": len(self.players),
            "isPrivate": False,
            "allowSpectate": True,
        }

    async def setup(self):
        result, _ = await self.host.lane.request(
            "POST", "/api/rooms", body=self.create_body(), token=self.host.token,
        )
        self.code = result["roomCode"]
        self.instance = result["roomInstanceId"]
        if result["seatNo"] < 0:
            raise RunError(f"{self.game} 房主未能入座")
        for player in self.players[1:]:
            seat, _ = await player.lane.request(
                "POST", f"/api/rooms/{self.code}/join", body={}, token=player.token,
            )
            if seat["seatNo"] < 0 or seat["roomInstanceId"] != self.instance:
                raise RunError(f"{self.game} 玩家未进入预期座位")
        await asyncio.gather(*(
            player.send("ROOM_SYNC", {"roomCode": self.code}) for player in self.players
        ))
        await asyncio.gather(*(
            player.wait_state(
                lambda player=player: player.room.get("roomInstanceId") == self.instance
                and player.actor in player.seat_by_actor,
                f"{self.game} 入座快照",
            ) for player in self.players
        ))

    async def start(self):
        last_match = self.host.game.get("matchNo")
        await asyncio.gather(*(
            player.send("ROOM_READY_SET", {"ready": True}) for player in self.players[1:]
        ))
        await self.host.wait_state(lambda: self.host.room.get("state") == "READY", f"{self.game} 准备")
        await self.host.send("ROOM_START_GAME")
        await asyncio.gather(*(
            player.wait_state(
                lambda player=player: player.room.get("state") == "PLAYING"
                and bool(player.game.get("matchNo")) and player.game["matchNo"] != last_match,
                f"{self.game} 开局快照",
            ) for player in self.players
        ))

    async def spectate(self, spectator):
        result, _ = await spectator.lane.request(
            "POST", f"/api/rooms/{self.code}/spectate", body={}, token=spectator.token,
        )
        if result["seatNo"] != -1 or result["roomInstanceId"] != self.instance:
            raise RunError(f"{self.game} 外部观战进入失败")
        await spectator.send("ROOM_SYNC", {"roomCode": self.code})
        await spectator.wait_state(
            lambda: spectator.room.get("roomInstanceId") == self.instance
            and any(entry["actorId"] == spectator.actor for entry in spectator.room["spectators"]),
            f"{self.game} 观战快照",
        )
        await self.host.wait_state(
            lambda: any(entry["actorId"] == spectator.actor for entry in self.host.room["spectators"]),
            f"{self.game} 房主看到新观战者",
        )

    def playing(self, match):
        return self.host.room.get("state") == "PLAYING" and self.host.game.get("matchNo") == match

    async def run(self):
        drivers = {
            "GOMOKU": self.gomoku,
            "DRAW_GUESS": self.draw_guess,
            "UNDERCOVER": self.undercover,
            "MINESWEEPER": self.minesweeper,
        }
        while True:
            await drivers[self.game](self.host.game["matchNo"])
            await self.host.wait_state(
                lambda: self.host.room.get("state") == "SETTLING", f"{self.game} 结算",
            )
            await self.host.send("ROOM_RETURN_WAITING")
            await self.host.wait_state(
                lambda: self.host.room.get("state") in ("WAITING", "READY"), f"{self.game} 回到等待",
            )
            await self.start()

    async def gomoku(self, match):
        sequence = [(x, y) for x in range(5) for y in (0, 2)][:9]
        game = self.host.game
        while self.playing(match):
            await asyncio.sleep(STONE_INTERVAL)
            if not self.playing(match):
                return
            step = game["stepCount"]
            color = game["currentTurnColor"]
            if color is None:
                return
            actor = self.by_actor[game["blackActorId"] if color == "BLACK" else game["whiteActorId"]]
            receiver = next(peer for peer in self.players if peer is not actor)
            x, y = sequence[step]
            await actor.send(
                "GAME_CMD",
                {"cmd": "PLACE_STONE", "matchNo": match, "x": x, "y": y},
                measurement=(receiver, "stone"),
            )
            await self.host.wait_state(
                lambda: not self.playing(match) or game["stepCount"] > step, "五子棋落子",
            )
            if step % 2 == 0 and self.playing(match):
                await self.chat(actor, receiver)

    async def chat(self, sender, receiver):
        # 使用有随机后缀的文本，避开正常词库与敏感词。
        content = "load_" + uuid4().hex[:18]
        await sender.send(
            "CHAT_SEND", {"content": content}, measurement=(receiver, "chat"),
        )

    async def draw_guess(self, match):
        game = self.host.game
        while self.playing(match):
            phase = game["phase"]
            round_id = (game["roundNo"], game["subRoundNo"])
            same_round = lambda: (
                self.playing(match) and game["phase"] == phase
                and (game["roundNo"], game["subRoundNo"]) == round_id
            )
            context = {"matchNo": match, "roundNo": round_id[0], "subRoundNo": round_id[1]}
            if phase == "PICKING_WORD":
                drawer = self.by_actor[game["drawerActorId"]]
                await drawer.send("GAME_CMD", {"cmd": "DRAW_PICK_WORD", "index": 0, **context})
            elif phase == "DRAWING":
                drawer = self.by_actor[game["drawerActorId"]]
                await self.draw_batches(drawer, context, same_round)
            await self.host.wait_state(lambda: not same_round(), "画猜阶段切换", timeout=75)

    async def draw_batches(self, drawer, context, same_round):
        guessers = [player for player in self.players if player is not drawer]
        started = time.monotonic()
        next_batch = started
        next_guess = started + GUESS_INTERVAL
        batch = 0
        while same_round():
            await asyncio.sleep(max(0, next_batch - time.monotonic()))
            if not same_round() or self.host.game["deadlineTs"] - self.host.server_now_ms() < 90:
                return
            batch += 1
            base = (batch % 90) / 100
            stroke = (batch - 1) // 8 + 1
            payload = {
                "cmd": "DRAW_STROKE_APPEND",
                "strokeId": stroke,
                "points": [[round(base + offset * 0.005, 4), 0.5] for offset in range(DRAW_POINTS)],
                "tool": "PEN",
                "widthLevel": "M",
                "color": "#202020",
                **context,
            }
            await drawer.send(
                "GAME_CMD",
                payload,
                measurement=(guessers[0], "stroke"),
            )
            if time.monotonic() >= next_guess:
                await asyncio.gather(*(self.chat(guesser, drawer) for guesser in guessers))
                next_guess += GUESS_INTERVAL
            # 进程短暂停顿时丢弃积压时隙，避免恢复后瞬间突发。
            next_batch = max(next_batch + DRAW_INTERVAL, time.monotonic())

    async def undercover(self, match):
        while self.playing(match):
            stage = self.host.game["stage"]
            phase = stage["phase"]
            context = {"matchNo": match, "roundNo": stage["roundNo"], "phaseEpoch": stage["phaseEpoch"]}
            if phase in ("SPEAKING", "PK_SPEAKING"):
                await asyncio.sleep(0.8)
                if not self.playing(match) or self.host.game["stage"] is not stage:
                    continue
                speaker = next(
                    player for player in stage["players"] if player["seatNo"] == stage["currentSpeakerSeat"]
                )
                await self.by_actor[speaker["actorId"]].send(
                    "GAME_CMD", {"cmd": "SUBMIT_SPEECH", "content": "按顺序发言", **context},
                )
            elif phase in ("VOTING", "PK_VOTING"):
                await self.vote(stage, context)
                # 亮票前各次已投状态也会更新。等待阶段推进，避免向仍在处理的玩家重复发票。
                await self.host.wait_state(
                    lambda: not self.playing(match)
                    or self.host.game["stage"]["phaseEpoch"] != stage["phaseEpoch"],
                    "卧底投票阶段结束",
                    timeout=25,
                )
                continue
            await self.host.wait_state(
                lambda: not self.playing(match) or self.host.game["stage"] is not stage,
                "卧底阶段更新", timeout=52,
            )

    async def vote(self, stage, context):
        alive = [player["actorId"] for player in stage["players"] if player["alive"]]
        candidates = stage["pkCandidateActorIds"] or alive
        voted = {player["actorId"] for player in stage["players"] if player["voted"]}
        await asyncio.gather(*(
            self.by_actor[actor].send(
                "GAME_CMD",
                {
                    "cmd": "SUBMIT_VOTE",
                    "targetActorId": next((candidate for candidate in candidates if candidate != actor), None),
                    **context,
                },
            ) for actor in stage["eligibleVoterActorIds"] if actor not in voted
        ))

    async def minesweeper(self, match):
        async with asyncio.TaskGroup() as tasks:
            for index, player in enumerate(self.players):
                receiver = self.players[(index + 1) % len(self.players)]
                tasks.create_task(self.mine_player(player, receiver, match, index))

    async def mine_player(self, player, receiver, match, index):
        await asyncio.sleep(index * MINE_INTERVAL / len(self.players))
        if index == 0 and player.evidence.measuring and not self.mine_throttle_probed:
            self.mine_throttle_probed = True
            await self.probe_mine_throttle(player, receiver, match)
        turn = 0
        while self.playing(match):
            now = player.server_now_ms()
            progress = player.own_progress
            if (progress.get("status") != "RACING" or progress.get("freezeUntilTs")
                    or player.game["deadlineTs"] - now < 90):
                await asyncio.sleep(MINE_INTERVAL)
                continue
            step = mine_action(player.game["myBoard"], progress["mineHits"], turn)
            if step is None:
                await asyncio.sleep(MINE_INTERVAL)
                continue
            turn += 1
            started = time.monotonic()
            await self.mine_command(player, match, step)
            await asyncio.sleep(max(0, started + MINE_INTERVAL - time.monotonic()))

    async def mine_command(self, player, match, step):
        cmd, x, y = step
        req = uuid4().hex
        reply = player.watch(lambda frame: frame.get("reqId") == req and (
            frame["type"] == "ERROR_ACK" or (
                frame["type"] == "GAME_EVENT"
                and frame["data"].get("eventType") == "MINESWEEPER_CELLS_CHANGED"
            )
        ))
        observing = player.evidence.measuring
        await player.send(
            "GAME_CMD", {"cmd": cmd, "x": x, "y": y, "matchNo": match}, request_id=req,
        )
        response, _ = await player.await_frame(reply, "扫雷格子回执", timeout=5)
        if "progress" not in response:
            raise RunError("扫雷格子操作被服务端拒绝")
        if observing:
            player.evidence.actions["MINESWEEPER_" + cmd] += 1
        return response["progress"]

    async def probe_mine_throttle(self, player, receiver, match):
        # 由同一选手短时间落三枚旗。对端应收到第一笔和合并后的最后一笔。
        board = player.game["myBoard"]
        start = (board["startX"], board["startY"])
        cells = [
            ("TOGGLE_FLAG", x, y) for y, row in enumerate(board["cells"]) for x, cell in enumerate(row)
            if cell["state"] == "HIDDEN" and (x, y) != start
        ][:3]
        public_updates = []
        receiver.public_progress[player.actor] = public_updates
        try:
            private_updates = await asyncio.gather(*(self.mine_command(player, match, cell) for cell in cells))
            await asyncio.sleep(2 * MINES_THROTTLE_MS / 1000)
            player.evidence.mines.probe(private_updates, public_updates)
        finally:
            del receiver.public_progress[player.actor]


def mine_action(board, mine_hits, turn):
    """从本人公开给自己的格子选操作。冷却或已结束由调用方依据快照处理。"""
    if board["firstRevealProtectionAvailable"]:
        return "REVEAL", board["startX"], board["startY"]

    hidden = []
    flagged = []
    for y, row in enumerate(board["cells"]):
        for x, cell in enumerate(row):
            if cell["state"] == "HIDDEN":
                hidden.append((x, y))
            elif cell["state"] == "FLAGGED":
                flagged.append((x, y))

    if turn % 2 == 0 and hidden and mine_hits < 3:
        return ("REVEAL", *hidden[turn % len(hidden)])
    if flagged:
        return ("TOGGLE_FLAG", *flagged[0])
    if hidden:
        return ("TOGGLE_FLAG", *hidden[turn % len(hidden)])
    return None
