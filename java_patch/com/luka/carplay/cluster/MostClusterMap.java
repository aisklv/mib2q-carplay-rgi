/*
 * MostClusterMap - CarPlay's picture inside the stock MAP view of a MOST cluster (Top-Kombi).
 *
 * On a MOST cluster stock keeps terminal 1: it chooses the view, the context and the encoder
 * rate, exactly as without CarPlay.  The encoder streams the first displayable of the active
 * context, so the only thing CarPlay changes is which context is composed while stock asks for
 * its map: 72 = {33} (or 76 = {58}, the alternative map) becomes 81 = {99}.  The arrows view (73)
 * and the blank context (75) are never touched; plane 99 has the size of the map view only.
 *
 * AltScreenModule's worker decides when the picture is composed; DisplayManagerMIB2High applies
 * the substitution and tells stock's listener the context stock asked for.
 *
 * The earlier design, where CarPlay owned terminal 1 for the whole session, is kept in the git
 * branch "most-takeover" (see docs/cluster-and-rgi/TOP_KOMBI_MOST.md).
 */
package com.luka.carplay.cluster;

public final class MostClusterMap {
    public static final int CTX_STOCK_MAP = 72;       /* {33} */
    public static final int CTX_STOCK_MAP_ALT = 76;   /* {58} */
    public static final int CTX_CARPLAY_MAP = 81;     /* {99} */
    /** Stock CombiMapController's full map rate; 1 (reduced) and 0 (off) are left alone. */
    public static final int STOCK_FULL_RATE = 10;

    /** Implemented by DisplayManagerMIB2High. */
    public interface Owner {
        /** Queue work on the HMI event thread, where stock issues its own terminal-1 switches. */
        void runOnHmiThread(Runnable work);
        /** HMI thread: re-issue stock's last terminal-1 context and rate, substituted anew. */
        void reapplyCluster();
    }

    private static volatile boolean composed;
    private static volatile int fullRate = STOCK_FULL_RATE;

    private MostClusterMap() { }

    /** True while CarPlay's map replaces the stock map wherever stock shows it. */
    public static boolean isComposed() { return composed; }

    public static void compose(int rate) {
        fullRate = rate;
        composed = true;
    }

    public static void release() { composed = false; }

    /** The context to compose for a stock terminal-1 request. */
    public static int substituteContext(int ctx) {
        return composed && (ctx == CTX_STOCK_MAP || ctx == CTX_STOCK_MAP_ALT) ? CTX_CARPLAY_MAP : ctx;
    }

    /** The encoder rate to send for a stock terminal-1 request. */
    public static int substituteRate(int rate) {
        return composed && rate == STOCK_FULL_RATE ? fullRate : rate;
    }
}
