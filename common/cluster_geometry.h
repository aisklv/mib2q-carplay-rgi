/*
 * Cluster display geometry advertised to the phone for stream 111.
 *
 * Two shapes:
 *   - The Audi Virtual Cockpit panel (default): 1440x542, 292x110 mm, three nested
 *     safe frames (fullscreen, Sport compact, Classic compact).  Constants below.
 *   - A custom window, for a Top-Kombi whose colour display gets the stock map over
 *     MOST: the size of the stock cluster map window 33, from the environment
 *     (carplay.env, written by the installer):
 *       ALTSCREEN_W, ALTSCREEN_H      frame size in pixels; the same keys
 *                                     altscreen_render reads for its plane-99 window
 *       ALTSCREEN_PHYS_W, ALTSCREEN_PHYS_H
 *                                     optional, millimetres; default derived from the
 *                                     VC pixel pitch (292/1440, 110/542 mm per pixel)
 *       ALTSCREEN_SAFE=x,y,w,h        optional safe frame; default the whole frame
 *     All three view areas then carry the same safe frame, so the Audi View
 *     button's index 0/1/2 stays valid and changes nothing.
 *
 * Anything unset, malformed or out of range keeps the VC panel, byte for byte as
 * before; the caller logs the reason.  Header-only and free of framework
 * dependencies so the host test compiles it alone.
 *
 * Copyright (c) 2026 LuKa (@LuKa_dev)
 */
#ifndef CARPLAY_ALTSCREEN_CLUSTER_GEOMETRY_H
#define CARPLAY_ALTSCREEN_CLUSTER_GEOMETRY_H

#include <stdlib.h>
#include <string.h>

/* Audi Kombi (instrument-cluster) panel — from firmware qcdisplaycfg_MMX2.xml
 * "Audi 1440x542 Kombi panel" (uVisWidth 1440 / uVisHeight 542); LVDS2 = Cluster
 * Display (displaymanager.json id 4).  CarPlay encodes the 111 stream at the size
 * we advertise here, so this MUST equal the panel. */
#define CLUSTER_W       1440
#define CLUSTER_H       542

/* Physical panel size in millimetres, as widthPhysical/heightPhysical.
 *
 * The Audi Virtual Cockpit is a 12.3" panel: 1440x542 across a 312.4 mm diagonal is 4.93 px/mm,
 * i.e. 292 x 110 mm at ~125 dpi.  This used to advertise 180 x 68, which is 8.00 px/mm = 203 dpi
 * and implies a 7.6" cluster - wrong by a wide margin, and wrong in the direction that matters.
 *
 * Stock advertises 188 x 88 for the main panel (AbstractTerminalModeConfiguration:
 * sysConst(522) == 2 ? 188 : 152 / 88 : 91), i.e. 5.45 px/mm = 138 dpi, implying 8.17" - which
 * matches the real 8.25" screen.  292 x 110 implies 12.28" against a real 12.3", so the cluster is
 * legitimately slightly COARSER than the main screen (125/138 = 0.91x).  180 x 68 claimed the
 * opposite and by a lot (1.47x) for a panel it described as 7.6".
 *
 * NOTE, so nobody rebuilds a story on this: this is a correctness fix, not a known fix for the
 * old-iOS connect failures.  iOS <= 26 does carry a single car-wide zoomFactor
 * (-[CRCarKitServiceAgent fetchCarPlayControlAdvertisingForUSBWithReply:] ->
 * initWithDisplayScaleMode:zoomFactor:) where iOS 27 uses zoomFactorByDisplayIndex, but that zoom
 * is looked up from the phone's own CRCarPlayCapabilities store by vehicle UUID - it is NOT derived
 * from these fields.  Where our physical size is actually read is CarKit's display parsing, which
 * has not been decompiled for this field.  See docs/connect-and-usb/IOS_VERSION_GATE.md. */
#define CLUSTER_PHYS_W  292
#define CLUSTER_PHYS_H  110

/* Instrument-cluster calibration grid is 16 columns (A..P) by 6 rows on the
 * 1440x542 panel: one column is exactly 90 px; the row boundaries are rounded
 * to 0/90/181/271/361/452/542.
 *
 * CarKit 26.6 represents CARScreenViewArea.visibleFrame and safeFrame as two
 * separate CGRects.  The 1440x542 cluster stream is rejected during activation
 * when either declared visibleFrame is reduced to our physical safe region, so
 * both advertised view areas must retain the full encoded visibleFrame.  The
 * physical non-rectangular masks cannot be represented exactly; keep critical
 * UI in the nested safe frame:
 *
 *   fullscreen rectangular safeArea: x 330..1110, y 88..382 = (330,88) 780x294
 *              (clears the left/right small-stage gauge bezels in D4..D5 and M4..M5)
 *   sportscreen rectangular safeArea (compact Sport layout):
 *              = x 108..456, y 88..382 = (108,88) 348x294
 *              (clears the top-left bezel in B2 and the central tachometer in F3..F4)
 *   classicscreen compact safeArea, between the two big gauges, 2 px left of centre:
 *              = x 538..898, y 88..382 = (538,88) 360x294
 *
 * Top/bottom edges: the VC top header border ends at y=84 and the translucent
 * NavStatus bar ("10ft ... 100ft N" in fullscreen, "offroad" in small stage)
 * starts at y=384 over row 5 while row 6 is behind the clock/temperature bar.
 * Maps anchors its bottom text to the safeArea edge, so y=88..382 keeps the
 * full safe frame strictly between both bars (calibration-grid photos,
 * 2026-09-19 and 2026-11-04).
 *
 * The background may render under a physical mask; route focus and critical UI
 * stay inside these nested safe rectangles. */
#define FULL_SAFE_X     330
#define FULL_SAFE_Y      88
#define FULL_SAFE_W     780
#define FULL_SAFE_H     294

/* Zone safe areas run y=88..382 (294 px tall): CarPlaySupport's
 * CPSInstrumentClusterCardLayout treats a safe area narrower than ~498 px (660 px at its
 * 0.153 mm reference pitch, our pitch 292/1440 mm) as "narrow" and then needs
 * 0.3*height > ~86.8 px for the centred card layout; below that it logs "Undefined layout
 * (0), will not show cluster content" and hides ETA and turn card for third-party apps. */
#define SMALLSCREEN_SAFE_X      108
#define SMALLSCREEN_SAFE_Y       88
#define SMALLSCREEN_SAFE_W      348
#define SMALLSCREEN_SAFE_H      294
/* Not 540: a view-area switch between two safe areas with the same centre x (540+360/2 ==
 * 330+780/2 == 720) leaves a third-party app's maneuver card at the compact width against
 * the left edge of the fullscreen safe area until the next showUI with another position.
 * Sport <-> fullscreen, whose centres differ, never did. With the compact area 2 px off
 * centre the phone lays the card out again by itself (iOS 26.6.2, Waze, card position
 * Centre, 2026-12-07; issue #119). */
#define CLASSICSCREEN_SAFE_X    538
#define CLASSICSCREEN_SAFE_W    360
typedef char alt_safe_centres_differ[
    (2 * CLASSICSCREEN_SAFE_X + CLASSICSCREEN_SAFE_W != 2 * FULL_SAFE_X + FULL_SAFE_W &&
     2 * SMALLSCREEN_SAFE_X + SMALLSCREEN_SAFE_W != 2 * FULL_SAFE_X + FULL_SAFE_W) ? 1 : -1];

/* Custom window bounds.  Even sizes only: the phone encodes the frame as H.264 and
 * the OMX decoder sizes its port from it (window 33 can be odd, e.g. 1440x455 on a
 * Q7; the installer rounds down). */
#define ALT_GEOM_MIN_W      160
#define ALT_GEOM_MAX_W     1920
#define ALT_GEOM_MIN_H       96
#define ALT_GEOM_MAX_H     1080
#define ALT_GEOM_MIN_MM      20
#define ALT_GEOM_MAX_MM     600

typedef struct alt_rect {
    int x, y, w, h;
} alt_rect_t;

typedef struct alt_cluster_geometry {
    int width, height;              /* advertised and encoded frame */
    int phys_w_mm, phys_h_mm;       /* widthPhysical / heightPhysical */
    alt_rect_t full, sport, classic;/* safe frames of view areas 0, 1, 2 */
    int custom;                     /* 0 = VC panel, 1 = window from the environment */
} alt_cluster_geometry_t;

typedef const char *(*alt_geom_getenv_fn)(const char *name);

/* Why the environment was not used (ALT_GEOM_OK when it was, or when it was unset). */
enum {
    ALT_GEOM_OK = 0,
    ALT_GEOM_BAD_SIZE,          /* ALTSCREEN_W/H missing one, not a number or out of range */
    ALT_GEOM_ODD_SIZE,          /* odd width or height */
    ALT_GEOM_BAD_PHYS,          /* ALTSCREEN_PHYS_W/H malformed: derived instead */
    ALT_GEOM_BAD_SAFE           /* ALTSCREEN_SAFE malformed or outside the frame: whole frame */
};

/* Strict decimal: digits only (no sign, no spaces), at most 6 of them. */
static int alt_geom_parse_uint(const char *s, int *out)
{
    int v = 0, n = 0;
    if (!s || !*s) return -1;
    for (; *s; ++s, ++n) {
        if (*s < '0' || *s > '9' || n >= 6) return -1;
        v = v * 10 + (*s - '0');
    }
    *out = v;
    return 0;
}

/* "x,y,w,h" with strict decimals. */
static int alt_geom_parse_rect(const char *s, alt_rect_t *r)
{
    char buf[48];
    char *field[4];
    int value[4];
    size_t len;
    int i = 0;
    char *p;
    if (!s) return -1;
    len = strlen(s);
    if (len == 0 || len >= sizeof(buf)) return -1;
    memcpy(buf, s, len + 1);
    field[i++] = buf;
    for (p = buf; *p; ++p) {
        if (*p == ',') {
            if (i == 4) return -1;
            *p = 0;
            field[i++] = p + 1;
        }
    }
    if (i != 4) return -1;
    for (i = 0; i < 4; ++i)
        if (alt_geom_parse_uint(field[i], &value[i]) != 0) return -1;
    r->x = value[0]; r->y = value[1]; r->w = value[2]; r->h = value[3];
    return 0;
}

static void alt_cluster_geometry_vc(alt_cluster_geometry_t *g)
{
    g->width = CLUSTER_W;
    g->height = CLUSTER_H;
    g->phys_w_mm = CLUSTER_PHYS_W;
    g->phys_h_mm = CLUSTER_PHYS_H;
    g->full.x = FULL_SAFE_X;               g->full.y = FULL_SAFE_Y;
    g->full.w = FULL_SAFE_W;               g->full.h = FULL_SAFE_H;
    g->sport.x = SMALLSCREEN_SAFE_X;       g->sport.y = SMALLSCREEN_SAFE_Y;
    g->sport.w = SMALLSCREEN_SAFE_W;       g->sport.h = SMALLSCREEN_SAFE_H;
    g->classic.x = CLASSICSCREEN_SAFE_X;   g->classic.y = SMALLSCREEN_SAFE_Y;
    g->classic.w = CLASSICSCREEN_SAFE_W;   g->classic.h = SMALLSCREEN_SAFE_H;
    g->custom = 0;
}

/* Fill *g from the environment.  Returns ALT_GEOM_OK or the first problem found;
 * on a size problem *g is the VC panel, on a PHYS/SAFE problem the custom window
 * with the derived size / whole-frame safe area. */
static int alt_cluster_geometry_resolve(alt_cluster_geometry_t *g, alt_geom_getenv_fn get)
{
    const char *ew = get("ALTSCREEN_W"), *eh = get("ALTSCREEN_H");
    const char *pw = get("ALTSCREEN_PHYS_W"), *ph = get("ALTSCREEN_PHYS_H");
    const char *safe = get("ALTSCREEN_SAFE");
    int w, h, mw, mh, rc = ALT_GEOM_OK;
    alt_rect_t r;

    alt_cluster_geometry_vc(g);
    if ((!ew || !*ew) && (!eh || !*eh)) return ALT_GEOM_OK;
    if (alt_geom_parse_uint(ew, &w) != 0 || alt_geom_parse_uint(eh, &h) != 0 ||
        w < ALT_GEOM_MIN_W || w > ALT_GEOM_MAX_W || h < ALT_GEOM_MIN_H || h > ALT_GEOM_MAX_H)
        return ALT_GEOM_BAD_SIZE;
    if ((w & 1) || (h & 1)) return ALT_GEOM_ODD_SIZE;
    if (w == CLUSTER_W && h == CLUSTER_H) return ALT_GEOM_OK;   /* the VC panel itself */

    g->custom = 1;
    g->width = w;
    g->height = h;
    g->phys_w_mm = (w * CLUSTER_PHYS_W + CLUSTER_W / 2) / CLUSTER_W;
    g->phys_h_mm = (h * CLUSTER_PHYS_H + CLUSTER_H / 2) / CLUSTER_H;
    if ((pw && *pw) || (ph && *ph)) {
        if (alt_geom_parse_uint(pw, &mw) == 0 && alt_geom_parse_uint(ph, &mh) == 0 &&
            mw >= ALT_GEOM_MIN_MM && mw <= ALT_GEOM_MAX_MM &&
            mh >= ALT_GEOM_MIN_MM && mh <= ALT_GEOM_MAX_MM) {
            g->phys_w_mm = mw;
            g->phys_h_mm = mh;
        } else {
            rc = ALT_GEOM_BAD_PHYS;
        }
    }
    r.x = 0; r.y = 0; r.w = w; r.h = h;
    if (safe && *safe) {
        alt_rect_t s;
        if (alt_geom_parse_rect(safe, &s) == 0 && s.w > 0 && s.h > 0 &&
            s.x + s.w <= w && s.y + s.h <= h)
            r = s;
        else if (rc == ALT_GEOM_OK)
            rc = ALT_GEOM_BAD_SAFE;
    }
    g->full = r;
    g->sport = r;
    g->classic = r;
    return rc;
}

static const char *alt_cluster_geometry_problem(int rc)
{
    switch (rc) {
    case ALT_GEOM_BAD_SIZE: return "ALTSCREEN_W/H missing or out of range";
    case ALT_GEOM_ODD_SIZE: return "ALTSCREEN_W/H must be even";
    case ALT_GEOM_BAD_PHYS: return "ALTSCREEN_PHYS_W/H malformed, derived from the VC pitch";
    case ALT_GEOM_BAD_SAFE: return "ALTSCREEN_SAFE malformed or outside the frame, whole frame";
    default: return "ok";
    }
}

#endif /* CARPLAY_ALTSCREEN_CLUSTER_GEOMETRY_H */
