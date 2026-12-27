#!/usr/bin/env python3
"""Collect prompts, skills and licences from the six repositories into APK assets."""
import json
import re
import shutil
import sys
from pathlib import Path

CODEX = Path(__file__).resolve().parents[2]
ROOT = CODEX.parent
SUFFIX = "-agentic-ai-chatgpt-"
SKILLS = ROOT / f"skillscodex{SUFFIX}"
SECURITY = ROOT / f"codex-security{SUFFIX}" / "plugins/codex-security"
PLUGIN = ROOT / f"codex-plugin-cc{SUFFIX}"
GO = ROOT / f"openai-go{SUFFIX}"
CLI = ROOT / f"openai-cli{SUFFIX}"

PROMPTS = {
    "codex.md": CODEX / "codex-rs/core/gpt_5_codex_prompt.md",
    "review.md": CODEX / "codex-rs/prompts/templates/review/rubric.md",
    "adversarial.md": PLUGIN / "plugins/codex/prompts/adversarial-review.md",
    "security.md": SECURITY / "references/core-scan.md",
    "severity.md": SECURITY / "references/default-severity-rubric.md",
    "guidance.md": SECURITY / "references/security-guidance.md",
    "threat.md": SECURITY / "references/threat-model.md",
}
LICENSES = {
    "codex": CODEX, "codex-plugin-cc": PLUGIN, "codex-security": SECURITY.parents[1],
    "openai-go": GO, "openai-cli": CLI,
}
TEXT = {".md", ".txt", ".json", ".yaml", ".yml", ".toml", ".py", ".js", ".mjs", ".ts", ".sh", ".html", ".css", ".xml"}
MAX_FILE = 200_000


def field(head, name):
    match = re.search(rf"^{name}:\s*(.*(?:\n[ \t]+.*)*)", head, re.M)
    if not match:
        return ""
    value = re.sub(r"^[|>][+-]?\s*", "", match.group(1).strip())
    return re.sub(r"\s+", " ", value).strip("\"'")


def redistributable(folder):
    """Figma's skills are under the Figma Developer Terms, not an open licence."""
    text = "".join(p.read_text(errors="ignore")[:3000] for p in folder.glob("LICENSE*"))
    return bool(re.search(r"Apache License|MIT License|Permission is hereby granted", text))


def collect_skills(source, base, out, index, skipped, licensed):
    for manifest in sorted(base.glob("*/SKILL.md")):
        folder = manifest.parent
        if not licensed and not redistributable(folder):
            skipped.append(folder.name)
            continue
        head = manifest.read_text().split("---", 2)[1]
        ident = f"{source}-{folder.name}"
        files = []
        for path in sorted(folder.rglob("*")):
            rel = path.relative_to(folder)
            if (path.is_symlink() or not path.is_file() or path.stat().st_size > MAX_FILE
                    or any(p.startswith((".", "_")) for p in rel.parts)
                    or not (path.suffix.lower() in TEXT or path.name.startswith("LICENSE"))):
                continue
            target = out / "skills" / ident / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, target)
            files.append(rel.as_posix())
        index.append({"id": ident, "source": source, "name": field(head, "name") or folder.name,
                      "description": field(head, "description"), "files": files})


def main(out):
    for name in ("prompts", "skills", "licenses"):
        shutil.rmtree(out / name, ignore_errors=True)
        (out / name).mkdir(parents=True)
    for name, path in PROMPTS.items():
        shutil.copyfile(path, out / "prompts" / name)
    for path in sorted((CODEX / "android-app/prompts").glob("*.md")):
        shutil.copyfile(path, out / "prompts" / path.name)
    for name, repo in LICENSES.items():
        text = (repo / "LICENSE").read_text()
        if (repo / "NOTICE").exists():
            text += "\n\nNOTICE\n\n" + (repo / "NOTICE").read_text()
        (out / "licenses" / f"{name}.txt").write_text(text)
    for path in sorted((CODEX / "android-app/licenses").glob("*.txt")):
        shutil.copyfile(path, out / "licenses" / path.name)
    index, skipped = [], []
    collect_skills("curated", SKILLS / "skills/.curated", out, index, skipped, False)
    collect_skills("system", SKILLS / "skills/.system", out, index, skipped, False)
    collect_skills("security", SECURITY / "skills", out, index, skipped, True)
    collect_skills("plugin", PLUGIN / "plugins/codex/skills", out, index, skipped, True)
    (out / "skills/index.json").write_text(json.dumps(index, ensure_ascii=False))
    print(f"{len(index)} skills; skipped (not redistributable): {', '.join(skipped)}")


main(Path(sys.argv[1]))
