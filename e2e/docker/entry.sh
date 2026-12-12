#!/bin/bash
# Inside the container: copies the sources to a place of its own, so that nothing is built in your working
# tree, starts a virtual display, and runs what was asked for. See run.sh.
set -u
WORK=/tmp/chelper
OUT="$HOME/.cache/chelper-e2e/out"
mkdir -p "$WORK" "$OUT"
rsync -a --delete --exclude build --exclude node_modules --exclude .gradle --exclude .kotlin --exclude out \
    --exclude dist --exclude .intellijPlatform --exclude '*.vsix' --exclude .git /src/ "$WORK/"
cd "$WORK"

Xvfb :99 -screen 0 1920x1080x24 -nolisten tcp >"$OUT/xvfb.log" 2>&1 &
export DISPLAY=:99
for i in $(seq 50); do xdpyinfo >/dev/null 2>&1 && break; sleep 0.2; done
eval "$(dbus-launch --sh-syntax)"
openbox >"$OUT/openbox.log" 2>&1 &

# the image has every tool: a test that finds one missing has found something wrong
export CHELPER_REQUIRE_TOOLS=1

failed=()
step() {
    local name=$1
    shift
    echo "=== $name"
    if "$@" >"$OUT/$name.log" 2>&1; then
        echo "    passed"
    else
        echo "    FAILED, the end of $OUT/$name.log:"
        tail -40 "$OUT/$name.log" | sed 's/^/    | /'
        failed+=("$name")
    fi
}

library=()
[ -d /kotlin-lib/net ] && library=(-PchelperTestLibrary=/kotlin-lib)
# what the tests that failed said: Gradle only names them
failures() {
    python3 - "$OUT/plugin-failures.txt" <<'PY'
import glob, sys, xml.etree.ElementTree as E
out = []
for file in sorted(glob.glob("build/test-results/test/*.xml")):
    for case in E.parse(file).getroot().findall("testcase"):
        for kind in ("failure", "error"):
            said = case.find(kind)
            if said is not None:
                text = said.get("message") or said.text or ""
                out.append("## %s.%s\n%s\n...\n%s\n" % (case.get("classname"), case.get("name"), text[:1500], text[-2500:]))
open(sys.argv[1], "w").write("\n".join(out))
print("".join(text.split("\n", 1)[0] + "\n" + text.split("\n", 2)[1][:300] + "\n" for text in out))
PY
}
plugin() {
    step plugin ./gradlew --no-daemon test buildPlugin :runtime:jar "${library[@]}" \
        -PchelperTestRustCargo="$HOME/.cache/chelper-e2e/cargo-target"
    [[ " ${failed[*]} " == *" plugin "* ]] && failures | sed 's/^/    | /'
}
vscode() {
    step vscode-install bash -c 'cd vscode && npm ci'
    step vscode-unit bash -c 'cd vscode && npm test'
    step vscode-integration bash -c 'cd vscode && npm run integration'
    step vscode-smoke bash -c 'cd vscode && npm run smoke'
}
smoke() {
    # the plugin the IDEs get is built from these sources, not one that happens to be there
    step plugin-zip ./gradlew --no-daemon buildPlugin
    step ide-smoke ./gradlew --no-daemon -p smoke test "$@"
    grep -h '^\s*\[smoke\].*\(passed,\|FAILED\)' "$OUT/ide-smoke.log" | sed 's/^\s*/    /'
}

what=${1:-all}
[ $# -gt 0 ] && shift
case "$what" in
    all) plugin; vscode; smoke ;;
    plugin) plugin ;;
    vscode) vscode ;;
    smoke) smoke "$@" ;;
    shell) exec bash ;;
    *) echo "usage: run.sh [all|plugin|vscode|smoke [gradle arguments]|shell]"; exit 2 ;;
esac
if [ ${#failed[@]} -gt 0 ]; then
    echo "FAILED: ${failed[*]}  (logs in $OUT)"
    exit 1
fi
echo "All passed  (logs in $OUT)"
