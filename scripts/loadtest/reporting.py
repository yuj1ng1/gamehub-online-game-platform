"""生成客户端与服务端共有的版本和 UTC 时间元数据。"""

import re
import subprocess
from datetime import datetime, timezone
from pathlib import Path

FORMAL_SECONDS = 1800


def timestamp():
    return datetime.now(timezone.utc).isoformat(timespec="microseconds").replace("+00:00", "Z")


def is_commit_sha(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{40}", value) is not None


def git_commit_sha(explicit):
    """在独立客户端仅部署脚本时，可传入发布版本的完整 SHA。"""
    if explicit is not None and not is_commit_sha(explicit):
        raise ValueError("--git-commit-sha 须为 40 位小写 Git SHA")
    ancestors = Path(__file__).resolve().parents
    root = next((parent for parent in ancestors if (parent / ".git").exists()), None)
    if root is None:
        if explicit is None:
            raise ValueError("脚本不在 Git 检出目录内，请通过 --git-commit-sha 提供发布版本")
        return explicit

    try:
        result = subprocess.run(
            ["git", "-C", str(root), "rev-parse", "--verify", "HEAD"],
            capture_output=True, text=True, check=True, timeout=5,
        )
    except (OSError, subprocess.SubprocessError):
        raise ValueError("无法读取脚本所在仓库的 Git HEAD") from None
    head = result.stdout.strip()
    if not is_commit_sha(head) or (explicit is not None and head != explicit):
        raise ValueError("Git HEAD 与报告版本不一致")
    return head
