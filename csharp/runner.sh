#!/bin/sh
set -eu

ulimit -c 0
/usr/bin/head -c "$1" > /tmp/Solution.dll || exit 125
dotnet exec --runtimeconfig /opt/runner/Solution.runtimeconfig.json /tmp/Solution.dll || exit 1
