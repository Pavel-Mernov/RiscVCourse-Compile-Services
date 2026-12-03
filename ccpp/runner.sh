#!/bin/sh
set -eu

/usr/bin/head -c "$1" > /work/solution || exit 125
/usr/bin/chmod 500 /work/solution || exit 125
/work/solution || exit 1
