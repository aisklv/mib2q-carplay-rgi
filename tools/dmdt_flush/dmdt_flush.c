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
 * This interposes _exit: flush stdout and stderr, then leave through _Exit (the C99
 * name, resolved inside libc, so it does not come back here).  Nothing else is touched.
 * Used only for dmdt, by the installer's cluster gate and the cluster dump; never part
 * of the CarPlay runtime.  Harmless if dmdt exits through exit() instead.
 *
 * Copyright (c) 2026 LuKa (@LuKa_dev)
 */
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

void _exit(int status)
{
    (void)fflush(stdout);
    (void)fflush(stderr);
    _Exit(status);
}
