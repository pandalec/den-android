#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd "$script_dir/.." && pwd)
cd "$repo_root"
out=$1
mkdir -p "$out"
if git rev-parse --is-inside-work-tree > /dev/null 2>&1; then
    if [ -n "$(git status --porcelain --untracked-files=all)" ]; then
        printf 'Test lane requires a clean source tree\n' >&2
        exit 2
    fi
    git rev-parse HEAD > "$out/source-revision.txt"
    git rev-parse 'HEAD^{tree}' > "$out/source-tree.txt"
    git status --porcelain=v1 --untracked-files=all > "$out/source-status.txt"
    {
        git diff --binary HEAD
        git ls-files --others --exclude-standard -z | LC_ALL=C sort -z | xargs -0 -r sha256sum
    } | sha256sum | cut -d ' ' -f1 > "$out/worktree-sha256.txt"
else
    test -f SOURCE_REVISION
    sed -n 's/^base=//p' SOURCE_REVISION > "$out/source-revision.txt"
    sed -n 's/^worktree-sha256=//p' SOURCE_REVISION > "$out/worktree-sha256.txt"
    test "$(wc -l < "$out/source-revision.txt")" -eq 1
    test "$(wc -l < "$out/worktree-sha256.txt")" -eq 1
    grep -Eq '^[0-9a-f]{64}$' "$out/source-revision.txt"
    grep -Eq '^[0-9a-f]{64}$' "$out/worktree-sha256.txt"
    printf 'mirror\n' > "$out/source-tree.txt"
    printf 'mode=mirror\n' > "$out/source-status.txt"
fi
find . \( -name .git -o -name .gradle -o -name build -o -name local.properties -o -name .idea -o -name '*.iml' -o -name __pycache__ -o -name '*.pyc' -o -name SOURCE_REVISION \) -prune -o -type f -print0 |
    LC_ALL=C sort -z |
    xargs -0 -r sha256sum |
    sha256sum |
    cut -d ' ' -f1 > "$out/mirror-sha256.txt"
