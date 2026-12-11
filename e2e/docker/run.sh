#!/bin/bash
# Runs the end-to-end tests in a container, on a display of its own, so that the IDEs and the Visual Studio
# Code they start do not open on your screen:
#
#     e2e/docker/run.sh            everything
#     e2e/docker/run.sh plugin     the tests of the plugin (./gradlew test), headless
#     e2e/docker/run.sh vscode     the extension: unit tests, e2e/scenario.json in a real editor, the UI
#     e2e/docker/run.sh smoke      the real IDEs (RustRover, CLion, PyCharm) with the plugin installed;
#                                  arguments after it go to Gradle: smoke --tests '*clionCpp'
#     e2e/docker/run.sh shell      a shell in the container
#
# The sources are copied into the container: nothing is built in the working tree. What is downloaded and
# built is kept between runs in ~/.cache/chelper-e2e, and the IDEs in ~/.cache/chelper-smoke (some 20 GB)
# and ~/.cache/chelper-vscode-test. The logs of the last run are in ~/.cache/chelper-e2e/out.
set -e
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
image=chelper-e2e
docker build -q -t $image --build-arg UID="$(id -u)" --build-arg GID="$(id -g)" "$here" >/dev/null
cache="$HOME/.cache"
mkdir -p "$cache/chelper-e2e" "$cache/chelper-smoke" "$cache/chelper-vscode-test"
mounts=(-v "$root:/src:ro" -v "$cache/chelper-e2e:$HOME/.cache/chelper-e2e" -v "$cache/chelper-smoke:$HOME/.cache/chelper-smoke"
    -v "$cache/chelper-vscode-test:$HOME/.cache/chelper-vscode-test")
# the Kotlin library KotlinInlinerTest inlines sample tasks against, if it is next to the project
[ -d "$root/../kotlin/src/main/kotlin" ] && mounts+=(-v "$(cd "$root/../kotlin/src/main/kotlin" && pwd):/kotlin-lib:ro")
tty=()
[ -t 0 ] && tty=(-it)
exec docker run --rm --init "${tty[@]}" --shm-size=2g --user "$(id -u):$(id -g)" \
    -e HOME="$HOME" -e GRADLE_USER_HOME="$HOME/.cache/chelper-e2e/gradle" -e CARGO_HOME="$HOME/.cache/chelper-e2e/cargo" \
    -e npm_config_cache="$HOME/.cache/chelper-e2e/npm" \
    "${mounts[@]}" $image "$@"
