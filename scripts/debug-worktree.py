"""Select the worktree with the most recent change that affects the debug APK."""
import os
from pathlib import Path
import subprocess


INPUTS = (
    "app/src/main", "app/src/debug", "app/libs", "app/build.gradle.kts",
    "gradle", "gradlew", "build.gradle.kts", "settings.gradle.kts",
    "gradle.properties", "version.properties",
)


def git(root, *args):
    return subprocess.check_output(["git", "-C", root, *args])


def latest_change(root):
    # A checkout updates file mtimes, but is not an edit. Only stat dirty paths.
    committed = git(root, "log", "-1", "--format=%ct", "--", *INPUTS)
    latest = int(committed.strip() or 0) * 1_000_000_000
    changes = git(root, "status", "--porcelain=v1", "-z", "--no-renames",
                  "--untracked-files=all", "--", *INPUTS)
    for entry in changes.split(b"\0"):
        if not entry:
            continue
        path = root / os.fsdecode(entry[3:])
        # Deleted files no longer have timestamps; use the containing directory.
        while not path.exists() and path != root:
            path = path.parent
        latest = max(latest, path.stat().st_mtime_ns)
    return latest


def select(root):
    if not (root / ".git").exists():
        return root
    candidates = []
    for record in git(root, "worktree", "list", "--porcelain", "-z").split(b"\0\0"):
        fields = record.split(b"\0")
        if not fields[0].startswith(b"worktree ") or b"bare" in fields:
            continue
        path = Path(os.fsdecode(fields[0][9:]))
        if not (path / "gradlew").is_file() or not (path / "app/build.gradle.kts").is_file():
            continue
        canary = b"branch refs/heads/canary" in fields
        candidates.append((latest_change(path), canary, path == root, path))
    if not candidates:
        raise SystemExit("未找到可构建的 Android 工作树")
    return max(candidates)[-1]


if __name__ == "__main__":
    print(select(Path.cwd()))
