#!/usr/bin/env bash
set -euo pipefail
if [ "${THBOX_OFFLINE:-0}" = 1 ]; then
  export GOPROXY=off GOSUMDB=off
fi
source ../buildScript/init/env_ndk.sh
GOPATH=${GOPATH:-$(go env GOPATH)}
gopath_first="${GOPATH%%:*}"
expected=$(git -C .. ls-files -s libcore/gomobile | awk '{print $2}')
actual=$(git -C gomobile rev-parse HEAD)
[[ -n "$expected" && "$actual" == "$expected" ]] || { echo "gomobile gitlink mismatch" >&2; exit 1; }
# Rebuild from the pinned local source. Go's build cache makes this inexpensive.
(cd gomobile && go install ./cmd/gomobile ./cmd/gobind)
mv "$gopath_first/bin/gomobile" "$gopath_first/bin/gomobile-matsuri"
mv "$gopath_first/bin/gobind" "$gopath_first/bin/gobind-matsuri"
export GOBIND="$gopath_first/bin/gobind-matsuri"
# gomobile init without -openal only recreates $GOPATH/pkg/gomobile and runs
# `go install golang.org/x/mobile/cmd/gobind@latest`, which breaks THBOX_OFFLINE=1
# and bypasses the pinned local gobind built above. gomobile bind validates NDK via envInit().
mkdir -p "$gopath_first/pkg/gomobile"
