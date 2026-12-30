#!/usr/bin/env bash
set -euo pipefail

# Match Robolectric 4.14.1 and the API 26/35 tests. Verify each mirror's jar
# before letting the tests load it, including on the release runner.
dir="$RUNNER_TEMP/robolectric"
mkdir -p "$dir"
fetch_sdk() {
  local version="$1" digest="$2" jar="android-all-instrumented-$1.jar"
  local path="org/robolectric/android-all-instrumented/$version/$jar"
  for repo in https://repo.maven.apache.org/maven2 https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2; do
    if curl -fsSL --connect-timeout 15 --max-time 150 "$repo/$path" -o "$dir/$jar" &&
       echo "$digest  $dir/$jar" | sha256sum --check; then
      return 0
    fi
  done
  echo "Failed to fetch verified $jar" >&2
  return 1
}
fetch_sdk 15-robolectric-12650502-i7 33c2d7cc4186d4605269d5d411fa1818972c5b30a9f70bfbbd3d430b076af52f
fetch_sdk 8.0.0_r4-robolectric-r1-i7 712196356bf61fbcb186f41135c33e6d3416be31543d7be120a33bc898cc1208
echo "ROBOLECTRIC_SDK_DIR=$dir" >> "$GITHUB_ENV"
