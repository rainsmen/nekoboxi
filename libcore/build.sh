#!/bin/bash
set -e

if [ -f ./env_java.sh ]; then source ./env_java.sh; fi
source ../buildScript/init/env_ndk.sh

BUILD=".build"

rm -rf $BUILD/android \
  $BUILD/java \
  $BUILD/javac-output \
  $BUILD/src

if [ -z "$GOPATH" ]; then
  GOPATH=$(go env GOPATH)
fi

# NaiveProxy is included via with_naive_outbound (cronet-go) alongside external libnaive.so fallback.
if [ "${THBOX_OFFLINE:-0}" = 1 ]; then
  export GOPROXY=off GOSUMDB=off
else
  go mod download
fi
# Shown in the about page and User-Agent. libcore registers no deprecated.Manager,
# so this does not turn sing-box deprecation warnings into fatal errors.
SING_BOX_VERSION=$(cat ../buildScript/lib/core/version.txt)
[[ "$SING_BOX_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid pinned core version" >&2; exit 1; }
LIBCORE_TARGET="${LIBCORE_TARGET:-android/arm64}"
LIBCORE_TAGS="${LIBCORE_TAGS:-with_conntrack,with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,with_tailscale,with_naive_outbound,ts_omit_logtail,ts_omit_ssh,ts_omit_drive,ts_omit_taildrop,ts_omit_webclient,ts_omit_doctor,ts_omit_capture,ts_omit_kube,ts_omit_aws,ts_omit_synology,ts_omit_bird}"
export GOBIND="$GOPATH/bin/gobind-matsuri"
"$GOPATH"/bin/gomobile-matsuri bind -v -target="$LIBCORE_TARGET" -androidapi 29 -cache "$(realpath $BUILD)" -trimpath -ldflags="-s -w -checklinkname=0 -X github.com/sagernet/sing-box/constant.Version=${SING_BOX_VERSION}" -tags="$LIBCORE_TAGS" . || exit 1
rm -r libcore-sources.jar

proj=../app/libs
mkdir -p $proj
cp -f libcore.aar $proj
echo ">> install $(realpath $proj)/libcore.aar"
