#!/bin/sh
set -eu
AIRSIM_JSON_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)/build/dependencies
AIRSIM_JSON_JAR="$AIRSIM_JSON_DIR/json-20240303.jar"
mkdir -p "$AIRSIM_JSON_DIR"
if [ ! -f "$AIRSIM_JSON_JAR" ]; then
  curl -fsSL --retry 2 \
    https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar \
    -o "$AIRSIM_JSON_JAR"
fi
if [ "$(shasum -a 256 "$AIRSIM_JSON_JAR" | awk '{print $1}')" != \
  3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed ]; then
  echo 'org.json test dependency checksum mismatch' >&2
  exit 1
fi
printf '%s\n' "$AIRSIM_JSON_JAR"
