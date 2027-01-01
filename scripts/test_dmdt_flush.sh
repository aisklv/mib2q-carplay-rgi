#!/bin/sh
# tools/dmdt_flush: a program that prints and leaves through _exit() loses its output
# when stdout is a file; with libdmdt_flush.so preloaded the output survives and the
# exit status is kept.  Needs an ELF LD_PRELOAD (Linux: run_linux_tests.sh); SKIP elsewhere.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
if [ "$(uname -s)" != Linux ]; then
    echo "SKIP (dmdt_flush: LD_PRELOAD interposition needs Linux; run via run_linux_tests.sh)"
    exit 0
fi
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
CC=${CC:-cc}
"$CC" -std=gnu99 -O2 -Wall -Wextra -Werror -shared -fPIC \
    "$ROOT/tools/dmdt_flush/dmdt_flush.c" -o "$T/libdmdt_flush.so"
cat > "$T/fake_dmdt.c" <<'EOF'
#include <stdio.h>
#include <unistd.h>
int main(void)
{
    printf("Cluster Display\n\tterminal: LVDS2\n\tcontext id: 72\n");
    fprintf(stderr, "stderr line\n");
    _exit(3);
}
EOF
"$CC" -std=gnu99 -O2 -Wall -Wextra -Werror "$T/fake_dmdt.c" -o "$T/fake_dmdt"

set +e
"$T/fake_dmdt" > "$T/plain" 2> "$T/plain_err"; plain_rc=$?
LD_PRELOAD="$T/libdmdt_flush.so" "$T/fake_dmdt" > "$T/shim" 2> "$T/shim_err"; shim_rc=$?
set -e
[ ! -s "$T/plain" ] || { echo "FAIL: premise - _exit kept redirected stdout without the shim"; exit 1; }
grep -q 'context id: 72' "$T/shim" || { echo "FAIL: shim did not flush stdout"; exit 1; }
grep -q 'stderr line' "$T/shim_err" || { echo "FAIL: stderr lost"; exit 1; }
[ "$plain_rc" = 3 ] && [ "$shim_rc" = 3 ] || { echo "FAIL: exit status $plain_rc / $shim_rc, want 3"; exit 1; }
# A pipe too, which is how the installer and the dump read it when not via a file.
LD_PRELOAD="$T/libdmdt_flush.so" "$T/fake_dmdt" 2>/dev/null | grep -q 'terminal: LVDS2' ||
    { echo "FAIL: shim did not flush into a pipe"; exit 1; }
# A program that never reaches _exit (killed by a signal after printing) keeps every
# finished line: the shim makes stdout line-buffered.
cat > "$T/fake_kill.c" <<'EOF'
#include <stdio.h>
#include <signal.h>
#include <unistd.h>
int main(void)
{
    printf("display 0\n\tcontext id: 10\n");
    kill(getpid(), SIGKILL);
    return 0;
}
EOF
"$CC" -std=gnu99 -O2 -Wall -Wextra -Werror "$T/fake_kill.c" -o "$T/fake_kill"
set +e
"$T/fake_kill" > "$T/kill_plain" 2>/dev/null
LD_PRELOAD="$T/libdmdt_flush.so" "$T/fake_kill" > "$T/kill_shim" 2>/dev/null
set -e
[ ! -s "$T/kill_plain" ] || { echo "FAIL: premise - SIGKILL kept block-buffered stdout"; exit 1; }
grep -q 'context id: 10' "$T/kill_shim" || { echo "FAIL: shim did not line-buffer stdout"; exit 1; }
echo "dmdt_flush: _exit output lost without the shim, kept with it (file and pipe), status kept: PASS"
