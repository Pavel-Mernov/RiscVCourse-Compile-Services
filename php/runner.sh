#!/bin/sh
set -eu

/usr/bin/head -c "$1" > /tmp/solution.php || exit 125
php -n -d memory_limit=64M -d display_errors=stderr /tmp/solution.php || exit 1
