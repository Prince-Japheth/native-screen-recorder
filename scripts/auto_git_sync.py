#!/usr/bin/env python3
"""Per-file auto-commit and push watcher for native-screen-recorder with secret scanning."""

from __future__ import annotations

import hashlib
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path("/Users/japheth/Desktop/native-screen-recorder")
POLL_INTERVAL_SECONDS = 0.5
DEBOUNCE_SECONDS = 0.5

FORBIDDEN_FILENAME_PATTERNS = [
    re.compile(r"(^|/)local\.properties$"),
    re.compile(r"\.keystore$"),
    re.compile(r"\.jks$"),
    re.compile(r"(^|/)\.env(\.|$)"),
]

FORBIDDEN_CONTENT_PATTERNS = [
    re.compile(r"ghp_[A-Za-z0-9]{20,}"),
    re.compile(r"gho_[A-Za-z0-9]{20,}"),
    re.compile(r"github_pat_[A-Za-z0-9_]{20,}"),
    re.compile(r"postgresql://", re.IGNORECASE),
    re.compile(r"postgres://", re.IGNORECASE),
    re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"),
]

BINARY_EXTENSIONS = {
    ".png", ".jpg", ".jpeg", ".gif", ".webp", ".icns", ".ico",
    ".jar", ".class", ".dex", ".so", ".dylib", ".zip", ".tar",
    ".gz", ".apk", ".aab", ".ttf", ".otf", ".pdf",
}


def log(message: str) -> None:
    timestamp = time.strftime("%H:%M:%S")
    print(f"[{timestamp}] {message}", flush=True)


def run_git(repo: Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
        check=False,
    )


def get_status_entries(repo: Path) -> list[tuple[str, str]]:
    res = run_git(repo, "status", "--porcelain", "-uall")
    if res.returncode != 0:
        return []
    entries: list[tuple[str, str]] = []
    for line in res.stdout.splitlines():
        if len(line) < 4:
            continue
        code = line[:2]
        raw = line[3:].strip()
        if " -> " in raw:
            raw = raw.split(" -> ", 1)[1]
        if raw.startswith('"') and raw.endswith('"'):
            raw = raw[1:-1]
        entries.append((code, raw))
    return entries


def file_signature(repo: Path, entries: list[tuple[str, str]]) -> str:
    h = hashlib.sha256()
    for code, rel in sorted(entries):
        h.update(f"{code}:{rel}:".encode("utf-8"))
        full = repo / rel
        if full.is_file():
            try:
                st = full.stat()
                h.update(f"{st.st_size}:{st.st_mtime_ns}".encode("utf-8"))
            except OSError:
                h.update(b"missing")
        else:
            h.update(b"deleted")
    return h.hexdigest()


def scan_file_for_secrets(repo: Path, rel: str) -> str | None:
    for pat in FORBIDDEN_FILENAME_PATTERNS:
        if pat.search(rel):
            return f"forbidden filename: {rel}"

    full = repo / rel
    if not full.is_file():
        return None
    if full.suffix.lower() in BINARY_EXTENSIONS:
        return None
    if full.name == "auto_git_sync.py":
        return None
    try:
        if full.stat().st_size > 2 * 1024 * 1024:
            return None
        text = full.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return None
    for pat in FORBIDDEN_CONTENT_PATTERNS:
        if pat.search(text):
            return f"forbidden secret pattern '{pat.pattern}' in {rel}"
    return None


def infer_commit_message(code: str, rel: str) -> str:
    lower = rel.lower()
    name = Path(rel).name

    if "??" in code or code.startswith("A"):
        verb = "add"
    elif "D" in code:
        verb = "remove"
    else:
        verb = "update"

    if lower.endswith("readme.md") or lower.startswith("docs/"):
        kind, scope = "docs", "readme" if "readme" in lower else "docs"
    elif "tile" in lower:
        kind, scope = "feat", "qs-tile"
    elif "setting" in lower:
        kind, scope = "feat", "settings"
    elif "record" in lower:
        kind, scope = "feat", "recorder"
    elif "androidmanifest" in lower:
        kind, scope = "chore", "manifest"
    elif lower.startswith("scripts/"):
        kind, scope = "build", "scripts"
    elif lower.endswith(".xml"):
        kind, scope = "feat", "resources"
    elif lower.endswith(".kt"):
        kind, scope = "feat", "android"
    elif lower.endswith(".kts") or lower.endswith(".toml") or lower.endswith(".properties"):
        kind, scope = "build", "gradle"
    else:
        kind, scope = "chore", "repo"

    return f"{kind}({scope}): {verb} {name}"


def sync_repo(repo: Path) -> None:
    if not (repo / ".git").is_dir():
        return
    if (repo / ".git" / "index.lock").exists():
        return

    entries = get_status_entries(repo)
    if not entries:
        return

    committed_count = 0
    for code, rel in sorted(entries, key=lambda item: item[1]):
        if (repo / ".git" / "index.lock").exists():
            break

        violation = scan_file_for_secrets(repo, rel)
        if violation:
            log(f"SECURITY_BLOCK: {violation} — skipping {rel}")
            continue

        add_res = run_git(repo, "add", "-A", "--", rel)
        if add_res.returncode != 0:
            log(f"GIT_ADD_ERR {rel}: {add_res.stderr.strip()}")
            continue

        staged_res = run_git(repo, "diff", "--cached", "--name-only")
        staged = [p.strip() for p in staged_res.stdout.splitlines() if p.strip()]
        if not staged:
            continue

        if any(scan_file_for_secrets(repo, p) for p in staged):
            run_git(repo, "reset", "HEAD", "--", *staged)
            log(f"SECURITY_BLOCK: reset staged secret match for {rel}")
            continue

        msg = infer_commit_message(code, rel)
        commit_res = run_git(repo, "commit", "-m", msg)
        if commit_res.returncode != 0:
            log(f"GIT_COMMIT_ERR {rel}: {commit_res.stderr.strip()}")
            run_git(repo, "reset", "HEAD", "--", *staged)
            continue

        committed_count += 1
        log(f"COMMITTED: {msg} ({rel})")

    if committed_count > 0:
        push_res = run_git(repo, "push", "origin", "main")
        if push_res.returncode != 0:
            log(f"GIT_PUSH_ERR: {push_res.stderr.strip()}")
        else:
            log(f"PUSHED: {committed_count} individual commit(s)")


def main() -> int:
    log(f"per-file auto_git_sync started for {ROOT.name} (poll={POLL_INTERVAL_SECONDS}s, debounce={DEBOUNCE_SECONDS}s)")
    last_sig: str | None = None
    last_change_time: float = 0.0

    once = "--once" in sys.argv
    while True:
        now = time.monotonic()
        entries = get_status_entries(ROOT)
        if not entries:
            last_sig = None
            last_change_time = 0.0
        elif once:
            sync_repo(ROOT)
            break
        else:
            sig = file_signature(ROOT, entries)
            if last_sig != sig:
                last_sig = sig
                last_change_time = now
            elif now - last_change_time >= DEBOUNCE_SECONDS:
                sync_repo(ROOT)
                last_sig = None
                last_change_time = 0.0

        if once:
            break
        time.sleep(POLL_INTERVAL_SECONDS)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

