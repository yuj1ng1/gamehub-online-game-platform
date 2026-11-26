<script setup lang="ts">
import { computed } from 'vue'

import type { MatchStanding, RacePace } from '../../ws/gameProtocol'

const props = defineProps<{
  comparison: RacePace[]
  standings: MatchStanding[]
}>()

const colors = ['#1d4ed8', '#0f766e', '#7e22ce', '#92400e']
const markers = [25, 50, 75, 100] as const
const maxScore = computed(() => Math.max(1, ...props.comparison.map((racer) => racer.durationScoreMs ?? 0)))
const maxElapsed = computed(() => Math.max(1000, ...props.comparison.map((racer) => racer.elapsedMs)))
const barWidth = 288
const chartBottom = 166
const chartLeft = 38
const chartWidth = 406
const chartHeight = 140

const races = computed(() => props.comparison.map((racer, index) => ({
  ...racer,
  nickname: props.standings.find((player) => player.actorId === racer.actorId)?.nickname ?? '选手',
  color: colors[index % colors.length],
  finalPct: racer.revealedSafeCount / racer.totalSafeCount * 100,
  milestonesReached: markers.flatMap((marker) => {
    const elapsedMs = racer.milestones[marker]
    return elapsedMs == null ? [] : [{ elapsedMs, progressPct: marker }]
  }),
})))

function time(ms: number) {
  return (ms / 1000).toFixed(3) + ' s'
}

function xAt(ms: number) {
  return chartLeft + ms / maxElapsed.value * chartWidth
}

function yAt(percent: number) {
  return chartBottom - percent / 100 * chartHeight
}

function line(racer: (typeof races.value)[number]) {
  return [...racer.samples, ...racer.milestonesReached]
    .sort((left, right) => left.elapsedMs - right.elapsedMs || left.progressPct - right.progressPct)
    .map((sample) => xAt(sample.elapsedMs) + ',' + yAt(sample.progressPct))
    .join(' ')
}

function hitY(racer: RacePace, hitMs: number) {
  const exact = racer.samples.find((sample) => sample.elapsedMs === hitMs)
  return yAt(exact?.progressPct ?? 0)
}
</script>

<template>
  <section class="pace-comparison tabular-numbers" aria-label="用时与配速对比">
    <figure>
      <figcaption>核算用时</figcaption>
      <div class="bar-legend">
        <span><i class="actual-color" /> 实际用时</span>
        <span><i class="penalty-color" /> 踩雷罚时</span>
      </div>
      <ul class="time-rows">
        <li v-for="racer in races" :key="racer.actorId">
          <div class="time-label">
            <strong>{{ racer.nickname }}</strong>
            <span v-if="racer.durationScoreMs !== null">{{ time(racer.durationScoreMs) }}</span>
            <span v-else>未完赛 · {{ racer.finalPct.toFixed(1) }}%</span>
          </div>
          <svg viewBox="0 0 288 12" preserveAspectRatio="none" aria-hidden="true">
            <rect class="time-track" x="0.5" y="0.5" width="287" height="11" rx="3" />
            <template v-if="racer.actualFinishMs !== null">
              <rect
                class="actual-segment"
                x="0"
                y="0"
                :width="racer.actualFinishMs / maxScore * barWidth"
                height="12"
              />
              <rect
                class="penalty-segment"
                :x="racer.actualFinishMs / maxScore * barWidth"
                y="0"
                :width="racer.penaltyMs / maxScore * barWidth"
                height="12"
              />
            </template>
            <template v-else>
              <rect class="dnf-progress" x="0.5" y="0.5" :width="racer.finalPct / 100 * 287" height="11" rx="3" />
              <rect class="dnf-track" x="0.5" y="0.5" width="287" height="11" rx="3" />
            </template>
          </svg>
          <small v-if="racer.actualFinishMs !== null">
            {{ time(racer.actualFinishMs) }} + {{ time(racer.penaltyMs) }}
          </small>
        </li>
      </ul>
    </figure>

    <figure>
      <figcaption>安全格完成进度</figcaption>
      <svg viewBox="0 0 472 190" role="img" aria-label="多人配速折线图，圆点标记里程碑，红叉标记踩雷">
        <g v-for="percent in [0, 25, 50, 75, 100]" :key="percent">
          <line :x1="chartLeft" :x2="chartLeft + chartWidth" :y1="yAt(percent)" :y2="yAt(percent)" class="gridline" />
          <text :x="chartLeft - 6" :y="yAt(percent) + 4" text-anchor="end">{{ percent }}%</text>
        </g>
        <text :x="chartLeft" :y="chartBottom + 18">0 s</text>
        <text :x="chartLeft + chartWidth" :y="chartBottom + 18" text-anchor="end">
          {{ (maxElapsed / 1000).toFixed(1) }} s
        </text>
        <g v-for="racer in races" :key="racer.actorId">
          <polyline :points="line(racer)" :stroke="racer.color" fill="none" stroke-width="2.2" />
          <circle
            v-for="point in racer.milestonesReached"
            :key="point.progressPct"
            :cx="xAt(point.elapsedMs)"
            :cy="yAt(point.progressPct)"
            r="3"
            :fill="racer.color"
          >
            <title>{{ racer.nickname }} · {{ point.progressPct }}% · {{ time(point.elapsedMs) }}</title>
          </circle>
          <path
            v-for="(elapsed, index) in racer.hitTimestampsMs"
            :key="index"
            :transform="`translate(${xAt(elapsed)} ${hitY(racer, elapsed)})`"
            d="M -4 -4 L 4 4 M -4 4 L 4 -4"
            class="hit-marker"
          >
            <title>{{ racer.nickname }} · {{ time(elapsed) }} 踩雷</title>
          </path>
        </g>
      </svg>
      <ul class="line-legend">
        <li v-for="racer in races" :key="racer.actorId">
          <i :style="{ background: racer.color }" /> {{ racer.nickname }}
        </li>
      </ul>
    </figure>
  </section>
</template>

<style scoped>
.pace-comparison {
  display: grid;
  gap: var(--space-3);
}

figure {
  min-width: 0;
  margin: 0;
  padding: var(--space-3);
  background: var(--bg-muted);
  border-radius: var(--radius-control);
}

figcaption {
  font-weight: 650;
}

svg {
  display: block;
  width: 100%;
}

svg text {
  fill: var(--text-secondary);
  font-size: 10px;
}

.time-rows,
.line-legend {
  margin: var(--space-2) 0 0;
  padding: 0;
  list-style: none;
}

.time-rows {
  display: grid;
  gap: var(--space-2);
}

.time-label,
.bar-legend,
.line-legend,
.bar-legend span,
.line-legend li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.time-label {
  justify-content: space-between;
  overflow-wrap: anywhere;
}

.time-label span {
  flex: none;
}

.time-rows svg {
  height: 12px;
}

.time-rows small,
.bar-legend,
.line-legend {
  color: var(--text-secondary);
  font-size: 12px;
}

.line-legend {
  flex-wrap: wrap;
}

.bar-legend i,
.line-legend i {
  width: 9px;
  height: 9px;
  flex: none;
  border-radius: 2px;
}

.actual-color { background: #2563eb; }
.penalty-color { background: #dc2626; }
.actual-segment { fill: #2563eb; }
.penalty-segment { fill: #dc2626; }
.time-track { fill: #e2e8f0; }

.dnf-progress { fill: #cbd5e1; }

.dnf-track {
  fill: none;
  stroke: #64748b;
  stroke-dasharray: 4 3;
}

.gridline { stroke: #cbd5e1; }

.hit-marker {
  fill: none;
  stroke: #b91c1c;
  stroke-width: 2.4;
  stroke-linecap: round;
}
</style>
