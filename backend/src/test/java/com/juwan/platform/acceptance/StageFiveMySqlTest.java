package com.juwan.platform.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.acceptance.StageFiveHttp.Actor;
import com.juwan.platform.acceptance.StageFiveHttp.Probe;
import com.juwan.platform.admin.word.DrawGuessWordSnapshot;
import com.juwan.platform.admin.word.UndercoverWordSnapshot;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.room.GameCode;
import com.juwan.platform.foundation.room.MatchSettledEvent;
import com.juwan.platform.foundation.room.MatchSettledEvent.EndType;
import com.juwan.platform.foundation.room.MatchSettledEvent.Outcome;
import com.juwan.platform.foundation.room.MatchSettledEvent.PlayerResult;
import com.juwan.platform.foundation.room.MatchSettledEvent.Settlement;
import com.juwan.platform.foundation.room.MatchStartContext;
import com.juwan.platform.foundation.room.MatchStartContext.Participant;
import com.juwan.platform.social.stats.LeaderboardService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static com.juwan.platform.acceptance.StageFiveHttp.code;
import static com.juwan.platform.acceptance.StageFiveHttp.data;
import static com.juwan.platform.acceptance.StageFiveHttp.expect;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

/** 使用独立 MySQL 测试库和项目基线表，以实际 HTTP、WS 和事务行为核对阶段五契约。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "JUWAN_TEST_MYSQL_URL", matches = "jdbc:mysql:.*")
class StageFiveMySqlTest {

    private static final String PASSWORD_HASH = new BCryptPasswordEncoder(4).encode(StageFiveHttp.PASSWORD);

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate db;
    @Autowired
    private ApplicationEventPublisher events;
    @Autowired
    private LeaderboardService boards;
    @Autowired
    private DrawGuessWordSnapshot drawWords;
    @Autowired
    private UndercoverWordSnapshot pairs;
    @Autowired
    @Qualifier("settlementExecutor")
    private ThreadPoolTaskExecutor settlements;
    @LocalServerPort
    private int port;

    private StageFiveHttp client;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("spring.datasource.url", () -> System.getenv("JUWAN_TEST_MYSQL_URL"));
        config.add("spring.datasource.username", () -> System.getenv("JUWAN_TEST_MYSQL_USER"));
        config.add("spring.datasource.password", () -> System.getenv("JUWAN_TEST_MYSQL_PASSWORD"));
        config.add("app.token-secret", () -> "stage-five-test-only-token-secret-unused-in-deployment");
        config.add("app.trusted-proxy-addresses", () -> "127.0.0.1");
        config.add("app.settlement.retry-delays-ms", () -> "125,300,800");
    }

    @BeforeEach
    void connectClient() {
        client = new StageFiveHttp(
                http,
                json,
                port
        );
    }

    @Test
    void 角色门禁及好友搜索排除管理员() {
        Actor guest = client.guest("验收游客");
        Actor user = login(account(Role.USER));
        Actor admin = login(account(Role.ADMIN));

        expect(guest.get("/friends"), 403, 2004);
        expect(guest.get("/friends/requests"), 403, 2004);
        expect(guest.get("/stats/me"), 403, 2004);
        expect(admin.get("/friends"), 403, 2004);
        expect(admin.get("/stats/me"), 403, 2004);
        expect(guest.send(POST, "/invites", Map.of("friendUserId", user.id)), 403, 2004);
        expect(user.get("/admin/games"), 403, 2004);
        expect(user.get("/admin/audit-logs"), 403, 2004);
        assertThat(data(user.get("/friends/search?keyword=" + admin.id)).isNull()).isTrue();
        assertThat(data(user.get("/friends/search?keyword=" + admin.username)).isNull()).isTrue();
        assertThat(data(guest.get("/leaderboards/GOMOKU")).has("myRank")).isFalse();
        assertThat(data(admin.get("/leaderboards/GOMOKU")).has("myMetric")).isFalse();
        assertThat(data(user.get("/stats/me")).path("cards").size()).isEqualTo(4);
    }

    @Test
    void 好友四态和定向通知私有房免密邀约仅能消费一次() {
        Actor host = login(account(Role.USER));
        Actor target = login(account(Role.USER));
        try (Probe sender = host.socket(); Probe receiver = target.socket()) {
            long request = apply(host, target);
            assertThat(receiver.frame("SOCIAL_FRIEND_REQUEST").path("data").path("requestId").asLong())
                    .isEqualTo(request);
            assertThat(data(target.get("/friends/requests")).get(0).path("fromUserId").asLong()).isEqualTo(host.id);
            expect(host.send(POST, "/friends/requests", Map.of("targetUserId", target.id)), 409, 5001);
            decide(target, request, "REJECT");
            long renewed = apply(target, host);
            assertThat(renewed).isEqualTo(request);
            decide(host, renewed, "ACCEPT");
            assertThat(friendState(target, host.id)).isEqualTo("LOBBY_IDLE");

            JsonNode room = data(host.create("GOMOKU", 2, true));
            String roomCode = room.path("roomCode").asText();
            assertThat(friendState(target, host.id)).isEqualTo("ROOM_WAITING");
            assertThat(stream(data(host.get("/rooms"))).noneMatch(row ->
                    row.path("roomCode").asText().equals(roomCode))).isTrue();
            expect(target.send(POST, "/rooms/" + roomCode + "/join", Map.of()), 403, 4002);

            data(host.send(POST, "/invites", Map.of("friendUserId", target.id)));
            JsonNode notice = receiver.frame("SOCIAL_ROOM_INVITE");
            assertThat(notice.path("data").path("expiresAt").asLong() - notice.path("serverTs").asLong())
                    .isEqualTo(30_000L);
            expect(host.send(POST, "/invites", Map.of("friendUserId", target.id)), 429, 1003);
            String route = "/invites/" + notice.path("data").path("inviteToken").asText() + "/accept";
            expect(host.send(POST, route, null), 410, 5002);
            assertThat(data(target.send(POST, route, null)).path("roomInstanceId"))
                    .isEqualTo(room.path("roomInstanceId"));
            expect(target.send(POST, route, null), 410, 5002);

            JsonNode game = start(sender, receiver);
            assertThat(friendState(target, host.id)).isEqualTo("IN_GAME");
            sender.send("ROOM_LEAVE", Map.of());
            receiver.frame("MATCH_SETTLED");
            await().atMost(Duration.ofSeconds(4)).untilAsserted(() -> {
                assertThat(friendState(target, host.id)).isEqualTo("LOBBY_IDLE");
                assertThat(matchCount(game.path("matchNo").asText())).isEqualTo(1);
            });
            sender.close();
            await().atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                    assertThat(friendState(target, host.id)).isEqualTo("OFFLINE"));
            data(target.send(DELETE, "/friends/" + host.id, null));
            assertThat(data(host.get("/friends")).isEmpty()).isTrue();
        }
    }

    @Test
    void 并发处理在第100个好友处串行拦截() throws Exception {
        Account target = account(Role.USER);
        List<Object[]> accepted = new ArrayList<>();
        for (int index = 0; index < 99; index++) {
            accepted.add(new Object[]{target.id(), account(Role.USER).id()});
        }
        db.batchUpdate("""
                INSERT INTO user_friendship (requester_id, addressee_id, status) VALUES (?, ?, 'ACCEPTED')
                """, accepted);

        Actor first = login(account(Role.USER));
        Actor second = login(account(Role.USER));
        Actor receiver = login(target);
        long left = apply(first, receiver);
        long right = apply(second, receiver);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> receiver.send(POST, decision(left), Map.of("action", "ACCEPT")));
            var b = pool.submit(() -> receiver.send(POST, decision(right), Map.of("action", "ACCEPT")));
            assertThat(List.of(code(a.get()), code(b.get()))).containsExactlyInAnyOrder(0, 5001);
        }

        assertThat(data(receiver.get("/friends")).size()).isEqualTo(100);
        expect(receiver.send(POST, "/friends/requests", Map.of("targetUserId", account(Role.USER).id())), 409, 5001);
    }

    @Test
    void 事务幂等和提交后榜单失效保留混合席位与最快核算成绩() {
        Account user = account(Role.USER);
        Account admin = account(Role.ADMIN);
        Actor player = login(user);
        assertThat(data(player.get("/leaderboards/DRAW_GUESS")).path("myRank").isNull()).isTrue();

        List<Participant> mixed = List.of(
                participant(0, user),
                guest(1),
                participant(2, admin)
        );
        int score = Math.toIntExact(drawScoreCeiling() + 1);
        MatchSettledEvent valid = drawEvent(mixed, EndType.NORMAL, score);
        MatchSettledEvent invalid = event(GameCode.DRAW_GUESS, mixed, EndType.INVALID, "", null);
        MatchSettledEvent guests = event(GameCode.DRAW_GUESS, List.of(guest(0), guest(1)), EndType.NORMAL, "", null);
        MatchSettledEvent admins = event(GameCode.DRAW_GUESS, List.of(participant(0, admin), guest(1)),
                EndType.NORMAL, "", null);
        for (MatchSettledEvent event : List.of(valid, valid, invalid, guests, admins)) {
            events.publishEvent(event);
        }
        awaitWorkers();

        assertThat(matchCount(valid.matchNo())).isOne();
        assertThat(matchCount(invalid.matchNo()) + matchCount(guests.matchNo()) + matchCount(admins.matchNo())).isZero();
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM match_participant
                WHERE match_no = ? AND actor_type = 'GUEST' AND user_id IS NULL AND display_nickname = '同场游客'
                """, Integer.class, valid.matchNo())).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM user_game_stats WHERE user_id = ?",
                Integer.class, admin.id())).isZero();

        JsonNode stats = data(player.get("/stats/me"));
        JsonNode recent = stats.path("recentMatches").get(0);
        assertThat(recent.path("matchNo").asText()).isEqualTo(valid.matchNo());
        assertThat(recent.path("participants").size()).isEqualTo(3);
        assertThat(recent.path("participants").get(1).path("displayNickname").asText()).isEqualTo("同场游客");
        JsonNode card = stream(stats.path("cards"))
                .filter(item -> item.path("gameCode").asText().equals("DRAW_GUESS"))
                .findFirst().orElseThrow();
        assertThat(card.path("validMatches").asInt()).isOne();
        assertThat(card.path("winRate").asInt()).isEqualTo(100);
        assertThat(card.path("totalScore").asInt()).isEqualTo(score);
        JsonNode board = data(player.get("/leaderboards/DRAW_GUESS"));
        assertThat(stream(board.path("entries")).anyMatch(row -> row.path("userId").asLong() == user.id())).isTrue();
        assertThat(board.path("myMetric").asInt()).isEqualTo(score);

        MatchSettledEvent race = event(GameCode.MINESWEEPER, mixed, EndType.NORMAL, "BEGINNER", 20_000);
        for (MatchSettledEvent event : List.of(
                race,
                event(GameCode.MINESWEEPER, mixed, EndType.NORMAL, "BEGINNER", 30_000),
                event(GameCode.MINESWEEPER, mixed, EndType.NORMAL, "BEGINNER", 18_000),
                event(GameCode.MINESWEEPER, mixed, EndType.NORMAL, "INTERMEDIATE", 41_000)
        )) {
            events.publishEvent(event);
            awaitWorkers();
        }
        assertThat(db.queryForObject("""
                SELECT JSON_EXTRACT(pace_samples_json, '$.fixture') = 1 AND in_game_role = 'PLAYER'
                FROM match_participant WHERE match_no = ? AND seat_no = 0
                """, Integer.class, race.matchNo())).isOne();
        assertThat(data(player.get("/leaderboards/MINESWEEPER_BEGINNER")).path("myMetric").asInt()).isEqualTo(18_000);
        assertThat(data(player.get("/leaderboards/MINESWEEPER_INTERMEDIATE")).path("myMetric").asInt())
                .isEqualTo(41_000);
    }

    @Test
    void 明细失败回滚主单后重试仅累计一次() {
        long missingId = -1L - Integer.toUnsignedLong(UUID.randomUUID().hashCode());
        String username = "p5r" + UUID.randomUUID().toString().substring(0, 8);
        Account delayed = new Account(
                missingId,
                username,
                Role.USER
        );
        MatchSettledEvent pending = drawEvent(List.of(participant(0, delayed), guest(1)), EndType.NORMAL, 7);
        long completed = settlements.getThreadPoolExecutor().getCompletedTaskCount();
        events.publishEvent(pending);
        await().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(4)).until(() ->
                settlements.getThreadPoolExecutor().getCompletedTaskCount() > completed);
        assertThat(matchCount(pending.matchNo())).isZero();

        db.update("""
                INSERT INTO sys_user (id, username, password_hash, nickname, role) VALUES (?, ?, ?, ?, 'USER')
                """, missingId, username, PASSWORD_HASH, "重试测试");
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(matchCount(pending.matchNo())).isOne());
        assertThat(db.queryForObject("""
                SELECT valid_matches FROM user_game_stats WHERE user_id = ? AND game_code = 'DRAW_GUESS'
                """, Integer.class, missingId)).isOne();
    }

    @Test
    void 五榜入榜门槛并列排序与前50外本人排名() {
        Account a = account(Role.USER);
        Account b = account(Role.USER);
        Account excluded = account(Role.USER);
        Account admin = account(Role.ADMIN);
        long baseScore = drawScoreCeiling() + 1;
        LocalDateTime early = LocalDateTime.of(2026, 11, 25, 12, 0);
        seed(a, GameCode.GOMOKU, 20, 10, 0, null, null);
        seed(b, GameCode.GOMOKU, 10, 5, 0, null, null);
        seed(excluded, GameCode.GOMOKU, 9, 9, 0, null, null);
        seed(admin, GameCode.GOMOKU, 20, 20, 0, null, null);
        seed(a, GameCode.DRAW_GUESS, 8, 0, baseScore, null, null);
        seed(b, GameCode.DRAW_GUESS, 7, 0, baseScore, null, null);
        seed(excluded, GameCode.DRAW_GUESS, 7, 0, 0, null, null);
        seed(a, GameCode.UNDERCOVER, 5, 3, 0, null, null);
        seed(b, GameCode.UNDERCOVER, 4, 3, 0, null, null);
        seed(excluded, GameCode.UNDERCOVER, 2, 2, 0, null, null);
        seed(a, GameCode.MINESWEEPER, 1, 1, 0, 7000, early.plusHours(1));
        seed(b, GameCode.MINESWEEPER, 1, 1, 0, 7000, early);
        seed(excluded, GameCode.MINESWEEPER, 1, 1, 0, null, null);

        Actor viewer = login(b);
        boards.invalidateAll();
        assertRanking(viewer, "GOMOKU", a.id(), b.id(), excluded.id());
        assertRanking(viewer, "DRAW_GUESS", b.id(), a.id(), excluded.id());
        assertRanking(viewer, "UNDERCOVER", b.id(), a.id(), excluded.id());
        assertRanking(viewer, "MINESWEEPER_BEGINNER", b.id(), a.id(), excluded.id());
        assertRanking(viewer, "MINESWEEPER_INTERMEDIATE", b.id(), a.id(), excluded.id());
        assertThat(stream(data(viewer.get("/leaderboards/GOMOKU")).path("entries"))
                .noneMatch(row -> row.path("userId").asLong() == admin.id())).isTrue();

        for (int index = 0; index < 52; index++) {
            seed(account(Role.USER), GameCode.DRAW_GUESS, 1, 1, baseScore + 1 + index, null, null);
        }
        data(login(admin).send(POST, "/admin/leaderboards/refresh", null));
        JsonNode refreshed = data(viewer.get("/leaderboards/DRAW_GUESS"));
        assertThat(stream(refreshed.path("entries")).map(row -> row.path("userId").asLong()).toList())
                .hasSize(50)
                .doesNotContain(b.id());
        assertThat(refreshed.path("myRank").asLong()).isGreaterThan(50L);
        assertThat(refreshed.path("myMetric").asLong()).isEqualTo(baseScore);
    }

    private long drawScoreCeiling() {
        return db.queryForObject("""
                SELECT COALESCE(MAX(total_score), 0) FROM user_game_stats WHERE game_code = 'DRAW_GUESS'
                """, Long.class);
    }

    private void assertRanking(
            Actor viewer,
            String board,
            long first,
            long second,
            long excluded
    ) {
        JsonNode payload = data(viewer.get("/leaderboards/" + board));
        List<Long> ranked = stream(payload.path("entries")).map(row -> row.path("userId").asLong()).toList();
        assertThat(ranked).doesNotContain(excluded).containsSubsequence(first, second);
    }

    private void seed(
            Account account,
            GameCode game,
            int matches,
            int wins,
            long score,
            Integer time,
            LocalDateTime achieved
    ) {
        db.update("""
                INSERT INTO user_game_stats (
                  user_id, game_code, valid_matches, win_matches, total_score,
                  best_beginner_ms, best_beginner_at, best_intermediate_ms, best_intermediate_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, account.id(), game.name(), matches, wins, score, time, achieved, time, achieved);
    }

    private void awaitWorkers() {
        await().pollDelay(Duration.ofMillis(400)).atMost(Duration.ofSeconds(5)).until(() ->
                settlements.getActiveCount() == 0 && settlements.getThreadPoolExecutor().getQueue().isEmpty());
    }

    private MatchSettledEvent event(
            GameCode code,
            List<Participant> seats,
            EndType endType,
            String difficulty,
            Integer finish
    ) {
        return resultEvent(
                code,
                seats,
                endType,
                difficulty,
                finish,
                0
        );
    }

    private MatchSettledEvent drawEvent(
            List<Participant> seats,
            EndType endType,
            int score
    ) {
        return resultEvent(
                GameCode.DRAW_GUESS,
                seats,
                endType,
                "",
                null,
                score
        );
    }

    private MatchSettledEvent resultEvent(
            GameCode code,
            List<Participant> seats,
            EndType endType,
            String difficulty,
            Integer finish,
            int score
    ) {
        long now = System.currentTimeMillis();
        List<PlayerResult> outcomes = seats.stream().map(player -> new PlayerResult(
                player.seatNo(),
                code == GameCode.MINESWEEPER ? null : "PLAYER",
                player.seatNo() + 1,
                player.seatNo() == 0 ? Outcome.WIN : code == GameCode.MINESWEEPER ? Outcome.DNF : Outcome.LOSE,
                player.seatNo() == 0 ? score : 0,
                player.seatNo() == 0 ? finish : null,
                code == GameCode.MINESWEEPER ? 0 : null,
                player.seatNo() == 0 ? finish : null,
                code == GameCode.MINESWEEPER ? json.createObjectNode().put("fixture", 1) : null,
                false
        )).toList();
        return new MatchSettledEvent(
                "123456",
                code,
                new MatchStartContext(
                        "P5_" + UUID.randomUUID(),
                        now - 60_000,
                        seats
                ),
                now,
                new Settlement(
                        endType,
                        json.createObjectNode().put("difficulty", difficulty),
                        outcomes
                )
        );
    }

    private Participant participant(int seat, Account account) {
        return new Participant(
                seat,
                "U_" + account.id(),
                account.id(),
                account.role(),
                "验收账号",
                "avatar_01"
        );
    }

    private Participant guest(int seat) {
        return new Participant(
                seat,
                "G_FIXTURE_" + seat,
                null,
                Role.GUEST,
                "同场游客",
                "avatar_02"
        );
    }

    @Test
    void 后台词库目录强拆禁言封禁与只读审计() throws Exception {
        Actor admin = login(account(Role.ADMIN));
        verifyWords(admin);
        verifyLiveDraw(admin);
        verifyRooms(admin);
        verifyModeration(admin);
        verifyLoginRace(admin);

        JsonNode logs = data(admin.get("/admin/audit-logs?page=1&size=100")).path("items");
        assertThat(stream(logs).map(row -> row.path("actionType").asText()).toList())
                .contains("WORD_CHANGE", "GAME_TOGGLE", "ROOM_FORCE_DISMISS", "USER_MUTE", "USER_BAN", "USER_UNBAN");
        assertThat(admin.send(DELETE, "/admin/audit-logs/" + logs.get(0).path("id").asLong(), null)
                .getStatusCode().is2xxSuccessful()).isFalse();
    }

    @Test
    void 管理员本人和其他管理员不能被禁言或封禁() {
        Actor admin = login(account(Role.ADMIN));
        Actor other = login(account(Role.ADMIN));
        Map<String, String> moderation = Map.of("durationType", "24H", "reason", "管理员保护验收");

        for (Actor target : List.of(admin, other)) {
            String route = "/admin/users/" + target.id;
            for (String action : List.of("mute", "ban")) {
                var response = admin.send(POST, route + "/" + action, moderation);
                expect(response, 409, 7001);
                assertThat(response.getBody().path("message").asText())
                        .isEqualTo("不能对管理员账号执行禁言或封禁");
            }

            assertThat(db.queryForMap("""
                    SELECT status, mute_until, ban_until, ban_reason FROM sys_user WHERE id = ?
                    """, target.id))
                    .containsEntry("status", "NORMAL")
                    .containsEntry("mute_until", null)
                    .containsEntry("ban_until", null)
                    .containsEntry("ban_reason", null);
            assertThat(db.queryForObject(
                    """
                    SELECT COUNT(*) FROM admin_audit_log
                    WHERE target_type = 'USER' AND target_id = ? AND action_type IN ('USER_MUTE', 'USER_BAN')
                    """,
                    Long.class,
                    Long.toString(target.id)
            )).isZero();
            assertThat(data(target.get("/users/me")).path("userId").asLong()).isEqualTo(target.id);
            assertThat(data(target.get("/admin/rooms")).path("rooms").isArray()).isTrue();
        }
    }

    private void verifyWords(Actor admin) {
        String drawPath = "/admin/words/draw-guess";
        Map<String, Object> word = Map.of("wordText", "验收白鹭", "category", "验收", "enabled", true);
        long id = data(admin.send(POST, drawPath, word)).path("id").asLong();
        try {
            var frozen = drawWords.drawGuessEnabled();
            assertThat(frozen).anyMatch(entry -> entry.text().equals("验收白鹭"));
            expect(admin.send(POST, drawPath, word), 409, 7001);
            JsonNode listed = data(admin.get(drawPath + "?enabled=true&page=1&size=20"));
            assertThat(listed.path("total").asLong()).isGreaterThan(0);
            data(admin.send(PUT, drawPath + "/" + id,
                    Map.of("wordText", "验收白鹭", "category", "验收", "enabled", false)));
            assertThat(drawWords.drawGuessEnabled()).noneMatch(entry -> entry.text().equals("验收白鹭"));
            assertThat(frozen).anyMatch(entry -> entry.text().equals("验收白鹭"));
        } finally {
            data(admin.send(DELETE, drawPath + "/" + id, null));
        }

        String pairPath = "/admin/words/undercover";
        long pairId = data(admin.send(POST, pairPath, Map.of(
                "wordA", "验收花生",
                "wordB", "验收杏仁",
                "category", "验收",
                "enabled", true
        ))).path("id").asLong();
        var frozen = pairs.undercoverEnabled();
        try {
            assertThat(frozen).anyMatch(pair -> pair.wordA().equals("验收花生"));
            expect(admin.send(POST, pairPath, Map.of(
                    "wordA", "验收杏仁",
                    "wordB", "验收花生",
                    "category", "验收"
            )), 409, 7001);
        } finally {
            data(admin.send(DELETE, pairPath + "/" + pairId, null));
        }
        assertThat(pairs.undercoverEnabled()).noneMatch(pair -> pair.wordA().equals("验收花生"));
        assertThat(frozen).anyMatch(pair -> pair.wordA().equals("验收花生"));
    }

    private void verifyLiveDraw(Actor admin) {
        Actor host = login(account(Role.USER));
        Actor other = client.guest("画猜游客");
        try (Probe lead = host.socket(); Probe mate = other.socket()) {
            String code = data(host.create("DRAW_GUESS", 2, false)).path("roomCode").asText();
            data(other.send(POST, "/rooms/" + code + "/join", null));
            JsonNode candidates = start(lead, mate).path("candidateWords");
            assertThat(candidates.size()).isEqualTo(3);
            String selected = candidates.get(0).asText();
            Map<String, Object> row = db.queryForMap("""
                    SELECT id, category FROM word_draw_guess WHERE word_text = ?
                    """, selected);
            String route = "/admin/words/draw-guess/" + row.get("id");
            try {
                data(admin.send(PUT, route, Map.of(
                        "wordText", selected,
                        "category", row.get("category"),
                        "enabled", false
                )));
                assertThat(drawWords.drawGuessEnabled().stream().noneMatch(entry -> entry.text().equals(selected)))
                        .isTrue();
                String request = lead.send("ROOM_SYNC", Map.of("roomCode", code));
                JsonNode resynced = lead.frame(frame -> frame.path("type").asText().equals("GAME_SNAPSHOT")
                        && frame.path("reqId").asText().equals(request)).path("data").path("candidateWords");
                assertThat(candidates.equals(resynced)).isTrue();
            } finally {
                data(admin.send(PUT, route, Map.of(
                        "wordText", selected,
                        "category", row.get("category"),
                        "enabled", true
                )));
                data(admin.send(POST, "/admin/rooms/" + code + "/dismiss", Map.of("reason", "冻结词库验收")));
            }
        }
    }

    private void verifyRooms(Actor admin) {
        Actor host = login(account(Role.USER));
        Actor mate = client.guest("在座游客");
        Actor viewer = client.guest("观战游客");
        Actor waiting = login(account(Role.USER));
        Actor ready = client.guest("等待游客");
        try (Probe lead = host.socket(); Probe player = mate.socket(); Probe spectator = viewer.socket();
             Probe waitingHost = waiting.socket(); Probe pendingPlayer = ready.socket()) {
            String active = data(host.create("GOMOKU", 2, false)).path("roomCode").asText();
            data(mate.send(POST, "/rooms/" + active + "/join", null));
            data(viewer.send(POST, "/rooms/" + active + "/spectate", null));
            JsonNode game = start(lead, player);
            String match = game.path("matchNo").asText();

            String pending = data(waiting.create("GOMOKU", 2, false)).path("roomCode").asText();
            data(ready.send(POST, "/rooms/" + pending + "/join", null));
            pendingPlayer.send("ROOM_READY_SET", Map.of("ready", true));
            waitingHost.frame(frame -> frame.path("data").path("state").asText().equals("READY"));
            data(admin.send(PUT, "/admin/games/GOMOKU", Map.of("status", "MAINTENANCE")));
            try {
                assertThat(data(host.get("/rooms/current")).path("roomState").asText()).isEqualTo("PLAYING");
                expect(client.guest("新建游客").create("GOMOKU", 2, false), 409, 4008);
                String attempt = waitingHost.send("ROOM_START_GAME", Map.of());
                assertThat(waitingHost.frame(frame -> frame.path("reqId").asText().equals(attempt))
                        .path("code").asInt()).isEqualTo(4008);
                Probe black = game.path("blackActorId").asText().equals("U_" + host.id) ? lead : player;
                black.send("GAME_CMD", Map.of("cmd", "PLACE_STONE", "x", 7, "y", 7));
                lead.frame(frame -> frame.path("data").path("eventType").asText().equals("STONE_PLACED"));
                assertThat(data(admin.get("/admin/rooms")).path("rooms").size()).isGreaterThanOrEqualTo(2);

                String dismiss = "/admin/rooms/" + active + "/dismiss";
                expect(admin.send(POST, dismiss, Map.of("reason", " ")), 400, 1001);
                data(admin.send(POST, dismiss, Map.of("reason", "强拆验收")));
                assertThat(lead.frame("ROOM_FORCE_DISMISSED").path("data").path("reason").asText())
                        .isEqualTo("强拆验收");
                player.frame("ROOM_FORCE_DISMISSED");
                spectator.frame("ROOM_FORCE_DISMISSED");
                assertThat(data(host.get("/rooms/current")).isNull()).isTrue();
                assertThat(lead.saw("MATCH_SETTLED")).isFalse();
                assertThat(matchCount(match)).isZero();
            } finally {
                data(admin.send(PUT, "/admin/games/GOMOKU", Map.of("status", "OPEN")));
            }
        }

        Actor from = login(account(Role.USER));
        Actor to = login(account(Role.USER));
        decide(to, apply(from, to), "ACCEPT");
        try (Probe sender = from.socket(); Probe receiver = to.socket()) {
            String room = data(from.create("GOMOKU", 2, false)).path("roomCode").asText();
            data(from.send(POST, "/invites", Map.of("friendUserId", to.id)));
            String token = receiver.frame("SOCIAL_ROOM_INVITE").path("data").path("inviteToken").asText();
            data(admin.send(POST, "/admin/rooms/" + room + "/dismiss", Map.of("reason", "作废邀约")));
            sender.frame("ROOM_FORCE_DISMISSED");
            expect(to.send(POST, "/invites/" + token + "/accept", null), 410, 5002);
        }
    }

    private void verifyModeration(Actor admin) throws Exception {
        Actor host = login(account(Role.USER));
        Actor muted = login(account(Role.USER));
        Actor banned = login(account(Role.USER));
        try (Probe lead = host.socket(); Probe voice = muted.socket(); Probe kick = banned.socket()) {
            String room = data(host.create("UNDERCOVER", 3, false)).path("roomCode").asText();
            data(muted.send(POST, "/rooms/" + room + "/join", null));
            data(banned.send(POST, "/rooms/" + room + "/join", null));
            voice.send("ROOM_READY_SET", Map.of("ready", true));
            start(lead, kick);

            String mute = "/admin/users/" + muted.id + "/mute";
            data(admin.send(POST, mute, Map.of("durationType", "1H", "reason", "禁言验收")));
            assertThat(voice.frame(frame -> frame.path("data").path("reason").asText().equals("LEFT"))
                    .path("type").asText()).isEqualTo("ROOM_STATE_CHANGED");
            assertThat(lead.frame(frame -> frame.path("data").path("eventType").asText()
                    .equals("UNDERCOVER_PLAYER_ELIMINATED")).path("data").path("reason").asText())
                    .isEqualTo("USER_MUTED");
            assertThat(data(muted.get("/rooms/current")).isNull()).isTrue();
            expect(muted.send(POST, "/rooms/" + room + "/join", null), 403, 2005);

            String account = "/admin/users/" + banned.id;
            data(admin.send(POST, account + "/ban", Map.of("durationType", "24H", "reason", "封禁验收")));
            assertThat(kick.frame("SYS_ACCOUNT_BANNED").path("data").path("banReason").asText()).isEqualTo("封禁验收");
            assertThat(kick.closeCode.get(4, TimeUnit.SECONDS)).isEqualTo(4003);
            expect(banned.get("/rooms/current"), 401, 2001);
            expect(client.loginResponse(banned.username), 403, 2003);
            data(admin.send(POST, account + "/unban", Map.of("reason", "解封验收")));
            expect(banned.get("/rooms/current"), 401, 2001);
            assertThat(data(client.loginResponse(banned.username)).path("role").asText()).isEqualTo("USER");
            JsonNode page = data(admin.get("/admin/users?role=USER&keyword=" + muted.username));
            assertThat(page.path("total").asLong()).isOne();
            assertThat(page.path("items").get(0).has("passwordHash")).isFalse();
        }
    }

    private void verifyLoginRace(Actor admin) throws Exception {
        Account subject = account(Role.USER);
        String route = "/admin/users/" + subject.id() + "/ban";
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var signIn = executor.submit(() -> client.loginResponse(subject.username()));
            var ban = executor.submit(() -> admin.send(POST, route, Map.of(
                    "durationType", "24H",
                    "reason", "并发登录验收"
            )));
            data(ban.get(5, TimeUnit.SECONDS));
            var login = signIn.get(5, TimeUnit.SECONDS);
            if (login.getStatusCode().is2xxSuccessful()) {
                String token = data(login).path("accessToken").asText();
                Actor revoked = client.new Actor(
                        subject.id(),
                        subject.username(),
                        token
                );
                expect(revoked.get("/rooms/current"), 401, 2001);
            } else {
                expect(login, 403, 2003);
            }
        }
    }

    private Account account(Role role) {
        String username = "p5" + UUID.randomUUID().toString().substring(0, 12).replace("-", "");
        db.update("""
                INSERT INTO sys_user (username, password_hash, nickname, role) VALUES (?, ?, ?, ?)
                """, username, PASSWORD_HASH, "验收账号", role.name());
        Long id = db.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        return new Account(id, username, role);
    }

    private Actor login(Account account) {
        return client.login(account.id(), account.username());
    }

    private long apply(Actor from, Actor to) {
        return data(from.send(POST, "/friends/requests", Map.of("targetUserId", to.id))).path("requestId").asLong();
    }

    private void decide(
            Actor target,
            long id,
            String action
    ) {
        data(target.send(POST, decision(id), Map.of("action", action)));
    }

    private String decision(long id) {
        return "/friends/requests/" + id + "/handle";
    }

    private String friendState(Actor viewer, long id) {
        return stream(data(viewer.get("/friends")))
                .filter(row -> row.path("userId").asLong() == id)
                .findFirst().orElseThrow()
                .path("onlineState").asText();
    }

    private JsonNode start(Probe host, Probe other) {
        other.send("ROOM_READY_SET", Map.of("ready", true));
        host.frame(frame -> frame.path("data").path("state").asText().equals("READY"));
        host.send("ROOM_START_GAME", Map.of());
        return host.frame("GAME_SNAPSHOT").path("data");
    }

    private int matchCount(String match) {
        return db.queryForObject("SELECT COUNT(*) FROM match_record WHERE match_no = ?", Integer.class, match);
    }

    private Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private record Account(long id, String username, Role role) {
    }
}
