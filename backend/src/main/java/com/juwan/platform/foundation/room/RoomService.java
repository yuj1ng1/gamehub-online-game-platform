package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.InputSanitizer;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.RateLimiterRegistry.Rule;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.common.util.ClockUtil;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.room.EngineDispatchResult.OutboundPacket;
import com.juwan.platform.foundation.room.EngineDispatchResult.TargetScope;
import com.juwan.platform.foundation.room.RoomContext.ChatRecord;
import com.juwan.platform.foundation.room.RoomContext.Grace;
import com.juwan.platform.foundation.room.RoomContext.Member;
import com.juwan.platform.foundation.room.RoomNotifications.Reply;
import com.juwan.platform.foundation.session.SessionEntry;
import com.juwan.platform.foundation.ws.WsEnvelope.Inbound;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** 裁定通用房间操作。带会话参数的入口由调用方持有对应身份锁。 */
@Service
public class RoomService {

    private static final int MAX_SPECTATORS = 6;
    private static final long WAITING_GRACE_MS = 15_000;
    private static final long PLAYING_GRACE_MS = 45_000;
    private static final long IDLE_MS = 15 * 60_000;

    private final Clock clock;
    private final RoomPool pool;
    private final RoomRules rules;
    private final RoomSchedulerRegistry timers;
    private final RoomNotifications notifications;
    private final GameCatalog catalog;
    private final MatchNumberAllocator matchNumbers;
    private final RateLimiterRegistry rateLimiter;
    private final SensitiveWordDfaFilter words;
    private final ApplicationEventPublisher events;
    private final Map<GameCode, GameEngine> engines = new EnumMap<>(GameCode.class);

    public RoomService(
            Clock clock,
            RoomPool pool,
            RoomRules rules,
            RoomSchedulerRegistry timers,
            RoomNotifications notifications,
            GameCatalog catalog,
            MatchNumberAllocator matchNumbers,
            RateLimiterRegistry rateLimiter,
            SensitiveWordDfaFilter words,
            ApplicationEventPublisher events,
            List<GameEngine> implementations
    ) {
        this.clock = clock;
        this.pool = pool;
        this.rules = rules;
        this.timers = timers;
        this.notifications = notifications;
        this.catalog = catalog;
        this.matchNumbers = matchNumbers;
        this.rateLimiter = rateLimiter;
        this.words = words;
        this.events = events;

        for (GameEngine engine : implementations) {
            if (engines.putIfAbsent(engine.gameCode(), engine) != null) {
                throw new IllegalStateException("游戏重复注册引擎：" + engine.gameCode());
            }
        }
    }

    public List<Summary> list(GameCode gameCode, RoomState state) {
        if (state != null && state != RoomState.WAITING && state != RoomState.PLAYING) {
            throw new BizException(ErrorCode.PARAM_INVALID, "房态筛选仅支持 WAITING 或 PLAYING");
        }

        List<Summary> rows = new ArrayList<>();
        for (RoomContext room : pool.snapshot()) {
            if (room.isPrivate() || (gameCode != null && room.gameCode != gameCode)) {
                continue;
            }
            Summary row = locked(room, () -> publicSummary(room, state));
            if (row != null) {
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparing(Summary::roomCode));
        return rows;
    }

    public Admission create(SessionEntry session, JsonNode input) {
        requireNoOtherRoom(session, null);
        rateLimiter.acquire(Rule.CREATE_ROOM, session.principal().actorId());
        if (input == null || !input.isObject()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }

        GameCode code = readGameCode(input);
        requireCanPlay(session.principal(), code);
        GameCatalog.Game game = catalog.requireOpen(code);
        RoomRules.Settings settings = rules.create(game, input);
        String password = rules.password(input);
        long now = clock.millis();

        RoomContext room = pool.create(roomCode -> {
            RoomContext created = new RoomContext(
                    roomCode,
                    game,
                    settings,
                    password,
                    now
            );
            created.lock.lock();
            try {
                created.hostActorId = session.principal().actorId();
                addMember(
                        created,
                        session,
                        0,
                        now
                );
            } finally {
                created.lock.unlock();
            }
            return created;
        });
        return new Admission(
                room.roomCode,
                room.roomInstanceId,
                0
        );
    }

    public Admission join(
            SessionEntry session,
            String roomCode,
            String password,
            String clientIp,
            boolean spectator
    ) {
        RoomContext room = pool.require(roomCode);
        requireNoOtherRoom(session, room);
        return locked(room, () -> admit(
                room,
                session,
                password,
                clientIp,
                spectator,
                false
        ));
    }

    /** 在房间锁内核对发起席位并签发邀约，使房间销毁可以完整作废该实例的令牌。 */
    public void offerInvite(SessionEntry sender, Consumer<InviteRoom> issue) {
        RoomContext room = sender.room();
        if (room == null) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "请先入座");
        }

        locked(room, () -> {
            Member member = findMember(room, sender);
            if (member == null || member.seatNo < 0 || !room.state.isWaiting()) {
                throw new BizException(ErrorCode.ROOM_STATE_INVALID, "只能在等待开局的房间邀请好友");
            }
            if (room.seats.size() >= room.maxPlayers) {
                throw new BizException(ErrorCode.ROOM_SEAT_FULL);
            }
            issue.accept(new InviteRoom(
                    room.roomCode,
                    room.roomInstanceId,
                    room.gameCode,
                    room.gameName
            ));
            return null;
        });
    }

    /** 调用方持目标身份锁，令牌校验、免密入座和消费与房间销毁使用同一把锁。 */
    public Admission acceptInvite(
            SessionEntry target,
            InviteRoom invite,
            long senderId,
            Runnable validate,
            Runnable consume
    ) {
        RoomContext room = pool.find(invite.roomCode());
        if (room == null || !room.roomInstanceId.equals(invite.roomInstanceId())) {
            throw new BizException(ErrorCode.INVITE_INVALID_OR_EXPIRED);
        }
        requireNoOtherRoom(target, null);

        return locked(room, () -> {
            boolean senderSeated = room.seats.values().stream().anyMatch(member ->
                    member.principal().role() == Role.USER
                            && Objects.equals(member.principal().userId(), senderId));
            if (room.state == RoomState.DESTROYED || !senderSeated) {
                throw new BizException(ErrorCode.INVITE_INVALID_OR_EXPIRED);
            }
            validate.run();
            Admission admission = admit(
                    room,
                    target,
                    null,
                    null,
                    false,
                    true
            );
            consume.run();
            return admission;
        });
    }

    /** 合并当前连接与实例房态，允许观战和结算中的好友显示当前游戏。 */
    public AccountPresence accountPresence(SessionEntry session) {
        if (session == null || session.onlineConnection() == null) {
            return AccountPresence.OFFLINE;
        }
        RoomContext room = session.room();
        if (room == null) {
            return AccountPresence.LOBBY;
        }
        return locked(room, () -> {
            if (session.onlineConnection() == null) {
                return AccountPresence.OFFLINE;
            }
            Member member = findMember(room, session);
            if (member == null) {
                return AccountPresence.LOBBY;
            }
            PresenceState state = room.state.isWaiting() ? PresenceState.ROOM_WAITING : PresenceState.IN_GAME;
            return new AccountPresence(
                    state,
                    room.gameCode,
                    room.gameName,
                    room.gameCode == GameCode.UNDERCOVER && room.state == RoomState.PLAYING && member.seatNo >= 0
            );
        });
    }

    /** 治理端读取全部实例的公开运行摘要，包括私有房，避免暴露密码或局内状态。 */
    public List<AdminRoom> activeRooms() {
        return pool.snapshot().stream()
                .map(room -> locked(room, () -> room.state == RoomState.DESTROYED ? null : adminRoom(room)))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(AdminRoom::roomCode))
                .toList();
    }

    /** 审计追加成功后，在同一把实例锁内驱散成员，销毁路径不会触发引擎判离结算。 */
    public void dismiss(
            String roomCode,
            UUID expectedInstance,
            String reason,
            Consumer<AdminRoom> audit
    ) {
        RoomContext room = pool.require(roomCode);
        locked(room, () -> {
            if (room.state == RoomState.DESTROYED
                    || (expectedInstance != null && !expectedInstance.equals(room.roomInstanceId))) {
                throw new BizException(ErrorCode.ROOM_NOT_FOUND, "原房间实例已关闭，请刷新房间列表");
            }
            audit.accept(adminRoom(room));
            destroy(
                    room,
                    "ROOM_FORCE_DISMISSED",
                    reason
            );
            return null;
        });
    }

    public Current current(SessionEntry session) {
        RoomContext room = session.room();
        if (room == null) {
            return null;
        }

        return locked(room, () -> {
            Member member = findMember(room, session);
            if (room.state == RoomState.DESTROYED || member == null) {
                return null;
            }
            return new Current(
                    room.roomCode,
                    member.seatNo < 0 ? "SPECTATING" : "SEATED",
                    room.state
            );
        });
    }

    public void command(SessionEntry session, Inbound inbound) {
        RoomContext room = session.room();
        if (room == null) {
            throw new BizException(ErrorCode.ROOM_NOT_FOUND);
        }
        room.lock.lock();
        try {
            Member member = findMember(room, session);
            if (member == null || room.state == RoomState.DESTROYED) {
                throw new BizException(ErrorCode.ROOM_NOT_FOUND);
            }
            process(
                    room,
                    member,
                    inbound,
                    clock.millis()
            );
        } finally {
            room.lock.unlock();
        }
    }

    public void disconnected(SessionEntry session, long now) {
        RoomContext room = session.room();
        if (room == null) {
            return;
        }

        room.lock.lock();
        try {
            Member member = findMember(room, session);
            if (member == null) {
                return;
            }

            boolean firstOffline = member.grace == null;
            long deadline = firstOffline ? now + graceLength(room, member) : member.grace.deadlineTs();
            member.grace = new Grace(session.activeTokenId(), deadline);
            armGrace(room, member);
            if (member.seatNo >= 0 && firstOffline) {
                RoomStateMachine.recalculateReady(room);
                presence(
                        room,
                        member,
                        "ROOM_PLAYER_OFFLINE",
                        deadline
                );
                notifications.stateChanged(
                        room,
                        "PLAYER_OFFLINE",
                        null
                );
                playerPresenceChanged(room, member, false, now);
            }
        } finally {
            room.lock.unlock();
        }
    }

    public void reconnected(SessionEntry session, long now) {
        RoomContext room = session.room();
        if (room == null) {
            return;
        }

        room.lock.lock();
        try {
            Member member = findMember(room, session);
            if (member == null) {
                return;
            }
            if (member.grace == null) {
                sync(
                        room,
                        member,
                        null,
                        now
                );
                return;
            }

            Grace grace = member.grace;
            if (now >= grace.deadlineTs()) {
                expireGrace(
                        room,
                        member,
                        grace
                );
                return;
            }

            timers.cancel(room, graceKey(member));
            member.grace = null;
            if (member.seatNo >= 0) {
                if (room.state != RoomState.PLAYING && !isHost(room, member)) {
                    member.ready = false;
                }
                assignHost(room, "PLAYER_RECONNECTED");
                RoomStateMachine.recalculateReady(room);
                presence(
                        room,
                        member,
                        "ROOM_PLAYER_RECONNECTED",
                        null
                );
                notifications.stateChanged(
                        room,
                        "PLAYER_RECONNECTED",
                        null
                );
                playerPresenceChanged(room, member, true, now);
            }
            room.lastActionTs = now;
            sync(
                    room,
                    member,
                    null,
                    now
            );
        } finally {
            room.lock.unlock();
        }
    }

    public void profileUpdated(SessionEntry session, ActorPrincipal principal) {
        RoomContext room = session.room();
        if (room == null) {
            session.updatePrincipal(principal);
            return;
        }

        room.lock.lock();
        try {
            session.updatePrincipal(principal);
            Member member = findMember(room, session);
            if (member == null) {
                return;
            }
            if (member.seatNo >= 0 && room.state == RoomState.PLAYING && !canPlay(principal, room.gameCode)) {
                leave(
                        room,
                        member,
                        ForfeitReason.USER_MUTED,
                        null,
                        clock.millis()
                );
            } else {
                notifications.stateChanged(
                        room,
                        "PROFILE_UPDATED",
                        null
                );
            }
        } finally {
            room.lock.unlock();
        }
    }

    public void remove(SessionEntry session, ForfeitReason reason) {
        RoomContext room = session.room();
        if (room == null) {
            return;
        }

        room.lock.lock();
        try {
            Member member = findMember(room, session);
            if (member != null) {
                leave(
                        room,
                        member,
                        reason,
                        null,
                        clock.millis()
                );
            }
        } finally {
            room.lock.unlock();
        }
    }

    void closeIdle(RoomContext room, long now) {
        room.lock.lock();
        try {
            if (room.state != RoomState.PLAYING
                    && room.state != RoomState.DESTROYED
                    && now - room.lastActionTs >= IDLE_MS) {
                destroy(
                        room,
                        "ROOM_CLOSED",
                        "IDLE_TIMEOUT"
                );
            }
        } finally {
            room.lock.unlock();
        }
    }

    private Summary publicSummary(RoomContext room, RoomState state) {
        boolean waiting = room.state.isWaiting();
        boolean canSpectate = canSpectate(room);
        boolean playing = room.state == RoomState.PLAYING && room.allowSpectate;
        if ((state == RoomState.WAITING && !waiting)
                || (state == RoomState.PLAYING && !playing)
                || (!waiting && !playing)) {
            return null;
        }

        Member host = room.seats.get(room.hostActorId);
        return new Summary(
                room.roomCode,
                room.gameCode,
                room.roomName,
                room.state,
                room.seats.size(),
                room.maxPlayers,
                room.spectators.size(),
                room.allowSpectate,
                canSpectate,
                room.ruleConfig,
                host == null ? null : host.principal().nickname()
        );
    }

    private AdminRoom adminRoom(RoomContext room) {
        return new AdminRoom(
                room.roomCode,
                room.roomInstanceId,
                room.roomName,
                room.gameCode,
                room.gameName,
                room.state,
                room.seats.values().stream()
                        .sorted(Comparator.comparingInt(member -> member.seatNo))
                        .map(member -> member.principal().nickname())
                        .toList(),
                room.spectators.size(),
                Math.max(0, (clock.millis() - room.createdAtTs) / 1000)
        );
    }

    private Admission admit(
            RoomContext room,
            SessionEntry session,
            String password,
            String clientIp,
            boolean spectator,
            boolean invited
    ) {
        if (room.state == RoomState.DESTROYED) {
            throw new BizException(ErrorCode.ROOM_NOT_FOUND);
        }

        String actorId = session.principal().actorId();
        Member existing = findMember(room, session);
        if (existing != null && (existing.seatNo < 0) == spectator) {
            return admission(room, existing);
        }
        if (existing != null && existing.seatNo >= 0) {
            if (room.state == RoomState.PLAYING) {
                throw new BizException(ErrorCode.ROOM_STATE_INVALID, "对局进行中不可切换至观战席");
            }
            // 至少保留一名在座成员，避免房内最后一人转观战导致无在座玩家而触发销毁或无房主悬空。
            if (room.seats.size() <= 1) {
                throw new BizException(ErrorCode.ROOM_STATE_INVALID, "房内至少需保留一名在座玩家");
            }
        }

        // 已在当前房间实例内的成员切换席位无需再次索要私有房密码。
        if (!invited && existing == null) {
            checkPassword(
                    room,
                    actorId,
                    clientIp,
                    password
            );
        }
        int seatNo = -1;
        if (spectator) {
            if (!canSpectate(room)) {
                throw new BizException(ErrorCode.ROOM_SPECTATE_DISABLED_OR_FULL);
            }
        } else {
            if (!canPlay(session.principal(), room.gameCode)) {
                throw new BizException(
                        ErrorCode.USER_MUTED,
                        null,
                        Map.of("canSpectate", canSpectate(room))
                );
            }
            if (!room.state.isWaiting()) {
                throw new BizException(
                        ErrorCode.ROOM_STATE_INVALID,
                        "对局已开始，可按房间规则申请观战",
                        Map.of("canSpectate", canSpectate(room))
                );
            }
            if (room.seats.size() >= room.maxPlayers) {
                throw new BizException(
                        ErrorCode.ROOM_SEAT_FULL,
                        null,
                        Map.of("canSpectate", canSpectate(room))
                );
            }
            seatNo = nextSeat(room);
        }
        long now = clock.millis();
        List<ChatRecord> previousChats = existing == null
                ? List.of()
                : existing.recentChatSnapshot();
        if (existing != null) {
            detach(room, existing);
        }
        Member member = addMember(
                room,
                session,
                seatNo,
                now
        );
        if (!previousChats.isEmpty()) {
            member.copyChatHistory(previousChats);
        }
        String changeReason = existing != null ? "SEAT_SWITCHED" : "MEMBER_JOINED";
        assignHost(room, changeReason);
        RoomStateMachine.recalculateReady(room);
        room.lastActionTs = now;
        notifications.stateChanged(
                room,
                changeReason,
                null
        );
        sync(
                room,
                member,
                null,
                now
        );
        return admission(room, member);
    }

    private Member addMember(
            RoomContext room,
            SessionEntry session,
            int seatNo,
            long now
    ) {
        room.requireLock();
        session.attachRoom(room);
        Member member = new Member(session, seatNo);
        Map<String, Member> target = seatNo < 0 ? room.spectators : room.seats;
        target.put(session.principal().actorId(), member);
        if (session.connection() == null) {
            member.grace = new Grace(session.activeTokenId(), now + graceLength(room, member));
            armGrace(room, member);
        }
        return member;
    }

    private void checkPassword(
            RoomContext room,
            String actorId,
            String clientIp,
            String password
    ) {
        if (!room.isPrivate()) {
            return;
        }
        if (password != null && !password.isEmpty()) {
            rateLimiter.acquire(Rule.ROOM_PASSWORD, actorId + ":" + clientIp);
        }
        if (password == null || !password.matches("[0-9]{4,6}") || !room.matchesPassword(password)) {
            throw new BizException(ErrorCode.ROOM_PASSWORD_INVALID);
        }
    }

    private void process(
            RoomContext room,
            Member member,
            Inbound inbound,
            long now
    ) {
        Reply reply = new Reply(member.principal().actorId(), inbound.reqId());
        JsonNode data = inbound.data();
        switch (inbound.type()) {
            case "ROOM_SYNC" -> {
                String requested = RoomRules.text(
                        data,
                        "roomCode",
                        null
                );
                if (!room.roomCode.equals(requested)) {
                    throw new BizException(ErrorCode.ROOM_NOT_FOUND);
                }
                sync(
                        room,
                        member,
                        reply.reqId(),
                        now
                );
            }
            case "ROOM_READY_SET" -> ready(
                    room,
                    member,
                    data,
                    reply
            );
            case "ROOM_UPDATE_RULES" -> updateRules(
                    room,
                    member,
                    data,
                    reply
            );
            case "ROOM_START_GAME" -> start(
                    room,
                    member,
                    reply,
                    now
            );
            case "ROOM_RETURN_WAITING" -> {
                requireHost(room, member);
                returnWaiting(
                        room,
                        reply,
                        now
                );
            }
            case "ROOM_LEAVE" -> leave(
                    room,
                    member,
                    ForfeitReason.ACTIVE_LEAVE,
                    reply,
                    now
            );
            case "CHAT_SEND" -> chat(
                    room,
                    member,
                    data,
                    reply,
                    now
            );
            case "GAME_CMD" -> gameCommand(
                    room,
                    member,
                    data,
                    reply,
                    now
            );
            default -> throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    private void sync(
            RoomContext room,
            Member member,
            String reqId,
            long now
    ) {
        notifications.direct(
                room,
                member,
                "ROOM_SNAPSHOT",
                notifications.snapshotForMember(room, member),
                reqId
        );

        if (room.state == RoomState.PLAYING || room.state == RoomState.SETTLING) {
            // 通用快照不序列化 gameState。局内数据必须由引擎按单个接收者视角生成。
            Object snapshot = engines.get(room.gameCode).buildSnapshotForViewer(
                    room,
                    member.viewer(),
                    now
            );
            notifications.direct(
                    room,
                    member,
                    "GAME_SNAPSHOT",
                    snapshot,
                    reqId
            );
            if (room.state == RoomState.SETTLING && room.settlement != null) {
                notifications.direct(
                        room,
                        member,
                        "MATCH_SETTLED",
                        room.settlement,
                        reqId
                );
            }
        }
    }

    private void ready(
            RoomContext room,
            Member member,
            JsonNode data,
            Reply reply
    ) {
        RoomStateMachine.requireWaiting(room);
        if (member.seatNo < 0 || isHost(room, member) || !member.online()) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "仅在线的非房主玩家可以设置准备");
        }
        if (!data.has("ready")) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }

        member.ready = RoomRules.bool(
                data,
                "ready",
                false
        );
        room.lastActionTs = clock.millis();
        RoomStateMachine.recalculateReady(room);
        notifications.stateChanged(
                room,
                "READY_SET",
                reply
        );
    }

    private void updateRules(
            RoomContext room,
            Member member,
            JsonNode input,
            Reply reply
    ) {
        requireHost(room, member);
        RoomStateMachine.requireWaiting(room);
        RoomRules.Settings settings = rules.update(room, input);
        room.applySettings(settings);
        for (Member seat : room.seats.values()) {
            if (seat.seatNo >= room.maxPlayers) {
                seat.seatNo = nextSeat(room);
            }
            if (!isHost(room, seat)) {
                seat.ready = false;
            }
        }

        room.lastActionTs = clock.millis();
        RoomStateMachine.recalculateReady(room);
        notifications.broadcast(
                room,
                "ROOM_UPDATED",
                notifications.snapshot(room, "RULES_UPDATED"),
                reply
        );
    }

    private void start(
            RoomContext room,
            Member member,
            Reply reply,
            long now
    ) {
        requireHost(room, member);
        RoomStateMachine.recalculateReady(room);
        if (room.state != RoomState.READY) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "等待人数达到要求且所有玩家就绪");
        }

        catalog.requireOpen(room.gameCode);
        rules.verifyStart(room);
        room.seats.values().forEach(seat -> requireCanPlay(seat.principal(), room.gameCode));
        GameEngine engine = engines.get(room.gameCode);
        if (engine == null) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "该游戏对局尚未开放");
        }
        engine.verifyStart(room);

        String matchNo = matchNumbers.next(room.roomCode, Instant.ofEpochMilli(now));
        List<MatchStartContext.Participant> players = room.seats.values().stream()
                .sorted(Comparator.comparingInt(seat -> seat.seatNo))
                .map(this::freezeParticipant)
                .toList();
        MatchStartContext start = new MatchStartContext(
                matchNo,
                now,
                players
        );
        GameInitResult init = engine.initMatch(room, start);
        room.match = start;
        room.gameState = init.gameState();
        room.rematchToken = init.rematchToken();
        long previousPhase = room.phaseEpoch();
        RoomStateMachine.transition(room, RoomState.PLAYING);
        room.lastActionTs = now;
        Stream.concat(room.seats.values().stream(), room.spectators.values().stream())
                .forEach(Member::clearSpectatorChatHistory);

        notifications.stateChanged(
                room,
                "MATCH_STARTED",
                reply
        );
        Stream.concat(room.seats.values().stream(), room.spectators.values().stream())
                .forEach(viewer -> sync(
                        room,
                        viewer,
                        null,
                        now
                ));
        applyEngineResult(
                room,
                init.dispatch(),
                previousPhase,
                null
        );
    }

    private MatchStartContext.Participant freezeParticipant(Member member) {
        ActorPrincipal principal = member.principal();
        return new MatchStartContext.Participant(
                member.seatNo,
                principal.actorId(),
                principal.userId(),
                principal.role(),
                principal.nickname(),
                principal.avatarCode()
        );
    }

    private void gameCommand(
            RoomContext room,
            Member member,
            JsonNode data,
            Reply reply,
            long now
    ) {
        if (room.state != RoomState.PLAYING || member.seatNo < 0 || member.eliminated || !member.online()) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID);
        }

        String command = RoomRules.text(
                data,
                "cmd",
                null
        );
        if (command == null || command.isBlank() || command.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (data.has("matchNo") && !room.matchNo().equals(data.path("matchNo").textValue())) {
            throw new BizException(ErrorCode.GAME_ACTION_DENIED, "对局已更新，请重试");
        }

        long previousPhase = room.phaseEpoch();
        EngineDispatchResult result = engines.get(room.gameCode).handleCommand(
                room,
                member.principal().actorId(),
                command,
                data,
                now
        );
        room.lastActionTs = now;
        applyEngineResult(
                room,
                result,
                previousPhase,
                reply
        );
    }

    private void playerPresenceChanged(RoomContext room, Member member, boolean online, long now) {
        if (room.state != RoomState.PLAYING) {
            return;
        }
        long previousPhase = room.phaseEpoch();
        EngineDispatchResult result = engines.get(room.gameCode).onPlayerPresenceChanged(
                room,
                member.principal().actorId(),
                online,
                now
        );
        applyEngineResult(
                room,
                result,
                previousPhase,
                null
        );
    }

    private void applyEngineResult(
            RoomContext room,
            EngineDispatchResult result,
            long previousPhase,
            Reply reply
    ) {
        MatchSettledEvent.Settlement settlement = result.settlementPayload();
        boolean settled = settlement != null && room.state == RoomState.PLAYING;
        if (settled) {
            timers.cancelRoom(room);
            RoomStateMachine.transition(room, RoomState.SETTLING);
            room.settlement = MatchSettlementView.from(room, settlement);
            room.lastActionTs = clock.millis();
        }

        for (String key : result.cancelTaskKeys()) {
            timers.cancel(room, engineKey(key));
        }
        for (EngineDispatchResult.ScheduledTask task : result.scheduledTasks()) {
            timers.schedule(
                    room,
                    engineKey(task.key()),
                    task.deadlineTs(),
                    () -> runEngineTimer(room, task)
            );
        }
        if (previousPhase != room.phaseEpoch()) {
            rearmGraceTimers(room);
        }

        for (OutboundPacket packet : result.outboundPackets()) {
            publishPacket(
                    room,
                    packet,
                    reply
            );
        }
        if (settled) {
            notifications.stateChanged(
                    room,
                    "MATCH_SETTLED",
                    null
            );
            notifications.broadcast(
                    room,
                    "MATCH_SETTLED",
                    room.settlement,
                    reply
            );
            publishSettlement(room, settlement);
        }
    }

    private void publishPacket(
            RoomContext room,
            OutboundPacket packet,
            Reply reply
    ) {
        notifications.publish(
                room,
                packet.msgType(),
                packet.payload(),
                reply,
                target -> switch (packet.scope()) {
                    case ALL_IN_ROOM -> true;
                    case SEATED_ONLY -> target.seatNo >= 0 && !target.eliminated;
                    // 投票出局保留座号，但场上存活玩家永远不在旁观投递范围内。
                    case SPECTATORS_AND_ELIMINATED -> target.seatNo < 0 || target.eliminated;
                    case DIRECT_ACTORS -> packet.targetActorIds().contains(target.principal().actorId());
                }
        );
    }

    private void runEngineTimer(RoomContext room, EngineDispatchResult.ScheduledTask task) {
        long now = clock.millis();
        if (room.state == RoomState.SETTLING && task.internalCommand().equals("ROOM_RETURN_WAITING")) {
            returnWaiting(
                    room,
                    null,
                    now
            );
            return;
        }
        if (room.state != RoomState.PLAYING) {
            return;
        }

        long previousPhase = room.phaseEpoch();
        EngineDispatchResult result = engines.get(room.gameCode).handleScheduledCommand(
                room,
                task.internalCommand(),
                task.payload(),
                now
        );
        applyEngineResult(
                room,
                result,
                previousPhase,
                null
        );
    }

    private void publishSettlement(RoomContext room, MatchSettledEvent.Settlement settlement) {
        if (settlement.endType() == MatchSettledEvent.EndType.INVALID
                || room.match.participants().stream().noneMatch(player -> player.platformRole() == Role.USER)) {
            return;
        }

        events.publishEvent(new MatchSettledEvent(
                room.roomCode,
                room.gameCode,
                room.match,
                clock.millis(),
                settlement
        ));
    }

    private void returnWaiting(
            RoomContext room,
            Reply reply,
            long now
    ) {
        RoomStateMachine.transition(room, RoomState.WAITING);
        timers.cancelRoom(room);
        room.gameState = null;
        room.match = null;
        room.settlement = null;
        for (Member seat : room.seats.values()) {
            seat.ready = false;
            seat.eliminated = false;
        }
        Stream.concat(room.seats.values().stream(), room.spectators.values().stream())
                .forEach(Member::clearSpectatorChatHistory);
        Member host = room.seats.get(room.hostActorId);
        if (host != null && !host.online()) {
            room.hostActorId = null;
        }
        assignHost(room, "RETURN_WAITING");
        rearmGraceTimers(room);
        room.lastActionTs = now;

        notifications.stateChanged(
                room,
                "RETURN_WAITING",
                reply
        );
    }

    private void chat(
            RoomContext room,
            Member sender,
            JsonNode data,
            Reply reply,
            long now
    ) {
        ActorPrincipal principal = sender.principal();
        String content = InputSanitizer.sanitize(RoomRules.text(
                data,
                "content",
                null
        ));
        if (content == null
                || content.codePoints().allMatch(point -> Character.isSpaceChar(point) || Character.isWhitespace(point))
                || content.codePointCount(0, content.length()) > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "聊天内容须为 1~100 字");
        }
        rateLimiter.acquire(Rule.CHAT, principal.actorId());

        boolean isolated = room.state == RoomState.PLAYING
                && (room.gameCode == GameCode.DRAW_GUESS || room.gameCode == GameCode.UNDERCOVER);
        boolean spectator = sender.seatNo < 0 || sender.eliminated;
        if (isolated && !spectator && room.gameCode == GameCode.DRAW_GUESS) {
            // 必须在平台禁言与 DFA 处理之前判定正确答案，命中后不能再进入公屏路由。
            long previousPhase = room.phaseEpoch();
            var guess = engines.get(room.gameCode).handleChat(
                    room,
                    principal.actorId(),
                    content,
                    now
            );
            if (guess.isPresent()) {
                room.lastActionTs = now;
                applyEngineResult(
                        room,
                        guess.orElseThrow(),
                        previousPhase,
                        reply
                );
                return;
            }
        }
        if (principal.isMuted(ClockUtil.toBusinessTime(Instant.ofEpochMilli(now)))) {
            throw new BizException(ErrorCode.USER_MUTED);
        }
        if (isolated && !spectator && room.gameCode == GameCode.UNDERCOVER) {
            throw new BizException(ErrorCode.ROOM_STATE_INVALID, "场上玩家请通过对局发言入口提交");
        }

        room.lastActionTs = now;
        boolean spectatorChannel = isolated && spectator;
        ChatRecord message = new ChatRecord(
                UUID.randomUUID(),
                spectatorChannel ? "SPECTATOR" : "PUBLIC",
                principal.actorId(),
                principal.nickname(),
                principal.avatarCode(),
                words.mask(content),
                now
        );
        publishPacket(
                room,
                new OutboundPacket(
                        spectatorChannel ? TargetScope.SPECTATORS_AND_ELIMINATED : TargetScope.ALL_IN_ROOM,
                        Set.of(),
                        "CHAT_MESSAGE",
                        message
                ),
                reply
        );
    }

    private void leave(
            RoomContext room,
            Member member,
            ForfeitReason reason,
            Reply reply,
            long now
    ) {
        try {
            if (room.state == RoomState.PLAYING && member.seatNo >= 0) {
                long previousPhase = room.phaseEpoch();
                EngineDispatchResult result = engines.get(room.gameCode).onPlayerForfeit(
                        room,
                        member.principal().actorId(),
                        reason,
                        now
                );
                applyEngineResult(
                        room,
                        result,
                        previousPhase,
                        null
                );
            }
        } finally {
            if (reply != null || reason == ForfeitReason.USER_MUTED) {
                notifications.direct(
                        room,
                        member,
                        "ROOM_STATE_CHANGED",
                        Map.of(
                                "reason", "LEFT",
                                "roomInstanceId", room.roomInstanceId
                        ),
                        reply == null ? null : reply.reqId()
                );
            }
            detach(room, member);
            room.lastActionTs = now;
            if (room.seats.isEmpty()) {
                destroy(
                        room,
                        "ROOM_CLOSED",
                        "EMPTY_SEATS"
                );
            } else {
                assignHost(room, reason.name());
                RoomStateMachine.recalculateReady(room);
                notifications.stateChanged(
                        room,
                        "MEMBER_LEFT",
                        null
                );
            }
        }
    }

    private void detach(RoomContext room, Member member) {
        String actorId = member.principal().actorId();
        timers.cancel(room, graceKey(member));
        room.seats.remove(actorId, member);
        room.spectators.remove(actorId, member);
        member.session.detachRoom(room);
        if (Objects.equals(room.hostActorId, actorId)) {
            room.hostActorId = null;
        }
    }

    private void destroy(
            RoomContext room,
            String eventType,
            String reason
    ) {
        RoomStateMachine.transition(room, RoomState.DESTROYED);
        notifications.broadcast(
                room,
                eventType,
                Map.of(
                        "reason", reason,
                        "roomInstanceId", room.roomInstanceId
                ),
                null
        );
        Stream.concat(room.seats.values().stream(), room.spectators.values().stream())
                .forEach(member -> member.session.detachRoom(room));
        room.seats.clear();
        room.spectators.clear();
        room.gameState = null;
        // 同步作废邀约后才回收房间码，旧实例的令牌不能进入同码新房。
        events.publishEvent(new RoomDestroyedEvent(room.roomInstanceId));
        pool.retire(room, () -> timers.cancelRoom(room));
    }

    private void assignHost(RoomContext room, String reason) {
        if (room.hostActorId != null) {
            return;
        }

        // LinkedHashMap 的插入顺序是实际入座顺序，低座号的后来者不能越过先入座玩家。
        Member first = room.seats.values().stream().filter(Member::online).findFirst().orElse(null);
        if (first != null) {
            room.hostActorId = first.principal().actorId();
            notifications.broadcast(
                    room,
                    "ROOM_HOST_CHANGED",
                    Map.of(
                            "newHostActorId", room.hostActorId,
                            "reason", reason,
                            "roomInstanceId", room.roomInstanceId
                    ),
                    null
            );
        }
    }

    private void rearmGraceTimers(RoomContext room) {
        Stream.concat(room.seats.values().stream(), room.spectators.values().stream())
                .filter(member -> member.grace != null)
                .forEach(member -> armGrace(room, member));
    }

    private void armGrace(RoomContext room, Member member) {
        Grace captured = member.grace;
        timers.schedule(
                room,
                graceKey(member),
                captured.deadlineTs(),
                () -> expireGrace(
                        room,
                        member,
                        captured
                )
        );
    }

    private void expireGrace(
            RoomContext room,
            Member member,
            Grace captured
    ) {
        long now = clock.millis();
        // 同一席可以多次掉线。三元组通过后仍须匹配这次掉线的凭证代次和原截止时间。
        if (findMember(room, member.session) != member
                || member.grace != captured
                || !captured.tokenId().equals(member.session.activeTokenId())) {
            return;
        }
        if (captured.deadlineTs() > now) {
            armGrace(room, member);
            return;
        }
        leave(
                room,
                member,
                ForfeitReason.GRACE_TIMEOUT,
                null,
                now
        );
    }

    private void presence(
            RoomContext room,
            Member member,
            String type,
            Long deadline
    ) {
        notifications.broadcast(
                room,
                type,
                new Presence(
                        room.roomInstanceId,
                        member.principal().actorId(),
                        member.seatNo,
                        deadline
                ),
                null
        );
    }

    private long graceLength(RoomContext room, Member member) {
        return room.state == RoomState.PLAYING && member.seatNo >= 0 ? PLAYING_GRACE_MS : WAITING_GRACE_MS;
    }

    private String graceKey(Member member) {
        return "GRACE:" + member.principal().actorId();
    }

    private String engineKey(String key) {
        return "ENGINE:" + key;
    }

    private boolean canSpectate(RoomContext room) {
        return room.allowSpectate && room.spectators.size() < MAX_SPECTATORS;
    }

    private void requireCanPlay(ActorPrincipal principal, GameCode game) {
        if (!canPlay(principal, game)) {
            throw new BizException(ErrorCode.USER_MUTED);
        }
    }

    private boolean canPlay(ActorPrincipal principal, GameCode game) {
        return game != GameCode.UNDERCOVER || !principal.isMuted(ClockUtil.toBusinessTime(clock.instant()));
    }

    private void requireHost(RoomContext room, Member member) {
        if (!isHost(room, member)) {
            throw new BizException(ErrorCode.NOT_ROOM_HOST);
        }
    }

    private boolean isHost(RoomContext room, Member member) {
        return member.principal().actorId().equals(room.hostActorId);
    }

    private void requireNoOtherRoom(SessionEntry session, RoomContext requested) {
        RoomContext current = session.room();
        if (current != null && current != requested) {
            throw new BizException(ErrorCode.ALREADY_IN_ANOTHER_ROOM);
        }
    }

    private Member findMember(RoomContext room, SessionEntry session) {
        String actorId = session.principal().actorId();
        Member member = room.seats.get(actorId);
        if (member == null) {
            member = room.spectators.get(actorId);
        }
        return member != null && member.session == session ? member : null;
    }

    private Admission admission(RoomContext room, Member member) {
        return new Admission(
                room.roomCode,
                room.roomInstanceId,
                member.seatNo
        );
    }

    private int nextSeat(RoomContext room) {
        boolean[] used = new boolean[room.maxPlayers];
        for (Member seat : room.seats.values()) {
            if (seat.seatNo < used.length) {
                used[seat.seatNo] = true;
            }
        }
        for (int seatNo = 0; seatNo < used.length; seatNo++) {
            if (!used[seatNo]) {
                return seatNo;
            }
        }
        throw new IllegalStateException("房间未找到可分配席位");
    }

    private GameCode readGameCode(JsonNode input) {
        String code = RoomRules.text(
                input,
                "gameCode",
                ""
        );
        try {
            return GameCode.valueOf(code);
        } catch (IllegalArgumentException exception) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择有效游戏");
        }
    }

    private <T> T locked(RoomContext room, Supplier<T> action) {
        // HTTP/WS 先持身份锁再拿房间锁，房间内释放归属只做 CAS。
        room.lock.lock();
        try {
            return action.get();
        } finally {
            room.lock.unlock();
        }
    }

    /** 大厅只展示可入座或开放观战的公开房间摘要。 */
    /** 邀约只使用房间公开展示字段和不可复用的实例 ID。 */
    public record InviteRoom(
            String roomCode,
            UUID roomInstanceId,
            GameCode gameCode,
            String gameName
    ) {
    }

    /** 好友与用户治理共用的实时在线状态。 */
    public enum PresenceState {
        OFFLINE,
        LOBBY_IDLE,
        ROOM_WAITING,
        IN_GAME
    }

    public record AccountPresence(
            PresenceState onlineState,
            GameCode gameCode,
            String gameName,
            boolean playingUndercover
    ) {
        private static final AccountPresence OFFLINE = new AccountPresence(
                PresenceState.OFFLINE,
                null,
                null,
                false
        );
        private static final AccountPresence LOBBY = new AccountPresence(
                PresenceState.LOBBY_IDLE,
                null,
                null,
                false
        );
    }

    /** 审计与后台房间监控使用的实例摘要。 */
    public record AdminRoom(
            String roomCode,
            UUID roomInstanceId,
            String roomName,
            GameCode gameCode,
            String gameName,
            RoomState state,
            List<String> seatedNicknames,
            int spectatorCount,
            long aliveSeconds
    ) {
    }

    public record Summary(
            String roomCode,
            GameCode gameCode,
            String roomName,
            RoomState state,
            int seatedCount,
            int maxPlayers,
            int spectatorCount,
            boolean allowSpectate,
            boolean canSpectate,
            Map<String, Object> ruleConfig,
            String hostNickname
    ) {
    }

    /** 建房、入座与观战的权威响应，观战 seatNo 为 -1。 */
    public record Admission(
            String roomCode,
            UUID roomInstanceId,
            int seatNo
    ) {
    }

    /** 恢复入口仅返回调用者仍绑定的房间，不暴露其他私有房。 */
    public record Current(
            String roomCode,
            String seatRole,
            RoomState roomState
    ) {
    }

    private record Presence(
            UUID roomInstanceId,
            String actorId,
            int seatNo,
            Long graceDeadlineTs
    ) {
    }
}
