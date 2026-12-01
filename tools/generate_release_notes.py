#!/usr/bin/env python3
"""
Two-stage Writer + Critic AI Release Notes generator for ASoftware iOS Android CI.

1. Reads real git commit messages since the previous tag (or last N non-merge commits).
2. Stage 1 (Writer): Uses GitHub Models API (gpt-4o-mini via GITHUB_TOKEN) to turn real
   commits into concise, factual, user-facing English bullets. Falls back deterministically
   to grounded git-commit extraction if no token/network is available.
3. Stage 2 (Critic AI + Deterministic Gate):
   - Critic AI audits the draft against the real commit messages to reject hallucinations,
     vague fluff, or inaccurate claims (triggering 1 rewrite if rejected).
   - Deterministic validator rejects banned vague phrases and enforces crisp formatting.
4. Writes the verified release notes to app/src/main/assets/whats_new.txt (bundled into
   the APK for the in-app What's New sheet and used for GitHub Releases).
"""

import argparse
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
from typing import List, Optional, Tuple

MODELS_ENDPOINT = "https://models.inference.ai.azure.com/chat/completions"
DEFAULT_MODEL = "gpt-4o-mini"

BANNED_FLUFF_PATTERNS = [
    r"\bvarious improvements\b",
    r"\bminor fixes\b",
    r"\bgeneral improvements\b",
    r"\bbug fixes and performance improvements\b",
    r"\bmisc(?:ellaneous)? changes\b",
    r"\bstability improvements\b(?!\s+(?:for|in|to|when))",
    r"\bseveral enhancements\b",
    r"\bother changes\b",
]


def run_git(args: List[str], cwd: Optional[str] = None) -> str:
    res = subprocess.run(
        ["git"] + args,
        cwd=cwd,
        capture_output=True,
        text=True,
        check=False,
    )
    return res.stdout.strip() if res.returncode == 0 else ""


def collect_commits(max_commits: int = 8, cwd: Optional[str] = None) -> List[Tuple[str, str]]:
    """Returns list of (subject, body) for recent non-merge commits."""
    prev_tag = run_git(["describe", "--tags", "--abbrev=0", "HEAD~1"], cwd=cwd)
    rev_range = f"{prev_tag}..HEAD" if prev_tag else f"-n{max_commits}"
    fmt = "%s%x1f%b%x1e"
    args = ["log", "--no-merges", f"--pretty=format:{fmt}"]
    if prev_tag:
        args.extend([f"-n{max_commits}", rev_range])
    else:
        args.append(rev_range)
    raw = run_git(args, cwd=cwd)
    if not raw and prev_tag:
        raw = run_git(["log", "--no-merges", f"-n{max_commits}", f"--pretty=format:{fmt}"], cwd=cwd)
    commits: List[Tuple[str, str]] = []
    for entry in raw.split("\x1e"):
        entry = entry.strip()
        if not entry:
            continue
        parts = entry.split("\x1f", 1)
        subj = parts[0].strip()
        body = parts[1].strip() if len(parts) > 1 else ""
        if subj and not subj.lower().startswith("merge "):
            commits.append((subj, body))
    return commits


def deterministic_notes(commits: List[Tuple[str, str]]) -> str:
    """Produces clean, factual, grounded release bullets directly from git commits."""
    bullets: List[str] = []
    seen = set()
    for subj, body in commits:
        # Prefer detailed commit body bullets (joining wrapped continuation lines); else use subject
        body_bullets: List[str] = []
        cur = ""
        for raw_line in body.splitlines():
            s = raw_line.strip()
            if s.startswith("- ") or s.startswith("* "):
                if len(cur) >= 12:
                    body_bullets.append(cur)
                cur = s[2:].strip()
            elif cur and s and (raw_line.startswith(" ") or raw_line.startswith("\t")):
                cur = f"{cur} {s}"
            elif not s and cur:
                if len(cur) >= 12:
                    body_bullets.append(cur)
                cur = ""
        if len(cur) >= 12:
            body_bullets.append(cur)
        body_bullets = [b if len(b) <= 220 else b[:217].rstrip() + "..." for b in body_bullets]
        if body_bullets:
            for b in body_bullets[:3]:
                key = b.lower()[:48]
                if key not in seen:
                    seen.add(key)
                    bullets.append(f"- {b}")
        else:
            key = subj.lower()[:48]
            if key not in seen:
                seen.add(key)
                bullets.append(f"- {subj}")
        if len(bullets) >= 8:
            break
    if not bullets:
        bullets.append("- Updated build with verified code changes from repository HEAD.")
    return "\n".join(bullets[:8])


def validate_notes(notes: str) -> Tuple[bool, List[str]]:
    """Deterministic Critic gate: rejects vague fluff, empty output, or bad formatting."""
    issues: List[str] = []
    if not notes or not notes.strip():
        return False, ["Release notes are empty."]
    lines = [ln.strip() for ln in notes.strip().splitlines() if ln.strip()]
    bullets = [ln for ln in lines if ln.startswith("- ")]
    if not bullets:
        issues.append("No '- ' bullet items found.")
    if len(bullets) > 10:
        issues.append(f"Too many bullets ({len(bullets)} > 10); keep release notes concise.")
    low = notes.lower()
    for pat in BANNED_FLUFF_PATTERNS:
        if re.search(pat, low):
            issues.append(f"Contains vague/fluff phrasing matching /{pat}/.")
    for b in bullets:
        content = b[2:].strip()
        if len(content) < 12:
            issues.append(f"Bullet too short/vague: '{b}'")
        if len(content) > 260:
            issues.append(f"Bullet too verbose ({len(content)} chars): '{content[:40]}...'")
    return len(issues) == 0, issues


def call_llm(token: str, system_prompt: str, user_prompt: str, model: str = DEFAULT_MODEL) -> Optional[str]:
    payload = json.dumps({
        "model": model,
        "temperature": 0.2,
        "max_tokens": 550,
        "messages": [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
    }).encode("utf-8")
    req = urllib.request.Request(
        MODELS_ENDPOINT,
        data=payload,
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
            "User-Agent": "ASoftware-CI-ReleaseNotes/1.0",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=25) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            choices = data.get("choices") or []
            if choices:
                return (choices[0].get("message") or {}).get("content", "").strip()
    except (urllib.error.URLError, TimeoutError, ValueError, KeyError) as exc:
        print(f"[release-notes] AI endpoint unavailable ({exc}); falling back safely.", file=sys.stderr)
    return None


def ai_writer_and_critic(commits: List[Tuple[str, str]], token: str, model: str = DEFAULT_MODEL) -> Tuple[str, str]:
    """Runs Stage 1 (Writer AI) + Stage 2 (Critic AI) with 1 automatic rewrite if needed."""
    commit_text = "\n\n".join(
        f"Commit: {s}\n{b}".strip() for s, b in commits
    )[:5000]

    writer_sys = (
        "You write concise, factual, user-facing English release notes for the ASoftware iOS Android app. "
        "Output ONLY 3 to 7 bullet points starting with '- '. "
        "Every bullet must describe a concrete, verified change from the provided git commits. "
        "NEVER invent features, NEVER use vague fluff like 'various improvements' or 'minor fixes', "
        "and NEVER include markdown headings or preamble."
    )
    draft = call_llm(token, writer_sys, f"Git commits in this build:\n\n{commit_text}", model)
    if not draft:
        return deterministic_notes(commits), "deterministic-fallback"

    critic_sys = (
        "You are a strict Release Notes Critic. Compare the DRAFT release notes against the REAL git commits. "
        "Reject if ANY bullet is hallucinated, inaccurate, vague fluff ('various improvements', 'minor fixes'), "
        "or not grounded in the commits. Reply starting with 'VERDICT: PASS' if accurate and precise, "
        "or 'VERDICT: REJECT' followed by concrete issues to fix."
    )
    verdict = call_llm(
        token,
        critic_sys,
        f"REAL COMMITS:\n{commit_text}\n\nDRAFT RELEASE NOTES:\n{draft}",
        model,
    )
    if verdict and verdict.upper().startswith("VERDICT: REJECT"):
        print(f"[release-notes] Critic AI rejected initial draft -> rewriting:\n{verdict}", file=sys.stderr)
        rewrite = call_llm(
            token,
            writer_sys,
            f"Git commits:\n{commit_text}\n\nPrevious draft:\n{draft}\n\nCritic feedback to fix:\n{verdict}\n\n"
            "Write a corrected, strictly factual bullet list.",
            model,
        )
        if rewrite:
            draft = rewrite
            verdict2 = call_llm(
                token,
                critic_sys,
                f"REAL COMMITS:\n{commit_text}\n\nREVISED RELEASE NOTES:\n{draft}",
                model,
            )
            if verdict2 and verdict2.upper().startswith("VERDICT: REJECT"):
                print("[release-notes] Critic AI rejected revision -> using deterministic commit notes.", file=sys.stderr)
                return deterministic_notes(commits), "critic-rejected-fallback"

    ok, issues = validate_notes(draft)
    if not ok:
        print(f"[release-notes] Deterministic gate rejected AI draft ({issues}) -> using deterministic commit notes.", file=sys.stderr)
        return deterministic_notes(commits), "validator-fallback"
    return draft.strip(), "ai-writer-critic-pass"


def build_whats_new_file(version: str, bullets: str) -> str:
    header = f"What's New in {version}" if version else "What's New"
    return f"{header}\n\n{bullets.strip()}\n"


def main() -> int:
    ap = argparse.ArgumentParser(description="Generate & critique release notes for ASoftware iOS Android.")
    ap.add_argument("--version", default="", help="Release version or tag (e.g. v0.1.7-advanced-42)")
    ap.add_argument("--out", default="app/src/main/assets/whats_new.txt", help="Output path for whats_new.txt")
    ap.add_argument("--max-commits", type=int, default=6, help="Max recent commits to inspect")
    ap.add_argument("--no-ai", action="store_true", help="Skip AI API calls and use deterministic extraction")
    args = ap.parse_args()

    commits = collect_commits(max_commits=args.max_commits)
    token = "" if args.no_ai else (os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or "").strip()

    if token:
        bullets, mode = ai_writer_and_critic(commits, token)
    else:
        bullets, mode = deterministic_notes(commits), "deterministic"

    ok, issues = validate_notes(bullets)
    if not ok:
        bullets = deterministic_notes(commits)
        mode = "deterministic-safe"

    out_text = build_whats_new_file(args.version, bullets)
    out_dir = os.path.dirname(os.path.abspath(args.out))
    os.makedirs(out_dir, exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        fh.write(out_text)

    print(f"[release-notes] Wrote {args.out} (mode={mode}, commits={len(commits)})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
