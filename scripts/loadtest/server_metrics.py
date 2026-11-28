"""在部署主机采样 AC-10 的服务端入队、整机资源和容器 OOM。"""

import argparse
import json
import math
import os
import re
import subprocess
import time
from datetime import datetime, timedelta
from pathlib import Path

from reporting import FORMAL_SECONDS, git_commit_sha, is_commit_sha, timestamp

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
        *compose, "exec", "-T", "backend", "wget", "-qO-", "http://127.0.0.1:8081/actuator/prometheus",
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


def covers_window(server_start, server_end, client_start, client_end):
    try:
        windows = [datetime.fromisoformat(value) for value in (server_start, server_end, client_start, client_end)]
    except (TypeError, ValueError):
        return False
    if any(value.utcoffset() != timedelta(0) for value in windows):
        return False
    first_server, last_server, first_client, last_client = windows
    return first_server <= first_client < last_client <= last_server


def joint_report(client, server):
    client_start = client.get("steadyStartedAtUtc")
    client_end = client.get("steadyEndedAtUtc")
    server_start = server.get("samplingStartedAtUtc")
    server_end = server.get("samplingEndedAtUtc")
    client_sha = client.get("gitCommitSha")
    server_sha = server.get("gitCommitSha")
    same_sha = is_commit_sha(client_sha) and client_sha == server_sha
    aligned = covers_window(server_start, server_end, client_start, client_end)
    client_passed = client.get("client_checks_passed") is True
    server_passed = server.get("observed_checks_passed") is True
    passed = same_sha and aligned and client_passed and server_passed
    return {
        "clientGitCommitSha": client_sha,
        "serverGitCommitSha": server_sha,
        "same_git_commit": same_sha,
        "clientSteadyStartedAtUtc": client_start,
        "clientSteadyEndedAtUtc": client_end,
        "serverSamplingStartedAtUtc": server_start,
        "serverSamplingEndedAtUtc": server_end,
        "server_covers_client_steady_window": aligned,
        "client_checks_passed": client_passed,
        "server_checks_passed": server_passed,
        "joint_checks_passed": passed,
        "formal_checks_passed": (
            passed and client.get("formal_duration_reached") is True
            and server.get("formal_window") is True and client.get("parameters", {}).get("mode") == "both"
        ),
    }


def measure(args):
    process_started = timestamp()
    compose = ["compose"]
    if args.env_file:
        compose.extend(["--env-file", str(args.env_file)])
    if args.project_name:
        compose.extend(["--project-name", args.project_name])
    before_containers = read_containers(compose)
    before = read_histogram(compose)
    samples = [] if args.container_only else [read_host()]
    # 开始时各项基线均已读取。结束边界记在最终读数前，避免夸大覆盖范围。
    start = timestamp()
    monotonic_start = time.monotonic()
    ending = monotonic_start + args.duration_sec
    while time.monotonic() < ending:
        time.sleep(max(0, min(args.interval_sec, ending - time.monotonic())))
        if not args.container_only:
            samples.append(read_host())
    end = timestamp()
    duration = time.monotonic() - monotonic_start
    if not args.container_only:
        samples.append(read_host())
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
        "gitCommitSha": args.git_commit_sha,
        "startedAtUtc": process_started,
        "endedAtUtc": timestamp(),
        "samplingStartedAtUtc": start,
        "samplingEndedAtUtc": end,
        "requested_duration_seconds": args.duration_sec,
        "observed_sampling_seconds": round(duration, 3),
        "host_sample_interval_seconds": args.interval_sec if host else None,
        "enqueue": enqueue,
        "host": host,
        "oom_observed": killed,
        "observed_checks_passed": enqueue["passed"] and not killed and (host is None or host["passed"]),
        "formal_window": host is not None and duration >= FORMAL_SECONDS,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--duration-sec", type=int, default=FORMAL_SECONDS + 60)
    parser.add_argument("--interval-sec", type=float, default=1)
    parser.add_argument("--project-name")
    parser.add_argument("--env-file", type=Path)
    parser.add_argument("--git-commit-sha", help="只部署脚本时提供受测版本的完整 Git SHA")
    parser.add_argument("--container-only", action="store_true", help="仅测入队和 OOM，用于 Docker Desktop")
    parser.add_argument("--client-report", type=Path, help="已有的客户端报告，与 --server-report 合用")
    parser.add_argument("--server-report", type=Path, help="已有的服务端报告，用于核对稳态窗口")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if bool(args.client_report) != bool(args.server_report):
        parser.error("联合验收需要同时提供 --client-report 与 --server-report")
    try:
        if args.client_report:
            client = json.loads(args.client_report.read_text(encoding="utf-8"))
            server = json.loads(args.server_report.read_text(encoding="utf-8"))
            if not isinstance(client, dict) or not isinstance(server, dict):
                raise ValueError("报告格式须为 JSON 对象")
            report = joint_report(client, server)
            passed = report["joint_checks_passed"]
        else:
            if args.duration_sec < 1 or not 0.2 <= args.interval_sec <= 5:
                parser.error("时长至少 1 秒，主机采样间隔须在 0.2 至 5 秒之间")
            if not args.container_only and (os.name != "posix" or not Path("/proc/meminfo").is_file()):
                parser.error("整机采样需要在 Linux 部署主机运行，Docker Desktop 请使用 --container-only")
            args.git_commit_sha = git_commit_sha(args.git_commit_sha)
            report = measure(args)
            passed = report["observed_checks_passed"]
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as exc:
        parser.exit(1, f"服务端采样失败（{type(exc).__name__}）：{exc}\n")
    output = json.dumps(report, ensure_ascii=False, indent=2)
    print(output)
    if args.output:
        args.output.write_text(output + "\n", encoding="utf-8")
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
