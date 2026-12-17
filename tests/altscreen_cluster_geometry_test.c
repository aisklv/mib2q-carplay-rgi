/* Cluster geometry from the environment: the VC panel stays byte-for-byte when nothing
 * (or the VC size) is set; a Top-Kombi window replaces size, millimetres and all three
 * safe frames; malformed values fall back without half-applying. */
#include "../common/cluster_geometry.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static const char *env_w, *env_h, *env_pw, *env_ph, *env_safe;

static const char *fake_getenv(const char *name)
{
    if (!strcmp(name, "ALTSCREEN_W")) return env_w;
    if (!strcmp(name, "ALTSCREEN_H")) return env_h;
    if (!strcmp(name, "ALTSCREEN_PHYS_W")) return env_pw;
    if (!strcmp(name, "ALTSCREEN_PHYS_H")) return env_ph;
    if (!strcmp(name, "ALTSCREEN_SAFE")) return env_safe;
    return NULL;
}

static void set(const char *w, const char *h, const char *pw, const char *ph, const char *safe)
{
    env_w = w; env_h = h; env_pw = pw; env_ph = ph; env_safe = safe;
}

static int rect_is(alt_rect_t r, int x, int y, int w, int h)
{
    return r.x == x && r.y == y && r.w == w && r.h == h;
}

static void expect_vc(const alt_cluster_geometry_t *g)
{
    assert(!g->custom);
    assert(g->width == 1440 && g->height == 542);
    assert(g->phys_w_mm == 292 && g->phys_h_mm == 110);
    assert(rect_is(g->full, 330, 88, 780, 294));
    assert(rect_is(g->sport, 108, 88, 348, 294));
    assert(rect_is(g->classic, 538, 88, 360, 294));
}

static int resolve(alt_cluster_geometry_t *g)
{
    memset(g, 0x5a, sizeof(*g));   /* every field must be written */
    return alt_cluster_geometry_resolve(g, fake_getenv);
}

int main(void)
{
    alt_cluster_geometry_t g;

    /* Nothing set, empty values, or the VC panel itself: VC, extras ignored. */
    set(NULL, NULL, NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_OK); expect_vc(&g);
    set("", "", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_OK); expect_vc(&g);
    set("1440", "542", "100", "50", "0,0,10,10");
    assert(resolve(&g) == ALT_GEOM_OK); expect_vc(&g);

    /* Top-Kombi window: size, derived millimetres (VC pitch, rounded), whole-frame safe area. */
    set("800", "298", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_OK);
    assert(g.custom && g.width == 800 && g.height == 298);
    assert(g.phys_w_mm == 162 && g.phys_h_mm == 60);   /* 800*292/1440=162.2, 298*110/542=60.5 */
    assert(rect_is(g.full, 0, 0, 800, 298));
    assert(rect_is(g.sport, 0, 0, 800, 298) && rect_is(g.classic, 0, 0, 800, 298));

    /* Explicit millimetres and safe frame (mib-cluster-map's A6 C7.5 insets). */
    set("800", "298", "152", "57", "127,0,546,298");
    assert(resolve(&g) == ALT_GEOM_OK);
    assert(g.phys_w_mm == 152 && g.phys_h_mm == 57);
    assert(rect_is(g.full, 127, 0, 546, 298) && rect_is(g.classic, 127, 0, 546, 298));
    set("800", "480", NULL, NULL, "0,0,800,480");
    assert(resolve(&g) == ALT_GEOM_OK && rect_is(g.sport, 0, 0, 800, 480));

    /* Size problems: the VC panel, untouched. */
    set("800", NULL, NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("800", "29x", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("-800", "298", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set(" 800", "298", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("158", "298", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("1922", "298", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("800", "1082", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("9999999", "298", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_SIZE); expect_vc(&g);
    set("1440", "455", NULL, NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_ODD_SIZE); expect_vc(&g);

    /* Millimetre problems: custom window with derived millimetres. */
    set("800", "298", "152", NULL, NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_PHYS);
    assert(g.custom && g.phys_w_mm == 162 && g.phys_h_mm == 60);
    set("800", "298", "5", "57", NULL);
    assert(resolve(&g) == ALT_GEOM_BAD_PHYS && g.phys_w_mm == 162);

    /* Safe-frame problems: custom window, whole frame. */
    {
        static const char *bad[] = {
            "127,0,546", "127,0,546,298,1", "127,0,674,298", "0,1,800,298", "0,0,0,298",
            "a,0,10,10", "1,,2,3", ",0,10,10", "0,0,10,10,", "1234567,0,1,1",
            "0,0,1,1 ", "00000000000000000000000000000000000000000000000000,0,1,1"
        };
        unsigned i;
        for (i = 0; i < sizeof(bad) / sizeof(bad[0]); ++i) {
            set("800", "298", NULL, NULL, bad[i]);
            assert(resolve(&g) == ALT_GEOM_BAD_SAFE);
            assert(g.custom && rect_is(g.full, 0, 0, 800, 298) && rect_is(g.sport, 0, 0, 800, 298));
        }
    }
    /* A millimetre problem is reported first, the safe frame still applies. */
    set("800", "298", "x", "57", "127,0,546,298");
    assert(resolve(&g) == ALT_GEOM_BAD_PHYS && rect_is(g.full, 127, 0, 546, 298));

    assert(strcmp(alt_cluster_geometry_problem(ALT_GEOM_ODD_SIZE), "ok") != 0);
    assert(strcmp(alt_cluster_geometry_problem(ALT_GEOM_OK), "ok") == 0);
    printf("altscreen_cluster_geometry_test: PASS\n");
    return 0;
}
