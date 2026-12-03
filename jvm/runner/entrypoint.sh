#!/bin/sh
set -eu
size="$1"
main="$2"
head -c "$size" > /tmp/solution.jar
java -XX:+DisableAttachMechanism -XX:ActiveProcessorCount=1 -Xms8m -Xmx64m \
    -cp /tmp/solution.jar:/opt/kotlin-stdlib.jar "$main" || exit 1
