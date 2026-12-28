#!/usr/bin/env python3
"""Push a local directory to a GitHub repo using the REST API (no git binary needed).

Handles the empty-repo quirk: git data APIs (blobs/trees/commits) return 409 on a
brand-new empty repository, so the first file is created through the Contents API
to bootstrap the initial commit, then everything is pushed in one tree commit.

Usage:
    GITHUB_TOKEN=... python3 ghpush.py <repo_dir> <repo_name> [--private] [--owner OWNER]
"""
import base64
import json
import os
import sys
import urllib.error
import urllib.request

API = "https://api.github.com"


def req(method, path, token, body=None, ok=(200, 201, 204)):
    url = API + path
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", "Bearer " + token)
    r.add_header("Accept", "application/vnd.github+json")
    r.add_header("X-GitHub-Api-Version", "2022-11-28")
    if data is not None:
        r.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(r, timeout=90) as resp:
            raw = resp.read().decode("utf-8", "replace")
            return resp.status, (json.loads(raw) if raw.strip() else None)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(raw)
        except Exception:
            parsed = {"message": raw}
        if e.code in ok:
            return e.code, parsed
        raise SystemExit("HTTP %d %s %s\n%s" % (e.code, method, path, raw[:800]))


def list_files(root):
    out = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in (".git", "build", "__pycache__")]
        for fn in filenames:
            if fn.endswith((".apk", ".class", ".dex", ".ap_")):
                continue
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, root).replace(os.sep, "/")
            out.append((full, rel))
    out.sort(key=lambda p: p[1])
    return out


def main():
    args = list(sys.argv[1:])
    if len(args) < 2:
        raise SystemExit(__doc__)
    repo_dir, repo_name = args[0], args[1]
    private = "--private" in args
    owner = args[args.index("--owner") + 1] if "--owner" in args else None
    branch = "main"

    token = os.environ.get("GITHUB_TOKEN", "").strip()
    if not token:
        raise SystemExit("GITHUB_TOKEN env var is empty")

    code, me = req("GET", "/user", token)
    login = me["login"]
    if owner is None:
        owner = login
    base = "/repos/%s/%s" % (owner, repo_name)
    print("token user:", login, "-> repo", owner + "/" + repo_name)

    code, repo = req("GET", base, token, ok=(200, 404))
    if code == 404:
        print("creating repo ...")
        code, repo = req("POST", "/user/repos" if owner == login else "/orgs/%s/repos" % owner,
                         token, {"name": repo_name, "private": private,
                                 "description": "AMLL (applemusic-like-lyrics) native Android port",
                                 "has_issues": True, "has_wiki": False})
        print("created:", repo.get("html_url"))
    else:
        print("repo exists:", repo.get("html_url"))

    files = list_files(repo_dir)
    print("files:", len(files))

    # --- Does the branch already have commits? The repo "size" field is in KB and can be
    #     0 for tiny repos, so probe the ref instead of trusting it. ---
    code, ref = req("GET", base + "/git/ref/heads/" + branch, token, ok=(200, 404))
    empty = code == 404
    parent_sha = None

    if empty:
        # bootstrap the first commit on an empty repo via the Contents API
        seed_path = None
        for full, rel in files:
            if rel == "README.md":
                seed_path = (full, rel)
                break
        if seed_path is None:
            seed_path = files[0]
        with open(seed_path[0], "rb") as f:
            b64 = base64.b64encode(f.read()).decode()
        code, res = req("PUT", base + "/contents/" + seed_path[1], token,
                        {"message": "init repository", "content": b64, "branch": branch})
        print("seeded", seed_path[1], "->", res.get("commit", {}).get("sha", "")[:12])
        code, ref = req("GET", base + "/git/ref/heads/" + branch, token)
        parent_sha = ref["object"]["sha"]
    else:
        parent_sha = ref["object"]["sha"]
        print("existing head:", parent_sha[:12])

    # --- blobs ---
    tree = []
    for full, rel in files:
        with open(full, "rb") as f:
            content = f.read()
        b64 = base64.b64encode(content).decode()
        code, blob = req("POST", base + "/git/blobs", token,
                         {"content": b64, "encoding": "base64"})
        tree.append({"path": rel, "mode": "100644", "type": "blob", "sha": blob["sha"]})
        print("  blob", rel, len(content))

    # --- tree (with base_tree so the seeded file is kept/replaced correctly) ---
    body = {"tree": tree}
    if parent_sha:
        code, commit = req("GET", base + "/git/commits/" + parent_sha, token)
        body["base_tree"] = commit["tree"]["sha"]
    code, t = req("POST", base + "/git/trees", token, body)
    tree_sha = t["sha"]

    # --- commit ---
    cbody = {"message": "AMLL Android native: lyric player library + demo", "tree": tree_sha}
    if parent_sha:
        cbody["parents"] = [parent_sha]
    code, commit = req("POST", base + "/git/commits", token, cbody)
    commit_sha = commit["sha"]

    # --- update branch ---
    if parent_sha:
        req("PATCH", base + "/git/refs/heads/" + branch, token,
            {"sha": commit_sha, "force": True})
    else:
        req("POST", base + "/git/refs", token, {"ref": "refs/heads/" + branch, "sha": commit_sha})
    print("pushed commit", commit_sha)
    print("DONE", repo.get("html_url"))


if __name__ == "__main__":
    main()
