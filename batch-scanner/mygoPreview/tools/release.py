"""MyGo release operations for the hosted GitHub Actions workflow."""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys


PROJECT = Path("batch-scanner/mygoPreview")
CONFIG = PROJECT / "mygo.json"
README = Path("README.md")
APK = "wanchun-assistant-mygo-arm64-v8a.apk"
API = "repos/{owner}/{repo}"
MAIN = "refs/heads/main"


def run(*command, data=None):
    return subprocess.run(
        command, input=data, stdout=subprocess.PIPE, text=True,
        encoding="utf-8", check=True,
    ).stdout.strip()


def api(path, *args, data=None):
    return json.loads(run("gh", "api", API + "/" + path, *args, data=data))


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def version_code(version):
    require(re.fullmatch(r"(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)", version),
            "版本须为不带前导零的 X.Y.Z，且 Y、Z 均小于 100")
    major, minor, patch = map(int, version.split("."))
    code = major * 10000 + minor * 100 + patch
    require(0 < code <= 2100000000, "超出 Android 构建号范围")
    return code


def remote_ref(ref):
    return run("git", "ls-remote", "--refs", "origin", ref).split("\t", 1)[0]


def releases_for(tag):
    pages = api("releases?per_page=100", "--paginate", "--slurp")
    return [release for page in pages for release in page if release["tag_name"] == tag]


def plan():
    base = os.environ["GITHUB_SHA"]
    require(remote_ref(MAIN) == base, "main 已更新，请重新触发")
    current = json.loads(CONFIG.read_text(encoding="utf-8"))["version"]
    require(api("releases/latest")["tag_name"] == "v" + current,
            "main 与 Latest 版本不一致，请先恢复上次发布")
    requested = os.environ.get("REQUESTED_VERSION", "").strip()
    if not requested:
        prefix, patch = current.rsplit(".", 1)
        requested = f"{prefix}.{int(patch) + 1}"
    code = version_code(requested)
    require(code > version_code(current), "版本和构建号必须同时递增")
    tag = "v" + requested
    require(not remote_ref("refs/tags/" + tag) and not releases_for(tag),
            f"{tag} 已有 tag 或发行记录")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        print(f"version={requested}", file=output)
    print(f"MyGo Android {current} → {requested}（构建号 {code}）")


def prepare(version):
    config = json.loads(CONFIG.read_text(encoding="utf-8"))
    current = config["version"]
    original = f"当前版本 {current}（构建号 {version_code(current)}）"
    readme = README.read_text(encoding="utf-8")
    require(readme.count(original) == 1, "README 版本与 mygo.json 不一致")
    config["version"] = version
    CONFIG.write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    README.write_text(readme.replace(original, f"当前版本 {version}（构建号 {version_code(version)}）"),
                      encoding="utf-8")


def asset_metadata(version, folder):
    apk = folder / APK
    manifest = folder / (APK + ".json")
    with apk.open("rb") as stream:
        apk_hash = hashlib.file_digest(stream, "sha256").hexdigest()
    require(json.loads(manifest.read_bytes()) == {
        "version": version, "versionCode": version_code(version), "sha256": apk_hash,
    }, "更新 JSON 与 APK 不一致")
    return {
        apk.name: (apk.stat().st_size, "sha256:" + apk_hash),
        manifest.name: (manifest.stat().st_size, "sha256:" + hashlib.sha256(manifest.read_bytes()).hexdigest()),
    }


def verify_assets(release, expected):
    actual = {asset["name"]: (asset["size"], asset.get("digest"))
              for asset in release["assets"] if asset["state"] == "uploaded"}
    require(len(release["assets"]) == len(expected) and actual == expected,
            "GitHub 发行附件名称、状态、大小或 SHA-256 不一致")


def publish(version, folder):
    expected = asset_metadata(version, folder)
    tag = "v" + version
    ref = "refs/tags/" + tag
    base = os.environ["GITHUB_SHA"]
    marker = f"<!-- mygo-actions-run:{os.environ['GITHUB_RUN_ID']} -->"
    commit_message = f"Release MyGo Android {tag}\n\n{marker}"
    main, target = remote_ref(MAIN), remote_ref(ref)
    matches = releases_for(tag)
    require(len(matches) <= 1, "发行记录重复")
    release = matches[0] if matches else None
    if release:
        require((release.get("body") or "").endswith(marker), "发行记录属于另一次运行")

    current = json.loads(CONFIG.read_text(encoding="utf-8"))["version"]
    if target:
        require(release and run("git", "log", "-1", "--format=%B", target) == commit_message
                and run("git", "rev-parse", target + "^") == base,
                "版本 tag 已被占用")
        run("git", "merge-base", "--is-ancestor", target, main)
    else:
        require(main == base and api("releases/latest")["tag_name"] == "v" + current,
                "main 或 Latest 已更新，请重新触发")
        prepare(version)
        run("git", "add", str(CONFIG), str(README))
        run("git", "-c", "user.name=github-actions[bot]",
            "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
            "commit", "-m", commit_message)
        target = run("git", "rev-parse", "HEAD")

    if not release:
        notes = os.environ.get("RELEASE_NOTES", "").strip() or f"万椿设备调试助手 Android {tag}。"
        release = api("releases", "--method", "POST", "--input", "-", data=json.dumps({
            "tag_name": tag, "target_commitish": "main", "name": tag,
            "body": notes + "\n\n" + marker, "draft": True, "prerelease": False,
        }, ensure_ascii=False))
    endpoint = f"releases/{release['id']}"
    if release["draft"]:
        present = {asset["name"]: asset for asset in release["assets"]}
        require(present.keys() <= expected.keys(), "草稿含有额外附件")
        for name, metadata in expected.items():
            asset = present.get(name)
            if asset and asset["state"] == "starter":
                run("gh", "api", f"{API}/releases/assets/{asset['id']}", "-X", "DELETE")
                asset = None
            if asset:
                require((asset["size"], asset.get("digest")) == metadata, "草稿已有不同内容的附件")
            else:
                run("gh", "release", "upload", tag, str(folder / name))
        verify_assets(api(endpoint), expected)
        if main == base:
            run("git", "push", "--atomic", f"--force-with-lease={MAIN}:{base}",
                f"--force-with-lease={ref}:", "origin", f"{target}:{MAIN}", f"{target}:{ref}")
        require(remote_ref(ref) == target, "远端 tag 与版本提交不一致")
        api(endpoint, "--method", "PATCH", "--input", "-",
            data=json.dumps({"draft": False, "make_latest": "true"}))

    latest = api("releases/latest")
    require(latest["id"] == release["id"] and latest["tag_name"] == tag
            and not latest["draft"] and not latest["prerelease"]
            and remote_ref(ref) == target, "Latest 或版本 tag 复核失败")
    verify_assets(latest, expected)
    print(latest["html_url"])


if __name__ == "__main__":
    operation, *args = sys.argv[1:]
    if operation == "plan":
        plan()
    elif operation == "prepare":
        prepare(*args)
    else:
        version, = args
        folder = Path("releases") / ("v" + version)
        if operation == "verify":
            print(json.dumps(asset_metadata(version, folder), indent=2))
        elif operation == "publish":
            publish(version, folder)
        else:
            raise SystemExit(f"Unknown operation: {operation}")
