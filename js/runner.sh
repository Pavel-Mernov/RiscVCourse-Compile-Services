#!/bin/sh
set -eu

ulimit -c 0
case "$2" in
    cjs|mjs) solution="/tmp/solution.$2" ;;
    *) exit 125 ;;
esac
/usr/bin/head -c "$1" > "$solution" || exit 125
node --max-old-space-size=96 "$solution" || exit 1
