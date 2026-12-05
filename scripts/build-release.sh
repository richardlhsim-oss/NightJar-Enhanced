#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

bash ./gradlew --no-daemon --max-workers=2 \
    :app:lintRelease :app:testDebugUnitTest
bash ./gradlew --no-daemon --max-workers=2 \
    :app:assembleRelease :app:bundleRelease

artifacts=(
    app/build/outputs/apk/release/app-release.apk
    app/build/outputs/bundle/release/app-release.aab
)
sha256sum "${artifacts[@]}"
wc -c "${artifacts[@]}"
