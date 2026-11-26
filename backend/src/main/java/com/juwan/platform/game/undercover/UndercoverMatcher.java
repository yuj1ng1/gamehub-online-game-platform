package com.juwan.platform.game.undercover;

import com.fasterxml.jackson.databind.JsonNode;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.game.undercover.WordSnapshotProvider.WordPair;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.random.RandomGenerator;

/** 发词配位及阵营裁决，结果在房间锁内冻结，不依赖传输层。 */
final class UndercoverMatcher {

    private UndercoverMatcher() {
    }

    static Deal deal(
            List<Integer> seats,
            int undercoverCount,
            boolean blankEnabled,
            List<WordPair> enabledPairs,
            Fixture fixture,
            RandomGenerator random
    ) {
        if (enabledPairs.isEmpty()) {
            throw new BizException(ErrorCode.WORD_STOCK_INSUFFICIENT);
        }

        WordPair pair = fixture.pair();
        if (pair == null) {
            pair = enabledPairs.get(random.nextInt(enabledPairs.size()));
        }
        boolean swap = fixture.swapWords() == null ? random.nextBoolean() : fixture.swapWords();

        Set<Integer> undercovers = new LinkedHashSet<>(fixture.undercoverSeats());
        Integer blankSeat = fixture.blankSeat();
        List<Integer> freeSeats = new ArrayList<>(seats);
        freeSeats.removeAll(undercovers);
        freeSeats.remove(blankSeat);
        while (undercovers.size() < undercoverCount) {
            undercovers.add(freeSeats.remove(random.nextInt(freeSeats.size())));
        }
        if (blankEnabled && blankSeat == null) {
            blankSeat = freeSeats.get(random.nextInt(freeSeats.size()));
        }
        return new Deal(
                swap ? pair.wordB() : pair.wordA(),
                swap ? pair.wordA() : pair.wordB(),
                Set.copyOf(undercovers),
                blankSeat,
                fixture.firstSpeakerSeat()
        );
    }

    static Set<Faction> winners(Iterable<UndercoverState.Player> players) {
        int civilians = 0;
        int undercovers = 0;
        int blanks = 0;
        for (var player : players) {
            if (!player.alive) {
                continue;
            }
            switch (player.faction) {
                case CIVILIAN -> civilians++;
                case UNDERCOVER -> undercovers++;
                case BLANK -> blanks++;
            }
        }

        if (undercovers == 0 && blanks == 0) {
            return Set.of(Faction.CIVILIAN);
        }
        if (undercovers > 0 && blanks == 0 && undercovers >= civilians) {
            return Set.of(Faction.UNDERCOVER);
        }
        if (blanks > 0 && undercovers == 0 && blanks >= civilians) {
            return Set.of(Faction.BLANK);
        }
        if (civilians == 0 && undercovers > 0 && blanks > 0) {
            return Set.of(Faction.UNDERCOVER, Faction.BLANK);
        }
        return Set.of();
    }

    enum Faction {
        CIVILIAN,
        UNDERCOVER,
        BLANK
    }

    record Deal(
            String civilianWord,
            String undercoverWord,
            Set<Integer> undercoverSeats,
            Integer blankSeat,
            Integer firstSpeakerSeat
    ) {

        Faction factionAt(int seat) {
            if (blankSeat != null && blankSeat == seat) {
                return Faction.BLANK;
            }
            return undercoverSeats.contains(seat) ? Faction.UNDERCOVER : Faction.CIVILIAN;
        }
    }

    /** 只解析房间底座在显式启用时保留的测试配置。 */
    record Fixture(
            WordPair pair,
            List<Integer> undercoverSeats,
            Integer blankSeat,
            Integer firstSpeakerSeat,
            Boolean swapWords
    ) {

        static Fixture read(
                JsonNode fixture,
                List<Integer> seats,
                int undercoverCount,
                boolean blankEnabled
        ) {
            List<Integer> assigned = new ArrayList<>();
            JsonNode fixedUndercover = fixture.path("undercoverSeatNos");
            if (!fixedUndercover.isMissingNode()) {
                if (!fixedUndercover.isArray() || fixedUndercover.size() != undercoverCount) {
                    throw badFixture("固定卧底座位数须等于本局卧底人数");
                }
                for (JsonNode entry : fixedUndercover) {
                    Integer seat = readSeat(entry, seats);
                    if (assigned.contains(seat)) {
                        throw badFixture("固定卧底座位不可重复");
                    }
                    assigned.add(seat);
                }
            }

            Integer blankSeat = readSeat(fixture.path("blankSeatNo"), seats);
            if (blankSeat != null && (!blankEnabled || assigned.contains(blankSeat))) {
                throw badFixture("固定白板须启用白板角色并占独立座位");
            }
            JsonNode swap = fixture.path("swapWords");
            if (!swap.isMissingNode() && !swap.isBoolean()) {
                throw badFixture("swapWords 必须是布尔值");
            }
            return new Fixture(
                    readPair(fixture),
                    List.copyOf(assigned),
                    blankSeat,
                    readSeat(fixture.path("firstSpeakerSeat"), seats),
                    swap.isMissingNode() ? null : swap.booleanValue()
            );
        }

        private static Integer readSeat(JsonNode entry, List<Integer> seats) {
            if (entry.isMissingNode()) {
                return null;
            }
            if (!entry.isIntegralNumber() || !entry.canConvertToInt() || !seats.contains(entry.intValue())) {
                throw badFixture("夹具指定的座位必须实际在座");
            }
            return entry.intValue();
        }

        private static WordPair readPair(JsonNode fixture) {
            if (!fixture.has("wordA") && !fixture.has("wordB")) {
                return null;
            }
            String wordA = fixture.path("wordA").textValue();
            String wordB = fixture.path("wordB").textValue();
            if (!validWord(wordA) || !validWord(wordB) || wordA.equalsIgnoreCase(wordB)) {
                throw badFixture("固定词对须包含两个不同的 1～16 字词");
            }
            return new WordPair(wordA, wordB);
        }

        private static boolean validWord(String word) {
            return word != null && !word.isBlank() && word.codePointCount(0, word.length()) <= 16;
        }

        private static BizException badFixture(String detail) {
            return new BizException(ErrorCode.PARAM_INVALID, detail);
        }
    }
}
