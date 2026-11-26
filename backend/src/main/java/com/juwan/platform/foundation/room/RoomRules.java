package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.InputSanitizer;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 权威校验建房及规则更新字段，客户端只能设置该游戏允许的选项。 */
@Component
public class RoomRules {

    private static final Pattern PASSWORD = Pattern.compile("[0-9]{4,6}");
    private static final Set<Integer> GOMOKU_LIMITS = Set.of(
            30,
            45,
            60
    );
    private static final Set<String> DIFFICULTIES = Set.of("BEGINNER", "INTERMEDIATE");

    private final SensitiveWordDfaFilter words;
    private final ObjectMapper json;
    private final boolean fixtureEnabled;

    public RoomRules(
            SensitiveWordDfaFilter words,
            ObjectMapper json,
            @Value("${app.testing.fixture-enabled:false}") boolean fixtureEnabled
    ) {
        this.words = words;
        this.json = json;
        this.fixtureEnabled = fixtureEnabled;
    }

    Settings create(GameCatalog.Game game, JsonNode input) {
        JsonNode defaults = game.defaultConfig();
        int playerLimit = integer(
                input,
                "maxPlayers",
                defaults.path("maxPlayers").asInt(game.maxPlayers())
        );
        return settings(
                game.gameCode(),
                game.minPlayers(),
                game.maxPlayers(),
                playerLimit,
                text(
                        input,
                        "roomName",
                        null
                ),
                bool(
                        input,
                        "allowSpectate",
                        true
                ),
                input.path("ruleConfig"),
                defaults,
                null
        );
    }

    Settings update(RoomContext room, JsonNode input) {
        int playerLimit = integer(
                input,
                "maxPlayers",
                room.maxPlayers
        );
        if (playerLimit < room.seats.size()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "最大人数不能小于当前在座人数");
        }

        return settings(
                room.gameCode,
                room.minPlayers,
                room.playerLimit,
                playerLimit,
                text(
                        input,
                        "roomName",
                        room.roomName
                ),
                bool(
                        input,
                        "allowSpectate",
                        room.allowSpectate
                ),
                input.path("ruleConfig"),
                json.valueToTree(room.ruleConfig),
                room.testFixture()
        );
    }

    String password(JsonNode input) {
        boolean privateRoom = bool(
                input,
                "isPrivate",
                false
        );
        if (!privateRoom) {
            return null;
        }
        String password = text(
                input,
                "roomPassword",
                null
        );
        if (password == null || !PASSWORD.matcher(password).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "私有房密码须为 4~6 位数字");
        }
        return password;
    }

    void verifyStart(RoomContext room) {
        if (room.gameCode == GameCode.UNDERCOVER) {
            checkUndercover(
                    room.seats.size(),
                    (Integer) room.ruleConfig.get("undercoverCount"),
                    (Boolean) room.ruleConfig.get("enableBlankRole")
            );
        }
    }

    private Settings settings(
            GameCode code,
            int min,
            int max,
            int playerLimit,
            String rawName,
            boolean spectator,
            JsonNode config,
            JsonNode defaults,
            JsonNode previousFixture
    ) {
        if (playerLimit < min || playerLimit > max) {
            throw new BizException(ErrorCode.PARAM_INVALID, "房间人数超出该游戏允许范围");
        }
        if (!config.isMissingNode() && !config.isObject()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "规则配置不合法");
        }

        String name = InputSanitizer.sanitize(rawName);
        if (name == null
                || name.codePoints().allMatch(point -> Character.isWhitespace(point) || Character.isSpaceChar(point))
                || name.codePointCount(0, name.length()) > 16) {
            throw new BizException(ErrorCode.PARAM_INVALID, "房间名称须为 1~16 字");
        }
        words.requireClean(name);

        Map<String, Object> sanitized = config(
                code,
                playerLimit,
                config,
                defaults
        );
        JsonNode testFixture = checkedFixture(code, config.path("testFixture"), previousFixture);
        config.fieldNames().forEachRemaining(key -> {
            if (!sanitized.containsKey(key)
                    && !key.equals("testFixture")
                    && !(code == GameCode.DRAW_GUESS && key.equals("maxRounds") && config.get(key).isNull())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "存在不支持的房间规则");
            }
        });
        return new Settings(
                name,
                spectator,
                playerLimit,
                sanitized,
                testFixture
        );
    }

    private JsonNode checkedFixture(
            GameCode code,
            JsonNode fixture,
            JsonNode previousFixture
    ) {
        if (fixture.isMissingNode()) {
            return previousFixture;
        }
        if (!fixtureEnabled || (code != GameCode.UNDERCOVER && code != GameCode.MINESWEEPER)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "当前房间不可使用测试夹具");
        }
        if (!fixture.isNull() && !fixture.isObject()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "测试夹具必须是对象");
        }
        // 独立于公开规则保存，避免房间快照暴露固定座位、词对或雷图。
        return fixture.isNull() ? null : fixture.deepCopy();
    }

    private Map<String, Object> config(
            GameCode code,
            int players,
            JsonNode input,
            JsonNode defaults
    ) {
        return switch (code) {
            case GOMOKU -> {
                int seconds = integer(
                        input,
                        "stepLimitSec",
                        defaults == null ? 45 : defaults.path("stepLimitSec").asInt(45)
                );
                if (!GOMOKU_LIMITS.contains(seconds)) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "步时须为 30、45 或 60 秒");
                }
                yield Map.of("stepLimitSec", seconds);
            }
            case DRAW_GUESS -> {
                JsonNode rounds = input.path("maxRounds");
                if (rounds.isMissingNode() && defaults != null) {
                    rounds = defaults.path("maxRounds");
                }
                // 自动轮数取实际开局人数，建房时的上限可能大于最终在座人数。
                if (rounds.isMissingNode() || rounds.isNull()) {
                    yield Map.of();
                }
                if (!rounds.isIntegralNumber() || !rounds.canConvertToInt()
                        || rounds.intValue() < 1 || rounds.intValue() > 3) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "画猜大轮数须为 1~3");
                }
                yield Map.of("maxRounds", rounds.intValue());
            }
            case UNDERCOVER -> {
                int undercover = integer(
                        input,
                        "undercoverCount",
                        defaults == null ? 1 : defaults.path("undercoverCount").asInt(1)
                );
                boolean blank = bool(
                        input,
                        "enableBlankRole",
                        defaults != null && defaults.path("enableBlankRole").asBoolean(false)
                );
                checkUndercover(
                        players,
                        undercover,
                        blank
                );
                yield Map.of(
                        "undercoverCount", undercover,
                        "enableBlankRole", blank
                );
            }
            case MINESWEEPER -> {
                String difficulty = text(
                        input,
                        "difficulty",
                        defaults == null ? "BEGINNER" : defaults.path("difficulty").asText("BEGINNER")
                );
                if (!DIFFICULTIES.contains(difficulty)) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "扫雷难度不合法");
                }
                yield Map.of("difficulty", difficulty);
            }
        };
    }

    private void checkUndercover(
            int players,
            int undercover,
            boolean blank
    ) {
        if (undercover != 1 && (undercover != 2 || players != 6 || blank)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "仅 6 人且关闭白板时允许 2 名卧底");
        }
        if (blank && players < 4) {
            throw new BizException(ErrorCode.PARAM_INVALID, "开启白板角色至少需要 4 名玩家");
        }
    }

    static String text(
            JsonNode input,
            String key,
            String fallback
    ) {
        JsonNode value = input.path(key);
        if (value.isMissingNode()) {
            return fallback;
        }
        if (!value.isTextual()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return value.textValue();
    }

    static boolean bool(
            JsonNode input,
            String key,
            boolean fallback
    ) {
        JsonNode value = input.path(key);
        if (value.isMissingNode()) {
            return fallback;
        }
        if (!value.isBoolean()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return value.booleanValue();
    }

    private int integer(
            JsonNode input,
            String key,
            int fallback
    ) {
        JsonNode value = input.path(key);
        if (value.isMissingNode()) {
            return fallback;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return value.intValue();
    }

    record Settings(
            String roomName,
            boolean allowSpectate,
            int maxPlayers,
            Map<String, Object> ruleConfig,
            JsonNode testFixture
    ) {
    }
}
