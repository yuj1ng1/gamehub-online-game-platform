package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.juwan.platform.foundation.auth.ActorPrincipal;
import com.juwan.platform.foundation.session.SessionEntry;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** 房间实例状态，读取或修改可变字段均须持有 room.lock。 */
public final class RoomContext {

    static final int CHAT_HISTORY_LIMIT = 100;

    final ReentrantLock lock = new ReentrantLock();
    final AtomicLong seq = new AtomicLong();
    final String roomCode;
    final UUID roomInstanceId = UUID.randomUUID();
    final GameCode gameCode;
    final String gameName;
    final long createdAtTs;
    final int minPlayers;
    final int playerLimit;
    private final byte[] passwordDigest;
    final Map<String, Member> seats = new LinkedHashMap<>();
    final Map<String, Member> spectators = new LinkedHashMap<>();

    RoomState state = RoomState.WAITING;
    String roomName;
    String hostActorId;
    boolean allowSpectate;
    int maxPlayers;
    Map<String, Object> ruleConfig;
    private JsonNode testFixture;
    long phaseEpoch;
    long lastActionTs;
    MatchStartContext match;
    Object gameState;
    Object rematchToken;
    MatchSettlementView settlement;

    RoomContext(
            String roomCode,
            GameCatalog.Game game,
            RoomRules.Settings settings,
            String privatePassword,
            long now
    ) {
        this.roomCode = roomCode;
        gameCode = game.gameCode();
        gameName = game.gameName();
        createdAtTs = now;
        minPlayers = game.minPlayers();
        playerLimit = game.maxPlayers();
        passwordDigest = privatePassword == null ? null : digestPassword(privatePassword);
        applySettings(settings);
        lastActionTs = now;
    }

    public ReentrantLock lock() {
        return lock;
    }

    public UUID roomInstanceId() {
        return roomInstanceId;
    }

    public GameCode gameCode() {
        return gameCode;
    }

    public String roomCode() {
        return roomCode;
    }

    public String matchNo() {
        return match == null ? null : match.matchNo();
    }

    public long phaseEpoch() {
        return phaseEpoch;
    }

    public Map<String, Object> ruleConfig() {
        return ruleConfig;
    }

    /** 返回仅供引擎开局读取的测试配置，房间公开规则不包含该字段。 */
    public JsonNode testFixture() {
        requireLock();
        return testFixture == null ? MissingNode.getInstance() : testFixture.deepCopy();
    }

    /** 按座号读取实际开局席位，用于校验固定角色或发言位的测试夹具。 */
    public List<Integer> seatNumbers() {
        requireLock();
        return seats.values().stream().map(member -> member.seatNo).sorted().toList();
    }

    /** 供开局时构造逐个观战者的定向消息。 */
    public List<String> spectatorActorIds() {
        requireLock();
        return List.copyOf(spectators.keySet());
    }

    public Object gameState() {
        return gameState;
    }

    public MatchStartContext match() {
        return match;
    }

    /** 只保留最近一次成功开局所需的不可变续局信息。 */
    public Object rematchToken() {
        requireLock();
        return rematchToken;
    }

    /** 游戏引擎只读取席位在线状态与宽限期，不接触会话连接。 */
    public boolean isSeatOnline(String actorId) {
        requireLock();
        Member member = seats.get(actorId);
        return member != null && member.online();
    }

    public Long seatGraceDeadline(String actorId) {
        requireLock();
        Member member = seats.get(actorId);
        return member == null || member.grace == null ? null : member.grace.deadlineTs();
    }

    public int seatedCount() {
        requireLock();
        return seats.size();
    }

    public void advancePhase() {
        requireLock();
        phaseEpoch++;
    }

    /** 场上淘汰者保留座位，但之后广播和聊天不得再视为存活玩家。 */
    public void markEliminated(String actorId) {
        requireLock();
        Member member = seats.get(actorId);
        if (member != null) {
            member.eliminated = true;
        }
    }

    void applySettings(RoomRules.Settings settings) {
        roomName = settings.roomName();
        allowSpectate = settings.allowSpectate();
        maxPlayers = settings.maxPlayers();
        ruleConfig = settings.ruleConfig();
        testFixture = settings.testFixture();
    }

    boolean isPrivate() {
        return passwordDigest != null;
    }

    boolean matchesPassword(String password) {
        return MessageDigest.isEqual(passwordDigest, digestPassword(password));
    }

    private byte[] digestPassword(String password) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest((roomInstanceId + ":" + password).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行时缺少 SHA-256", exception);
        }
    }

    void requireLock() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("房间操作必须持有实例锁");
        }
    }

    static final class Member {

        final SessionEntry session;
        final Deque<ChatRecord> chatHistory = new ArrayDeque<>();
        int seatNo;
        boolean ready;
        boolean eliminated;
        Grace grace;

        Member(SessionEntry session, int seatNo) {
            this.session = session;
            this.seatNo = seatNo;
        }

        ActorPrincipal principal() {
            return session.principal();
        }

        boolean online() {
            return grace == null;
        }

        void recordChat(ChatRecord message) {
            if (chatHistory.size() >= CHAT_HISTORY_LIMIT) {
                chatHistory.removeFirst();
            }
            chatHistory.addLast(message);
        }

        void copyChatHistory(Collection<ChatRecord> source) {
            chatHistory.clear();
            for (ChatRecord item : source) {
                recordChat(item);
            }
        }

        void clearSpectatorChatHistory() {
            chatHistory.removeIf(item -> "SPECTATOR".equals(item.channel()));
        }

        List<ChatRecord> recentChatSnapshot() {
            return List.copyOf(chatHistory);
        }

        ViewerIdentity viewer() {
            return new ViewerIdentity(
                    principal().actorId(),
                    seatNo == -1 ? ViewerIdentity.Role.SPECTATOR : ViewerIdentity.Role.SEATED_PLAYER,
                    seatNo
            );
        }
    }

    record ChatRecord(
            UUID msgId,
            String channel,
            String senderActorId,
            String nickname,
            String avatarCode,
            String content,
            long ts
    ) {
    }

    record Grace(String tokenId, long deadlineTs) {
    }
}
