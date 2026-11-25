package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/** 有效对局的不可变结算事件，由后续阶段的异步监听器消费。 */
public record MatchSettledEvent(
        String roomCode,
        GameCode gameCode,
        MatchStartContext start,
        long endedAtTs,
        Settlement result
) {

    public String matchNo() {
        return start.matchNo();
    }

    /** INVALID 供引擎表示无效局，底座仅展示并切换房态。 */
    public enum EndType {
        NORMAL,
        EARLY_END,
        INVALID
    }

    /** 结算摘要供持久化消费，游戏客户端快照由引擎独立生成。 */
    public record Settlement(
            EndType endType,
            JsonNode summary,
            List<PlayerResult> results
    ) {

        public Settlement {
            summary = summary == null ? null : summary.deepCopy();
            results = List.copyOf(results);
        }

        @Override
        public JsonNode summary() {
            return summary == null ? null : summary.deepCopy();
        }
    }

    /** 单局玩家结果按冻结名单中的 seatNo 关联。 */
    public record PlayerResult(
            int seatNo,
            String inGameRole,
            int rankNo,
            Outcome outcome,
            int scoreValue,
            Integer durationScoreMs,
            Integer mineHits,
            Integer actualFinishMs,
            JsonNode paceSamples,
            boolean forfeit
    ) {

        public PlayerResult {
            paceSamples = paceSamples == null ? null : paceSamples.deepCopy();
        }

        @Override
        public JsonNode paceSamples() {
            return paceSamples == null ? null : paceSamples.deepCopy();
        }
    }

    /** 与对局参与者表一致的结果类别。 */
    public enum Outcome {
        WIN,
        LOSE,
        DRAW,
        DNF
    }
}
