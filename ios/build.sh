#!/bin/bash
set -euo pipefail

cd "$(dirname "$0")"
root="$PWD"
out="$root/out"
mkdir -p "$out"

engine() (
    cd "$root/engine"
    export SDKROOT="$(xcrun --sdk iphoneos --show-sdk-path)"
    export CGO_ENABLED=1 GOOS=ios GOARCH=arm64
    export CC="\"$root/clang-ios.sh\""
    go build -mod=readonly -trimpath -buildvcs=false -buildmode=c-archive -o "$out/libLantern.a" .
)

application() {
    xcodegen generate --spec project.yml
    xcodebuild -quiet -project LanternSSH.xcodeproj -scheme LanternSSH \
        -configuration Release -sdk iphoneos -destination "generic/platform=iOS" \
        -derivedDataPath "$out/DerivedData" CODE_SIGNING_ALLOWED=NO \
        CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
}

package_ipa() (
    cd "$out"
    source_app="DerivedData/Build/Products/Release-iphoneos/LanternSSH.app"
    test -x "$source_app/LanternSSH"
    staging="$(mktemp -d "$out/package.XXXXXXXX")"
    cd "$staging"
    app=Payload/LanternSSH.app
    mkdir Payload
    ditto "$out/$source_app" "$app"
    plutil -lint "$app/Info.plist"
    test "$(plutil -extract CFBundleExecutable raw "$app/Info.plist")" = LanternSSH
    test "$(plutil -extract CFBundleSupportedPlatforms.0 raw "$app/Info.plist")" = iPhoneOS
    xcrun lipo "$app/LanternSSH" -verify_arch arm64
    test ! -e "$app/embedded.mobileprovision"
    test ! -e "$app/_CodeSignature"
    ipa=LanternSSH-unsigned.ipa
    /usr/bin/zip -qry "$ipa" Payload
    unzip -tq "$ipa"
    mv "$ipa" "$out/$ipa"
    cd "$out"
    shasum -a 256 "$ipa" | tee "$ipa.sha256"
)

build() {
case "${1:-all}" in
    engine) engine ;;
    app) application ;;
    package) package_ipa ;;
    all) engine; application; package_ipa ;;
    *) echo "Usage: bash ios/build.sh engine|app|package|all" >&2; exit 2 ;;
esac
}

# Preserve the full log in Actions and surface the first compiler diagnostics
# in the check summary even when the error originates inside the linker.
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
    log="$out/build-${1:-all}.log"
    trap 'grep -Ei "(error:|undefined symbols|^ld:|^clang:|^go:|^fatal)" "$log" | head -n 12 | sed "s/^/::error::/" || true; tail -n 6 "$log" | sed "s/^/::error::/"' ERR
    build "$@" 2>&1 | tee "$log"
else
    build "$@"
fi
