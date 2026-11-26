package com.juwan.platform.game.minesweeper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 房间锁内按服务端时间记录安全格进度，只输出聚合数据。 */
final class PaceTracker {

    static final int SAMPLE_INTERVAL_MS = 5_000;
    private static final List<Integer> MILESTONES = List.of(
            25,
            50,
            75,
            100
    );

    private final int totalSafe;
    private final Map<Integer, Integer> milestones = new LinkedHashMap<>();
    private final List<Sample> samples = new ArrayList<>(List.of(new Sample(0, 0)));
    private final List<Integer> hitTimestampsMs = new ArrayList<>();

    PaceTracker(int totalSafe) {
        this.totalSafe = totalSafe;
    }

    void progress(int revealed, int elapsedMs) {
        for (int percent : MILESTONES) {
            if (revealed * 100 >= totalSafe * percent) {
                milestones.putIfAbsent(percent, elapsedMs);
            }
        }
    }

    void sample(int revealed, int elapsedMs) {
        Sample sample = new Sample(elapsedMs, progressPct(revealed, totalSafe));
        if (samples.getLast().elapsedMs() == elapsedMs) {
            samples.set(samples.size() - 1, sample);
        } else {
            samples.add(sample);
        }
    }

    void hit(int elapsedMs) {
        hitTimestampsMs.add(elapsedMs);
    }

    Stats snapshot() {
        return new Stats(
                Map.copyOf(milestones),
                List.copyOf(samples),
                List.copyOf(hitTimestampsMs)
        );
    }

    static double progressPct(int revealed, int totalSafe) {
        return Math.round(1000.0 * revealed / totalSafe) / 10.0;
    }

    record Sample(int elapsedMs, double progressPct) {
    }

    record Stats(
            Map<Integer, Integer> milestones,
            List<Sample> samples,
            List<Integer> hitTimestampsMs
    ) {
    }
}
