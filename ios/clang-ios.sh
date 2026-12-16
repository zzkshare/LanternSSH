#!/bin/sh
set -eu
exec xcrun --sdk iphoneos clang -arch arm64 -isysroot "$SDKROOT" -miphoneos-version-min=17.0 "$@"
