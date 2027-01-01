/*
 * libdmdt_flush.so - LD_PRELOAD shim for /eso/bin/apps/dmdt (DisplayManager debug tool).
 *
 * dmdt prints its gs/gd/gc report through stdio and then leaves through _exit(), which
 * skips the stdio flush.  On a terminal stdout is line-buffered, so an interactive run
 * looks fine; redirected into a file or a pipe it is block-buffered, and the report
 * (well under one buffer) is thrown away with the process.  Reported for the Harman
 * MHI2 dmdt by MacsInSpace/mib-cluster-map, which preloads the same idea; whether the
 * MHI2Q dmdt behaves the same is what the cluster dump records.
 *
 * Two layers.  (1) A constructor makes stdout line-buffered, as it is on a terminal, so
 * every finished line is written at once and the report no longer depends on how dmdt
 * leaves.  This is the layer that matters: the first cluster dump from an MHI2Q P4212 unit
 * showed the _exit() layer alone is not enough (dmdt exited with status 0, gs/gd came back
 * empty and gc was cut at a 10240-byte block boundary).  (2) _exit is interposed: flush
 * stdout and stderr, then leave through _Exit (the C99 name, resolved inside libc, so it
 * does not come back here).  Nothing else is touched.
 * Used only for dmdt, by the installer's cluster gate and the cluster dump; never part
 * of the CarPlay runtime.  Harmless if dmdt exits through exit() instead.
 *
 * Copyright (c) 2026 LuKa (@LuKa_dev)
 */
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

static void dmdt_line_buffered(void) __attribute__((constructor));
static void dmdt_line_buffered(void)
{
    (void)setvbuf(stdout, NULL, _IOLBF, 0);
}

void _exit(int status)
{
    (void)fflush(stdout);
    (void)fflush(stderr);
    _Exit(status);
}
