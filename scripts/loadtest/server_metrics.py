"""在部署主机采样 AC-10 的服务端入队、整机资源和容器 OOM。"""

import argparse
import json
import math
import os
import re
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path

MIB = 1024 ** 2
HISTOGRAM = "juwan_ws_receive_to_enqueue_seconds_bucket"
ENQUEUE_LIMIT_MS = 20
MEMORY_LIMIT_MIB = 1792
AVAILABLE_MIN_MIB = 256
CPU_LIMIT_PCT = 80


def docker(args):
    result = subprocess.run(
        ["docker", *args], capture_output=True, text=True, encoding="utf-8", timeout=20, check=False,
    )
    if result.returncode:
        raise RuntimeError(f"Docker {args[0]} 执行失败，退出码 {result.returncode}")
    return result.stdout


def read_histogram(compose):
    payload = docker([
        *compose, "exec", "-T", "backend", "wget", "-qO-", "http://127.0.0.1:8080/actuator/prometheus",
    ])
    buckets = {}
    for line in payload.splitlines():
        if not line.startswith(HISTOGRAM + "{"):
            continue
        labels, counter = line.rsplit(" ", 1)
        match = re.search(r'(?:\{|,)le="([^"]+)"', labels)
        if match:
            buckets[float(match.group(1))] = int(float(counter))
    if math.inf not in buckets or ENQUEUE_LIMIT_MS / 1000 not in buckets:
        raise RuntimeError("容器内缺少 WS 入队直方图或 20ms 桶")
    return buckets


def read_containers(compose):
    ids = docker([*compose, "ps", "-q", "mysql", "backend", "nginx"]).split()
    if len(ids) != 3:
        raise RuntimeError("需要三个运行中的 Compose 容器")
    output = docker(["inspect", "--format", "{{.Id}} {{.RestartCount}} {{.State.OOMKilled}}", *ids])
    status = {}
    for line in output.splitlines():
        ident, restarts, killed = line.split()
        status[ident] = {"restarts": int(restarts), "oom_killed": killed == "true"}
    return status


def read_host():
    memory = {}
    for line in Path("/proc/meminfo").read_text(encoding="ascii").splitlines():
        key, value = line.split(":", 1)
        if key in ("MemTotal", "MemAvailable"):
            memory[key] = int(value.split()[0]) * 1024
    cpu = Path("/proc/stat").read_text(encoding="ascii").splitlines()
    # guest 与 guest_nice 已计入 user/nice，不能再加一次。
    cpu_times = [int(value) for value in cpu[0].split()[1:9]]
    idle = cpu_times[3] + cpu_times[4]
    cpu_count = sum(line.startswith("cpu") and line[3:4].isdigit() for line in cpu)
    return memory["MemTotal"], memory["MemAvailable"], sum(cpu_times), idle, cpu_count


def histogram_delta(before, after):
    if before.keys() != after.keys():
        raise RuntimeError("采样前后的 WS 入队分桶不同")
    delta = {boundary: after[boundary] - previous for boundary, previous in before.items()}
    counts = [delta[boundary] for boundary in sorted(delta)]
    if counts != sorted(counts) or counts[0] < 0:
        raise RuntimeError("WS 入队计数已重置或分桶异常")
    n = delta[math.inf]
    rank = math.ceil(n * 0.95)
    upper = next(boundary for boundary in sorted(delta) if delta[boundary] >= rank)
    return {
        "samples": n,
        "p95_upper_bound_ms": round(upper * 1000, 3) if n and math.isfinite(upper) else None,
        "within_20ms": delta[ENQUEUE_LIMIT_MS / 1000],
        "p95_limit_ms": ENQUEUE_LIMIT_MS,
        "passed": n > 0 and delta[ENQUEUE_LIMIT_MS / 1000] >= rank,
    }


def host_report(samples):
    start, end = samples[0], samples[-1]
    available = min(sample[1] for sample in samples) / MIB
    taken = max(sample[0] - sample[1] for sample in samples) / MIB
    ticks = end[2] - start[2]
    busy = 100 * (1 - (end[3] - start[3]) / ticks) if ticks > 0 else None
    return {
        "samples": len(samples),
        "logical_cpus": end[4],
        "total_memory_mib": round(end[0] / MIB, 3),
        "peak_used_mib": round(taken, 3),
        "peak_used_exclusive_limit_mib": MEMORY_LIMIT_MIB,
        "minimum_available_mib": round(available, 3),
        "available_minimum_limit_mib": AVAILABLE_MIN_MIB,
        "average_cpu_pct": round(busy, 3) if busy is not None else None,
        "average_cpu_limit_pct": CPU_LIMIT_PCT,
        "passed": taken < MEMORY_LIMIT_MIB and available >= AVAILABLE_MIN_MIB
        and busy is not None and busy <= CPU_LIMIT_PCT,
    }


def timestamp():
    return datetime.now(timezone.utc).isoformat()


def measure(args):
    compose = ["compose"]
    if args.env_file:
        compose.extend(["--env-file", str(args.env_file)])
    if args.project_name:
        compose.extend(["--project-name", args.project_name])
    before_containers = read_containers(compose)
    before = read_histogram(compose)
    start = timestamp()
    ending = time.monotonic() + args.duration_sec
    samples = [] if args.container_only else [read_host()]
    while time.monotonic() < ending:
        time.sleep(max(0, min(args.interval_sec, ending - time.monotonic())))
        if not args.container_only:
            samples.append(read_host())
    end = timestamp()
    after = read_histogram(compose)
    after_containers = read_containers(compose)
    if before_containers != after_containers:
        raise RuntimeError("采样期间容器被重建、重启或 OOM，无法给出稳态结论")

    oom = docker([
        "events", "--since", start, "--until", end, "--filter", "event=oom",
        *[item for key in before_containers for item in ("--filter", f"container={key}")],
        "--format", "{{.Action}}",
    ])
    killed = any(status["oom_killed"] for status in after_containers.values()) or bool(oom.strip())
    enqueue = histogram_delta(before, after)
    host = host_report(samples) if samples else None
    return {
        "started_at_utc": start,
        "ended_at_utc": end,
        "requested_duration_seconds": args.duration_sec,
        "host_sample_interval_seconds": args.interval_sec if host else None,
        "enqueue": enqueue,
        "host": host,
        "oom_observed": killed,
        "observed_checks_passed": enqueue["passed"] and not killed and (host is None or host["passed"]),
        "formal_window": host is not None and args.duration_sec >= 1800,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--duration-sec", type=int, default=1800)
    parser.add_argument("--interval-sec", type=float, default=1)
    parser.add_argument("--project-name")
    parser.add_argument("--env-file", type=Path)
    parser.add_argument("--container-only", action="store_true", help="仅测入队和 OOM，用于 Docker Desktop")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.duration_sec < 1 or not 0.2 <= args.interval_sec <= 5:
        parser.error("时长至少 1 秒，主机采样间隔须在 0.2 至 5 秒之间")
    if not args.container_only and (os.name != "posix" or not Path("/proc/meminfo").is_file()):
        parser.error("整机采样需要在 Linux 部署主机运行，Docker Desktop 请使用 --container-only")
    try:
        report = measure(args)
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as exc:
        parser.exit(1, f"服务端采样失败（{type(exc).__name__}）：{exc}\n")
    output = json.dumps(report, ensure_ascii=False, indent=2)
    print(output)
    if args.output:
        args.output.write_text(output + "\n", encoding="utf-8")
    return 0 if report["observed_checks_passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
