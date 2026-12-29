#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
version=$(cat buildScript/lib/core/version.txt)
branch=$(git config -f .gitmodules submodule.sing-box.branch)
if [[ "$branch" != "$version-neko" ]]; then
  echo "Core version $version disagrees with $branch" >&2
  exit 1
fi
# The fork is based directly on an upstream release. Gitlinks do not fetch tags.
base=$(git -C sing-box rev-parse HEAD^)
read -r pinned revision < buildScript/lib/core/upstream.lock
if [[ "$pinned" != "$version" || "$base" != "$revision" ]]; then
  echo "Expected $pinned ($revision), got $version ($base)" >&2
  exit 1
fi
