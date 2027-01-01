/*
 * AltScreenModule — cluster (LVDS2 / terminal 1) CONTEXT MANAGER.
 *
 * TWO custom contexts: dc[81] = {99} is the plain CarPlay cluster map and dc[80] adds the
 * maneuver popup/backing planes {98,101,102}.  Every new CarPlay session starts in 81.  Context
 * 80 is permitted after RouteGuidance starts its BAP session; KDK visibility follows stock BAP.
 * Takeover waits for the renderer's first
 * posted PRISM/video frame; ownership intent still starts immediately. Disconnect restores 74.
 *
 * Top-Kombi (map over MOST, sysConst(541) != 2): stock keeps terminal 1 - views, contexts and
 * encoder rate - and only the picture of its MAP view is replaced (72 -> 81 = {99},
 * MostClusterMap).  The worker composes that replacement while Maps on Cluster is on and the
 * renderer has posted a frame, and withdraws it otherwise.  See docs/cluster-and-rgi/TOP_KOMBI_MOST.md.
 *
 * The CarPlay supervisor keeps both renderers alive for the dio_manager generation, so windows
 * 98/99 exist throughout the session. The only connected-session transition is 81 -> 80 after
 * BAP session start, and 80 -> 81 after VC withdraws KDK visibility when
 * guidance/presentation goes away.
 *
 * The context table itself (dc[80], dc[81]) is built at init by the patched
 * DisplayManagerMIB2High; getMappedInternalContext is identity on MIB2High, so
 * switchContext(80/81) lands on exactly those contexts.
 *
 * There is exactly ONE persistent worker for the module lifetime and it is the SOLE caller of
 * DisplayManager.switchContext on a Virtual Cockpit.  Single writer => two switches can never race the
 * bounce+settle, and no stale per-session worker can exist.  start()/stop() only publish the
 * desired context; the worker converges the cluster to it.
 *
 * Copyright (c) 2026 LuKa (@LuKa_dev)
 */
package com.luka.carplay.core;

import com.luka.carplay.bus.CarplayBus;
import com.luka.carplay.cluster.ClusterLayerController;
import com.luka.carplay.cluster.MostClusterMap;
import com.luka.carplay.framework.Log;

import de.audi.atip.base.IFrameworkAccess;
import de.audi.atip.hmi.view.IDisplayManager;
import de.audi.atip.start.ILastmodeStorage;
import de.audi.tghu.fwhmi.IDisplayManagerKombiControl;

public final class AltScreenModule implements Module, CarplayBus.Listener {

    private static final String TAG = "AltScreen";

    public static final int TERMINAL_CLUSTER  = 1;    /* LVDS2 */
    /* The three CarPlay cluster contexts; composition is defined in DisplayManagerMIB2High. */
    public static final int CTX_CLUSTER               = 80;   /* nav active + CarPlay map: {98 maneuver, 101/102 backing, 99 map} */
    public static final int CTX_CLUSTER_MAP           = 81;   /* no nav + CarPlay map: {99 map} only (no backing box, no maneuver) */
    public static final int CTX_CLUSTER_STOCK_MAP_NAV = 82;   /* nav active + stock map: {98 maneuver, 101/102 backing, 33 stock map} */
    public static final int CTX_STOCK_CLUSTER         = 74;
    private static final int CTX_BOUNCE       = 72;   /* kombi map — never ours; forces a real ctx change */
    private static final int BOUNCE_SLEEP_MS  = 180;  /* preContextSwitchHook settle (proven driver) */
    private static final long CONTEXT_RECONCILE_MS = 250L;
    /* MOST encoder rate for CarPlay's map where stock asks for its full rate (10).  Stock's own
     * value until the encoder's CPU time and the picture have been checked on a Top-Kombi car. */
    private static final int CLUSTER_FPS      = MostClusterMap.STOCK_FULL_RATE;
    /* Car-test knob for that rate: one decimal integer 1..30 (the phone sends at most 30) in this
     * file, e.g. `echo 20 > /mnt/persist/carplay/cluster_fps`.  Read whenever CarPlay's map is
     * composed, so a new value applies from the next CarPlay connection without a reboot; delete
     * the file to go back to CLUSTER_FPS.  Anything else in it means CLUSTER_FPS. */
    private static final String MOST_FPS_FILE = "/mnt/persist/carplay/cluster_fps";
    private static final int MOST_FPS_MAX = 30;
    private static volatile String mostFpsPath = MOST_FPS_FILE;   /* tests redirect it */
    private static final long MOST_PASS_TIMEOUT_MS = 1000L;       /* HMI thread busy: post again */
    private static final int DISPLAYABLE_CARPLAY_MAP = 99;
    private static final int KOMBI_TYPE_G24   = 4;
    private static final int SYSCONST_KOMBI_VARIANT = 541;
    private static final int KOMBI_KDK_VIA_DISPLAYABLES = 2; /* A5/B9 FPK: direct LVDS2, stock never calls setUpdateRate */
    public static final int VIEWAREA_FULLSCREEN = 0;
    public static final int VIEWAREA_SMALLSCREEN = 1;
    private static final int VIEWAREA_SPORTSCREEN = 1;
    private static final int VIEWAREA_CLASSICSCREEN = 2;
    private static final int VIEWAREA_ANIMATION_MS = 250;

    /** Lightweight notification for consumers whose cluster presentation differs by view area. */
    public interface ViewAreaModeListener {
        void onViewAreaModeChanged(int mode);
    }

    /** Route-info toggle seam driven by the raw MFW left-roller press listener. */
    public interface InfoModeListener {
        void onInfoModeToggle();
    }

    private static final Object LOCK = new Object();
    private IDisplayManager dm;                  /* current DisplayManager (guarded by LOCK); stable across sessions */
    private Thread worker;                        /* the ONE persistent switch worker (guarded by LOCK) */
    private static volatile Thread contextWriterThread;

    /* true while the cluster is on OUR context (set AFTER the physical switch completes). */
    private static volatile boolean clusterActive = false;
    private static volatile boolean platformSupported = true;
    /* Cluster over MOST (sysConst(541) != 2), re-read while CarPlay is connected: early in boot a
     * MOST car can still report 2, the Virtual Cockpit value.  On FPK/LVDS2 nothing here may call
     * DisplayManager.setUpdateRate(): it wakes the unused videoencoderservice (CASIMostEncoder),
     * which loops isoTX2/Venc1 open/close ~20x/s and triggers the Qualcomm videoCore
     * VCD_HWTimeoutHandler deadlock when altscreen_render opens Vdec2. */
    private static volatile boolean mostCluster;
    private static volatile IFrameworkAccess platformFw;
    /* Last terminal-1 context requested by stock code (not by our worker). */
    private static volatile int stockClusterCtx = -1;
    /* MOST worker state, guarded by LOCK.  rendererSerial counts "renderer became ready" edges: a
     * new one means a new window 99, and the encoder must be switched to it again. */
    private static int rendererSerial;
    private static int composedSerial;
    private static boolean mostReapply;      /* stock's request must be re-issued before anything else */
    private static int mostPasses;
    private static boolean mostPassFailed;
    private static boolean smartphoneNavHeld;
    private boolean enabled;

    /** DisplayManagerMIB2High: a stock (non-worker) terminal-1 context request, applied or blocked. */
    public static void noteStockClusterContext(int ctx) {
        if (ctx >= 0 && ctx < CTX_CLUSTER) stockClusterCtx = ctx;
    }

    /** The last terminal-1 context stock asked for, or -1. */
    public static int lastStockClusterContext() { return stockClusterCtx; }

    /** The cluster shows a map streamed over MOST (Top-Kombi), as last read from the coding. */
    public static boolean isMostCluster() { return mostCluster; }

    /** CarPlay composes terminal 1 itself and stock switches must not reach it.  Never on MOST. */
    public static boolean ownsClusterContext() { return !mostCluster && isConnected(); }

    /** MOST: "navigation runs on the smartphone" makes stock put the cluster on compass, which
     *  takes the MAP view away from CarPlay's own map and guidance. */
    public static boolean holdsSmartphoneNavigation() {
        return mostCluster && platformSupported && (connected || videoAvailable)
            && (com.luka.carplay.connectivity.CarPlaySettingsUi.isAltScreenEnabled() || navActive);
    }

    private static void publishSmartphoneNavigationHold() {
        boolean hold = holdsSmartphoneNavigation();
        synchronized (LOCK) {
            if (smartphoneNavHeld == hold) return;
            smartphoneNavHeld = hold;
        }
        AltScreenNavStatusGate.refreshSmartphoneNavigation();
    }

    /** Re-read the cluster type; true when it changed.  A failed read keeps the last answer. */
    private static boolean refreshPlatform() {
        IFrameworkAccess fw = platformFw;
        if (fw == null) return false;
        int variant;
        try { variant = fw.getSysConst(SYSCONST_KOMBI_VARIANT); }
        catch (Throwable t) { return false; }
        boolean most = variant != KOMBI_KDK_VIA_DISPLAYABLES;
        synchronized (LOCK) {
            if (mostCluster == most) return false;
            mostCluster = most;
            MostClusterMap.release();
            mostReapply = most;      /* undo whatever the Virtual Cockpit path left on terminal 1 */
            currentCtx = -1;
            clusterActive = false;
            LOCK.notifyAll();
        }
        Log.w(TAG, "cluster type: sysConst(541)=" + variant + " -> " + (most ? "MOST" : "Virtual Cockpit"));
        return true;
    }

    /** MOST encoder rate for CarPlay's map: the trial file's value, else CLUSTER_FPS.
     *  WARN-level, because the production log threshold is WARN and a trial must be visible. */
    static int mostClusterFps() {
        String path = mostFpsPath;
        java.io.File file = new java.io.File(path);
        if (!file.isFile()) return CLUSTER_FPS;
        java.io.FileInputStream in = null;
        String text = null;
        try {
            in = new java.io.FileInputStream(file);
            byte[] buf = new byte[16];
            int n = in.read(buf);
            text = n > 0 ? new String(buf, 0, n, "US-ASCII").trim() : "";
            int fps = Integer.parseInt(text);
            if (fps >= 1 && fps <= MOST_FPS_MAX) {
                Log.w(TAG, "MOST cluster rate " + fps + " fps from " + path);
                return fps;
            }
        } catch (Throwable t) {
            /* unreadable or not a number: fall through to the default */
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) { } }
        }
        Log.w(TAG, "ignoring " + path + " (\"" + text + "\", want 1.." + MOST_FPS_MAX
            + "); MOST cluster rate " + CLUSTER_FPS + " fps");
        return CLUSTER_FPS;
    }

    /**
     * Consume the instrument-cluster MapScale step generated by the steering-wheel
     * roller.  This is deliberately NOT TerminalMode.updateRotary(): that callback
     * belongs to the centre-console MMI encoder and must continue controlling the
     * main CarPlay screen.
     *
     * MapScale.steps is a signed BAP byte. The hook converts its sign into the
     * UUID-addressed CarPlay changeMapZoomLevel command, so the cluster scene is
     * targeted directly and the main CarPlay UI does not move.
     * Consume from the ownership-intent edge, before the asynchronous DisplayManager
     * switch completes.  Waiting for clusterActive leaves a SETUP/bounce window in
     * which the request reaches the hidden Audi map and can restart its map-ready
     * lifecycle.  Once CarPlay intends to own terminal 1 we always consume the event,
     * even if the bus is momentarily reconnecting.
     */
    public static boolean consumeSteeringWheelScale(int steps) {
        if (!isClusterMapActive()) return false;

        if (steps != 0) {
            if (steps > 127) steps = 127;
            else if (steps < -127) steps = -127;
            byte[] payload = new byte[]{ (byte) steps };
            boolean ok = CarplayBus.getInstance().sendBinary(CarplayBus.CMD_ALT_ZOOM, payload);
            Log.i(TAG, "MFL roller -> altScreen zoom step=" + steps + " queued=" + ok);
        }
        return true;
    }

    /** True while CarPlay's map stream (plane 99, ctx 80/81) is intended for the cluster.  On MOST
     *  the stock map is on screen until CarPlay's is composed, so the roller stays with stock. */
    public static boolean isClusterMapActive() {
        if (mostCluster) return MostClusterMap.isComposed();
        return platformSupported
            && com.luka.carplay.connectivity.CarPlaySettingsUi.isAltScreenEnabled()
            && (connected || videoAvailable);
    }

    /* true from start() (BEFORE any switch) until stop() whenever CarPlay owns a cluster context
     * (ctx 80/81 when Maps on Cluster is On, or ctx 82 when Maps on Cluster is Off and RGI is active).
     * The switchToTargetContext View-pin reads THIS, not clusterActive: pinning on the
     * applied state leaves a ~180ms window during the first switch where a View press could steal
     * terminal 1 to the stock map (worker then thinks it still owns ctx → stuck).  Intent-based pin
     * closes that window from t0. */
    public static boolean isConnected() {
        /* MOST has no ctx 82 (the encoder shows one displayable, so no maneuver over the stock
         * map): with Maps on Cluster off, stock keeps terminal 1 even during guidance. */
        return platformSupported
            && (connected || videoAvailable)
            && (com.luka.carplay.connectivity.CarPlaySettingsUi.isAltScreenEnabled()
                || (navActive && !mostCluster));
    }

    /** DisplayManagerMIB2High uses this to distinguish our serialized 72/80/81/74
     * writes from stock screen-controller requests while CarPlay owns terminal 1. */
    public static boolean isClusterContextWriterThread() {
        return Thread.currentThread() == contextWriterThread;
    }

    static boolean isPlatformSupported(FrameworkRef fw) {
        try { return fw != null && fw.framework() != null
            && fw.framework().getKombiType() != KOMBI_TYPE_G24; }
        catch (Throwable t) { return true; }  /* only an explicit G24 value disables the feature */
    }

    /* desiredCtx = target published by start()/stop(); currentCtx = what the worker last applied.
     * Both guarded by LOCK; the single worker switches whenever they differ, converging to desiredCtx. */
    private static int desiredCtx = CTX_STOCK_CLUSTER;
    private static int currentCtx = -1;
    /* desiredCtx is a pure function of these two (guarded by LOCK):
     *   !connected           -> 74 (stock)
     *   connected, no nav    -> 81 (map only)
     *   connected, nav       -> 80 (map + backing + maneuver) */
    private static volatile boolean connected = false;
    /* The renderer's VIDEO_ON event is the data-plane truth.  TMDev can briefly
     * publish INVALID during a dio bounce even though the re-established 111
     * stream is already decoding; without this fallback the module remains on
     * stock ctx 74 while displayable 99 renders invisibly. */
    private static volatile boolean videoAvailable = false;
    /* A ready surface belongs to a specific lifecycle request. Guarded by LOCK. */
    private static boolean rendererReady;
    private static int rendererEpoch;
    private static volatile boolean navActive = false;
    /* "Hidden" far-route option: our overlay is closed on purpose while the turn is far. Keep the
     * hook's RGI state on, so the Maps cluster URL follows the Map Cards setting instead of
     * flipping to the cards-visible one for the gap. */
    private static volatile boolean farHold = false;
    private static boolean navHidePending;
    private static volatile boolean acceptVideoFallback = false;
    private static int lifecycleGeneration;
    private static final long VIDEO_FALLBACK_GRACE_MS = 1500L;
    /* Desired Audi View-button state. The C hook also caches this before the
     * RTSP altScreen session exists and applies it on the first decoded IDR. */
    private static int desiredViewAreaMode = VIEWAREA_FULLSCREEN;
    /* Stock MIB2High's actual visual skin, not DSICarKombi's display-preset
     * semantic.  DisplayManagerEvo treats LastmodeStorage skin 1 as Sport and
     * all normal skin-0 operation as Classic.  Unknown falls back to Sport
     * geometry until the stock store becomes available. */
    private static int clusterStyle = AltscreenControlServer.STYLE_UNKNOWN;
    private static volatile ILastmodeStorage layoutStorage;
    private static volatile ViewAreaModeListener viewAreaModeListener;
    private static volatile InfoModeListener infoModeListener;

    public static boolean isSmallScreenViewArea() {
        synchronized (LOCK) { return desiredViewAreaMode == VIEWAREA_SMALLSCREEN; }
    }

    /** "classic" / "sport" / "unknown" - what the geometry decision actually saw. */
    public static String styleLabel() {
        int st;
        synchronized (LOCK) { st = clusterStyle; }
        if (st == AltscreenControlServer.STYLE_CLASSIC) return "classic";
        if (st == AltscreenControlServer.STYLE_SPORT) return "sport";
        return "unknown";
    }

    public static void setViewAreaModeListener(ViewAreaModeListener listener) {
        viewAreaModeListener = listener;
    }

    public static void clearViewAreaModeListener(ViewAreaModeListener listener) {
        if (viewAreaModeListener == listener) viewAreaModeListener = null;
    }

    public static void setInfoModeListener(InfoModeListener listener) {
        infoModeListener = listener;
    }

    public static void clearInfoModeListener(InfoModeListener listener) {
        if (infoModeListener == listener) infoModeListener = null;
    }

    /** Raw DSI key 40 (left steering-wheel roller), never the centre-console DDS.
     *  SteeringWheelInputModule already gates this callback to the confirmed
     *  VC map tab. Route-info is meaningful only with an active RGI snapshot. */
    public static void onSteeringWheelOkPressed() {
        if (!isConnected() || !isRouteInfoActive()) {
            return;
        }
        InfoModeListener listener = infoModeListener;
        if (listener == null) {
            return;
        }
        listener.onInfoModeToggle();
    }

    private static boolean sendViewAreaMode(String reason) {
        int mode;
        synchronized (LOCK) { mode = effectiveViewAreaModeLocked(); }
        byte[] payload = new byte[3];
        payload[0] = (byte) mode;
        payload[1] = (byte) (VIEWAREA_ANIMATION_MS & 0xff);
        payload[2] = (byte) ((VIEWAREA_ANIMATION_MS >>> 8) & 0xff);
        boolean ok = CarplayBus.getInstance().sendBinary(CarplayBus.CMD_ALT_ZONE, payload);
        Log.i(TAG, "viewArea send mode=" + viewAreaName(mode)
            + " reason=" + reason + " queued=" + ok);
        return ok;
    }

    /** Called by the stock NAV_VIEW_SIZE_CHOICE model: value 0=fullscreen, value 1=smallscreen. */
    public static void setViewAreaMode(int mode) {
        mode = (mode == VIEWAREA_SMALLSCREEN) ? VIEWAREA_SMALLSCREEN : VIEWAREA_FULLSCREEN;
        /* Renderer starts before RTSP 111 and needs the mode independently of
         * the hook so its loader uses the correct physical safe area. */
        AltscreenControlServer.setViewAreaMode(mode);
        synchronized (LOCK) {
            if (desiredViewAreaMode == mode) return;
            desiredViewAreaMode = mode;
        }
        sendViewAreaMode("NAV_VIEW_SIZE_CHOICE");
        /* KDK geometry/visibility follow incoming VC Fct54/Fct44. The requested
         * phone View mode must not move or reveal the KDK plane early. */
        ViewAreaModeListener listener = viewAreaModeListener;
        if (listener != null) {
            try { listener.onViewAreaModeChanged(mode); }
            catch (Throwable t) { Log.w(TAG, "viewArea listener failed: " + t); }
        }
    }

    /** Refresh from the same stock value DisplayManagerEvo uses to choose its
     * Classic/Sport KDK assets.  Called on module start and by the existing
     * 250-ms connected-context reconcile worker, so a live skin switch is
     * reflected without another DSI activator or classpath override. */
    private static void refreshClusterStyleFromStock(String reason) {
        ILastmodeStorage storage = layoutStorage;
        if (storage == null) return;
        int skin;
        try { skin = storage.getSkin(); }
        catch (Throwable t) {
            return;
        }
        int style;
        if (skin == 1) style = AltscreenControlServer.STYLE_SPORT;
        else if (skin == 0) style = AltscreenControlServer.STYLE_CLASSIC;
        else {
            Log.w(TAG, "unknown stock VC skin=" + skin + "; preserving geometry");
            return;
        }
        boolean resend;
        synchronized (LOCK) {
            resend = clusterStyle != style &&
                desiredViewAreaMode == VIEWAREA_SMALLSCREEN;
            if (clusterStyle == style) return;
            clusterStyle = style;
        }
        AltscreenControlServer.setClusterStyle(style, skin);
        Log.i(TAG, "VC style="
            + (style == AltscreenControlServer.STYLE_CLASSIC ? "classic" : "sport")
            + " stockSkin=" + skin + " reason=" + reason
            + " resendCompact=" + resend);
        if (resend) sendViewAreaMode("VC_SKIN_CHANGE");
    }

    /* Caller holds LOCK. */
    private static int effectiveViewAreaModeLocked() {
        if (desiredViewAreaMode != VIEWAREA_SMALLSCREEN)
            return VIEWAREA_FULLSCREEN;
        return clusterStyle == AltscreenControlServer.STYLE_CLASSIC
            ? VIEWAREA_CLASSICSCREEN : VIEWAREA_SPORTSCREEN;
    }

    private static String viewAreaName(int mode) {
        if (mode == VIEWAREA_SPORTSCREEN) return "sportscreen";
        if (mode == VIEWAREA_CLASSICSCREEN) return "classicscreen";
        return "fullscreen";
    }

    public void onFrame(int type, int flags, byte[] payload, int len) {
        if (type == CarplayBus.EVT_HELLO) {
            com.luka.carplay.connectivity.CarPlaySettingsUi.sendAltConfigToHook();
            sendViewAreaMode("hook-hello");
            synchronized (LOCK) { sendRgiStateLocked(); }
        } else if (type == CarplayBus.CMD_ALT_ZONE_ACK && payload != null && len >= 5) {
            int mode = payload[0] & 0xff;
            int status = (payload[1] & 0xff)
                       | ((payload[2] & 0xff) << 8)
                       | ((payload[3] & 0xff) << 16)
                       | ((payload[4] & 0xff) << 24);
            Log.i(TAG, "viewArea ack mode=" + viewAreaName(mode)
                + " status=" + status + ApStatus.suffix(status));
        }
    }

    private static int mapOverlaySeq;

    /** Recompute desiredCtx from connected/navActive and wake the worker. Caller must NOT hold LOCK. */
    private static void republish() {
        boolean ownClusterMap;
        boolean rgi;
        boolean rgiQueued;
        int overlaySeq;
        refreshPlatform();
        synchronized (LOCK) {
            boolean sessionActive = connected || videoAvailable;
            ownClusterMap = com.luka.carplay.connectivity.CarPlaySettingsUi.isAltScreenEnabled()
                && sessionActive;
            if (!sessionActive) {
                desiredCtx = CTX_STOCK_CLUSTER;
            } else if (mostCluster) {
                /* MOST: 81 stands for "CarPlay's picture in the stock MAP view", 74 for stock's own.
                 * Only the first displayable reaches the cluster, so 80/82 cannot be shown; the
                 * phone's own turn card is in the map. */
                desiredCtx = ownClusterMap ? CTX_CLUSTER_MAP : CTX_STOCK_CLUSTER;
            } else if (ownClusterMap) {
                desiredCtx = navActive ? CTX_CLUSTER : CTX_CLUSTER_MAP;
            } else {
                desiredCtx = navActive ? CTX_CLUSTER_STOCK_MAP_NAV : CTX_STOCK_CLUSTER;
            }
            rgi = ownClusterMap && rgiReplacesPhoneCardsLocked();
            rgiQueued = sendRgiStateLocked();
            overlaySeq = ++mapOverlaySeq;
            LOCK.notifyAll();
        }
        AltScreenNavStatusGate.setMapOverlayBlocked(ownClusterMap && !mostCluster, overlaySeq);
        publishSmartphoneNavigationHold();
        Log.i(TAG, "rgi send active=" + rgi + " reason=republish queued=" + rgiQueued);
    }

    /** Mirror the confirmed RGI presentation to the hook, which selects the Maps cluster URL
     *  from it: Maps' own turn card + ETA while our BAP/KDK presentation is idle, no Maps
     *  overlays once it is live.  Caller holds LOCK so two publishers cannot deliver edges
     *  out of order; CarplayBus.send only enqueues (no socket I/O, no callbacks under its
     *  lock), so holding LOCK across it is safe.  The hook de-duplicates repeats.  Re-sent
     *  at module-start and on the hook's hello, like the view-area mode, because a
     *  respawned hook starts at "off" and a session may end without stop(). */
    private static boolean sendRgiStateLocked() {
        boolean rgi = com.luka.carplay.connectivity.CarPlaySettingsUi.isAltScreenEnabled()
            && com.luka.carplay.connectivity.CarPlaySettingsUi.isRgiEnabled()
            && rgiReplacesPhoneCardsLocked();
        return CarplayBus.getInstance().sendBinary(CarplayBus.CMD_ALT_RGI,
            new byte[] { (byte) (rgi ? 1 : 0) });
    }

    /** Our maneuver plane is on the cluster, so the phone may drop its own turn card and ETA.
     *  Never on MOST: the view shows plane 99 alone, and the phone's card is the only one. */
    private static boolean rgiReplacesPhoneCardsLocked() {
        return !mostCluster && (connected || videoAvailable) && (navActive || farHold);
    }

    /** Called under LOCK before publishing a new plane-99 target. No socket IO. */
    private static void beginRendererSessionLocked() {
        rendererEpoch = (rendererEpoch % 0xFFFFFF) + 1;
        rendererReady = false;
        videoAvailable = false;
        AltscreenControlServer.requestRendererState(rendererEpoch);
    }

    /** Validate and publish together: stop() cannot fall between the epoch check
     * and the readiness write. Token zero is an unrequested/legacy snapshot. */
    static void applyRendererState(int epoch, boolean ready, boolean video) {
        synchronized (LOCK) {
            if (!connected || epoch == 0 || epoch != rendererEpoch) return;
            if (ready && !rendererReady) rendererSerial++;
            rendererReady = ready;
            videoAvailable = platformSupported && video;
            LOCK.notifyAll();
        }
        republish();
    }

    /** Current control peer disappeared/replaced. Its reader is serialized with
     * replacement in AltCtl; keep the epoch so the new peer can answer it. */
    static void invalidateRendererState() {
        synchronized (LOCK) {
            rendererReady = false;
            videoAvailable = false;
            LOCK.notifyAll();
        }
        republish();
    }

    private static int navHideGeneration;
    private static final long NAV_HIDE_TIMEOUT_MS = 1500L;

    /** Navigation owns the context; VC alone controls KDK opacity. On route end,
     * retain the composition until VC withdraws visibility, with a bounded fallback
     * so a missing FctID 44 callback never wedges ctx 80/82 or CMD_ALT_RGI=1. */
    public static void setNavActive(boolean active) {
        final int hideGen;
        boolean scheduleFallback = false;
        synchronized (LOCK) {
            /* A MOST cluster never reports a KDK hide. */
            navHidePending = !mostCluster && !active && navActive && ClusterLayerController.isKdkVisible();
            navActive = active || navHidePending;
            hideGen = ++navHideGeneration;
            scheduleFallback = navHidePending;
        }
        republish();
        if (scheduleFallback) {
            Thread fallback = new Thread(new Runnable() {
                public void run() {
                    try { Thread.sleep(NAV_HIDE_TIMEOUT_MS); }
                    catch (InterruptedException e) { return; }
                    boolean release = false;
                    synchronized (LOCK) {
                        if (navHidePending && navHideGeneration == hideGen) {
                            navHidePending = false;
                            navActive = false;
                            release = true;
                        }
                    }
                    if (release) {
                        Log.w(TAG, "navHidePending timed out (" + NAV_HIDE_TIMEOUT_MS + "ms) -> releasing nav context");
                        republish();
                    }
                }
            }, "carplay-nav-hide-fallback");
            fallback.setDaemon(true);
            try { fallback.start(); } catch (Throwable ignored) { }
        }
    }

    /** "Hidden" far-route option: set before the overlay closes and cleared after it has reopened
     *  (or the route ended), so the hook never sees a gap in the RGI state. */
    public static void setFarHold(boolean hold) {
        synchronized (LOCK) {
            if (farHold == hold) return;
            farHold = hold;
        }
        republish();
    }

    /** Called after the layer controller has applied the received Fct44 visibility.
     * A View fade-out must not release context while the route remains active. */
    public static void onVcKdkVisibility(boolean visible) {
        boolean release = false;
        synchronized (LOCK) {
            if (!visible && navHidePending) {
                navHidePending = false;
                navActive = false;
                release = true;
            }
        }
        if (release) republish();
    }

    public static boolean isNavActive() { return navActive; }

    /** Route info (status text, roller toggle) is live: guidance is active, or the Hidden option
     *  holds the overlay closed on purpose. */
    public static boolean isRouteInfoActive() { return navActive || farHold; }

    /** Re-evaluate cluster ownership after a settings change. */
    public static void onSettingsChanged() {
        republish();
        com.luka.carplay.cluster.ClusterLayerController.reapply();
    }

    public String name() { return "altscreen"; }

    public boolean start(FrameworkRef fw) {
        if (fw == null || !fw.isReady() || fw.framework() == null) return false;
        if (!isPlatformSupported(fw)) {
            platformSupported = false;
            enabled = false;
            Log.w(TAG, "disabled: G24 cluster has no ctx 80/81 altScreen composition");
            return true;
        }
        platformSupported = true;
        platformFw = fw.framework();
        refreshPlatform();
        enabled = true;

        IDisplayManager d = null;
        try {
            if (fw.framework().getHMIService() != null) {
                d = fw.framework().getHMIService().getDisplayManager();
            }
        } catch (Throwable t) {
        }
        if (d == null) return false;                 /* DM not up yet → retry */
        try {
            if (fw.framework().getLastmodeHandler() != null)
                layoutStorage = fw.framework().getLastmodeHandler().getLastmodeStorage();
        } catch (Throwable t) {
        }
        refreshClusterStyleFromStock("module-start");
        if (d instanceof IDisplayManagerKombiControl) {
            com.luka.carplay.cluster.ClusterLayerController.bind(
                (IDisplayManagerKombiControl)d, TERMINAL_CLUSTER);
        }
        CarplayBus bus = CarplayBus.getInstance();
        bus.on(CarplayBus.EVT_HELLO, this);
        bus.on(CarplayBus.CMD_ALT_ZONE_ACK, this);
        sendViewAreaMode("module-start");

        boolean startOwnClusterMap;
        int startOverlaySeq;
        /* Publish the new session target before a new worker can observe currentCtx=-1. */
        synchronized (LOCK) {
            /* A replaced DisplayManager invalidates the cached currentCtx — reset so the worker
             * re-applies the desired ctx to the new one.  (In practice the same object each session.) */
            if (dm != d) { dm = d; currentCtx = -1; }
            connected = true;
            beginRendererSessionLocked();
            navActive = false;
            farHold = false;
            navHidePending = false;
            clusterActive = false;
            acceptVideoFallback = true;
            lifecycleGeneration++;
            startOwnClusterMap = com.luka.carplay.connectivity.CarPlaySettingsUi.isAltScreenEnabled();
            desiredCtx = startOwnClusterMap ? CTX_CLUSTER_MAP : CTX_STOCK_CLUSTER;
            sendRgiStateLocked();   /* navActive is false here: reset the hook's URL state */
            startOverlaySeq = ++mapOverlaySeq;
        }
        synchronized (LOCK) {
            /* Create the single persistent worker once; recreate only if it never started or died.
             * Assign the field ONLY after start() succeeds so a throw leaves worker==null for retry. */
            if (worker == null || !worker.isAlive()) {
                Thread w = new Thread(new Runnable() { public void run() { switchLoop(); } }, "carplay-cluster-switch");
                w.setDaemon(true);
                w.start();
                worker = w;
            }
            LOCK.notifyAll();
        }
        AltScreenNavStatusGate.setMapOverlayBlocked(startOwnClusterMap && !mostCluster, startOverlaySeq);
        publishSmartphoneNavigationHold();
        Log.i(TAG, "ready (DisplayManager acquired, ctx 81 pending renderer frame, most="
            + mostCluster + ")");
        return true;
    }

    public void stop() {
        if (!enabled) return;
        enabled = false;
        /* Disconnect: publish stock (74); the single persistent worker restores it.  We deliberately
         * do NOT kill the worker or null dm — the worker being the sole always-live DM writer is what
         * makes stale-worker races impossible (no per-session worker to outlive its session). */
        final int generation;
        synchronized (LOCK) {
            connected = false;
            videoAvailable = false;
            rendererReady = false; /* a reconnect must wait for freshly posted content */
            navActive = false;
            farHold = false;
            navHidePending = false;
            clusterActive = false;
            acceptVideoFallback = false;
            generation = ++lifecycleGeneration;
        }
        republish();
        /* Bridge only short TMDev/dio bounces. A real disconnect must not leave a stale control
         * socket pinning plane 99 forever. A re-activate increments the generation and cancels this. */
        Thread grace = new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(VIDEO_FALLBACK_GRACE_MS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                boolean changed = false;
                synchronized (LOCK) {
                    if (generation == lifecycleGeneration && !connected) {
                        acceptVideoFallback = false;
                        if (videoAvailable) { videoAvailable = false; changed = true; }
                    }
                }
                if (changed) {
                    Log.i(TAG, "video fallback grace expired -> stock context");
                    republish();
                }
            }
        }, "carplay-video-grace");
        grace.setDaemon(true);
        grace.start();
        CarplayBus.getInstance().off(CarplayBus.EVT_HELLO);
        CarplayBus.getInstance().off(CarplayBus.CMD_ALT_ZONE_ACK);
    }

    /* ============================================================
     * Switch worker — the single serialized DM writer.
     * ============================================================ */

    private static boolean needsPlane99Renderer(int ctx) {
        return ctx == CTX_CLUSTER || ctx == CTX_CLUSTER_MAP;
    }

    private static boolean isCarPlayClusterCtx(int ctx) {
        return ctx == CTX_CLUSTER || ctx == CTX_CLUSTER_MAP || ctx == CTX_CLUSTER_STOCK_MAP_NAV;
    }

    private void switchLoop() {
        contextWriterThread = Thread.currentThread();
        while (true) {
            refreshClusterStyleFromStock("context-reconcile");
            if (refreshPlatform()) republish();
            int target; IDisplayManager d; boolean reconcileOnly = false;
            boolean most;
            synchronized (LOCK) {
                /* Readiness gates only physical takeover of plane 99 (ctx 80/81). Ownership,
                 * input pinning and the stock NAVSD bypass remain active from session start.
                 * ctx 82 uses stock map 33 + maneuver 98 and does not depend on plane 99.
                 * A stop must still restore stock if the renderer never came up. */
                while (dm == null || (!mostCluster && needsPlane99Renderer(desiredCtx) && !rendererReady)) {
                    try { LOCK.wait(); } catch (InterruptedException e) { /* persistent worker */ }
                }
                most = mostCluster;
                if (!most && desiredCtx == currentCtx) {
                    try {
                        if (isCarPlayClusterCtx(desiredCtx))
                            LOCK.wait(CONTEXT_RECONCILE_MS);
                        else
                            LOCK.wait();
                    } catch (InterruptedException e) { /* persistent worker */ }
                    if (dm == null || desiredCtx != currentCtx) continue;
                    if (!isCarPlayClusterCtx(desiredCtx)) continue;
                    reconcileOnly = true;
                }
                target = desiredCtx; d = dm;
            }
            if (most) {
                mostStep(d);
                continue;
            }
            if (reconcileOnly) {
                int actual;
                try { actual = d.getCurrentContextID(TERMINAL_CLUSTER); }
                catch (Throwable t) {
                    Log.w(TAG, "context reconcile read failed: " + t);
                    continue;
                }
                if (actual != target) {
                    boolean retry = false;
                    synchronized (LOCK) {
                        if (dm == d && desiredCtx == target && currentCtx == target) {
                            currentCtx = -1;
                            clusterActive = false;
                            retry = true;
                            LOCK.notifyAll();
                        }
                    }
                    if (retry)
                        Log.w(TAG, "physical context drift actual=" + actual
                            + " desired=" + target + " -> reconcile");
                }
                continue;
            }
            applySwitch(target, d);
        }
    }

    /* ---- MOST cluster: compose or withdraw CarPlay's picture in the stock MAP view ---- */

    /** One convergence step.  Every DisplayManager call runs on the HMI event thread, like stock's
     *  own terminal-1 switches; this worker only decides, posts and waits. */
    private void mostStep(IDisplayManager d) {
        final boolean compose;
        final int serial;
        boolean settle;
        synchronized (LOCK) {
            boolean want = desiredCtx == CTX_CLUSTER_MAP && rendererReady;
            boolean composed = MostClusterMap.isComposed();
            serial = rendererSerial;
            if (!mostReapply && want == composed && (!want || serial == composedSerial)) {
                currentCtx = composed ? CTX_CLUSTER_MAP : CTX_STOCK_CLUSTER;
                clusterActive = composed;
                try {
                    if (connected || videoAvailable) LOCK.wait(CONTEXT_RECONCILE_MS);
                    else LOCK.wait();
                } catch (InterruptedException e) { /* persistent worker */ }
                return;
            }
            /* A new window 99 is picked up only by a real context change: withdraw first. */
            compose = !composed && !mostReapply;
            settle = want && !compose;
        }
        int rate = compose ? mostClusterFps() : CLUSTER_FPS;
        if (!runMostPass(d, compose, serial, rate)) pause(MOST_PASS_TIMEOUT_MS);
        else if (settle) pause(BOUNCE_SLEEP_MS);
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { /* persistent worker */ }
    }

    /** Post one pass and wait for it.  False when it failed or could not be posted; a pass still
     *  queued after the timeout is harmless, it re-checks the state it finds. */
    private boolean runMostPass(final IDisplayManager d, final boolean compose, final int serial, final int rate) {
        if (!(d instanceof MostClusterMap.Owner)) {
            Log.w(TAG, "MOST: display manager has no substitution seam");
            return false;
        }
        final MostClusterMap.Owner owner = (MostClusterMap.Owner) d;
        int before;
        synchronized (LOCK) { before = mostPasses; mostPassFailed = false; }
        try {
            owner.runOnHmiThread(new Runnable() {
                public void run() { mostPass(d, owner, compose, serial, rate); }
            });
        } catch (Throwable t) {
            Log.w(TAG, "MOST: HMI post failed: " + t);
            return false;
        }
        synchronized (LOCK) {
            long deadline = System.currentTimeMillis() + MOST_PASS_TIMEOUT_MS;
            while (mostPasses == before) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0L || left > MOST_PASS_TIMEOUT_MS) break;   /* also a clock step */
                try { LOCK.wait(left); } catch (InterruptedException e) { /* persistent worker */ }
            }
            return !mostPassFailed;
        }
    }

    /** HMI event thread. */
    private void mostPass(IDisplayManager d, MostClusterMap.Owner owner, boolean compose, int serial, int rate) {
        boolean failed = false;
        try {
            synchronized (LOCK) {
                if (dm != d || !mostCluster) return;
                if (compose && (mostReapply || desiredCtx != CTX_CLUSTER_MAP || !rendererReady
                        || serial != rendererSerial || MostClusterMap.isComposed())) return;
            }
            if (compose) {
                /* The stock DisplayManager caches opacity 100 for every displayable from boot and
                 * drops an equal write: 0 first makes the 100 reach the display service. */
                d.setOpacity(DISPLAYABLE_CARPLAY_MAP, TERMINAL_CLUSTER, 0);
                d.setOpacity(DISPLAYABLE_CARPLAY_MAP, TERMINAL_CLUSTER, 100);
                MostClusterMap.compose(rate);
            } else {
                MostClusterMap.release();
            }
            owner.reapplyCluster();
            synchronized (LOCK) {
                if (compose) composedSerial = serial;
                else mostReapply = false;
            }
            Log.w(TAG, compose ? "MOST: CarPlay map composed in the stock MAP view (rate " + rate + ")"
                               : "MOST: stock map restored");
        } catch (Throwable t) {
            failed = true;
            MostClusterMap.release();
            synchronized (LOCK) { mostReapply = true; }
            Log.w(TAG, "MOST: " + (compose ? "compose" : "restore") + " failed: " + t);
        } finally {
            synchronized (LOCK) {
                mostPassFailed = failed;
                mostPasses++;
                LOCK.notifyAll();
            }
        }
    }

    /** Perform ONE context switch (bounce + settle + select).  Only this thread ever writes the DM,
     *  so there is no cross-worker race; the loop re-runs if desiredCtx changed during the settle.
     *  Lifecycle/readiness may change during target IPC. Recheck after the write before publishing
     *  an active composition; a superseded write leaves currentCtx unknown for worker recovery.
     *  The physical transient is repaired on the next loop without holding LOCK across DSI IPC. */
    private void applySwitch(int ctx, IDisplayManager d) {
        try {
            if (ctx != CTX_STOCK_CLUSTER) {
                int from;
                synchronized (LOCK) { from = currentCtx; }
                boolean needPlane99 = needsPlane99Renderer(ctx);
                /* Bounce ONLY when changing map producer —
                 * Between our plane-99 contexts (80<->81) the encoder is already running on the cluster and
                 * both share plane 99 — a direct switchContext just recomposes the extra planes (98/101/
                 * 102), no re-point needed.  Likewise between stock 74 and 82 both share stock map 33. */
                boolean encoderRunning = needPlane99
                    ? (from == CTX_CLUSTER || from == CTX_CLUSTER_MAP)
                    : (from == CTX_STOCK_CLUSTER || from == CTX_CLUSTER_STOCK_MAP_NAV);
                if (!encoderRunning) {
                    int bounce = (ctx != CTX_BOUNCE) ? CTX_BOUNCE : CTX_STOCK_CLUSTER;
                    d.switchContext(bounce, TERMINAL_CLUSTER, null);
                    try { Thread.sleep(BOUNCE_SLEEP_MS); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    /* Coalesce: if the desired target or the DM changed during the settle, abandon THIS
                     * switch (cluster is on the bounce ctx) and let the loop apply the latest desired. */
                    synchronized (LOCK) {
                        if (dm != d || desiredCtx != ctx || (needPlane99 && !rendererReady)) {
                            currentCtx = -1;
                            clusterActive = false;
                            Log.i(TAG, "switch(" + ctx + ") superseded during bounce → " + desiredCtx);
                            return;
                        }
                    }
                }
                d.switchContext(ctx, TERMINAL_CLUSTER, null);
                boolean stillValid;
                synchronized (LOCK) {
                    stillValid = (dm == d && desiredCtx == ctx && (!needPlane99 || rendererReady));
                    currentCtx = stillValid ? ctx : -1;
                    clusterActive = stillValid;
                    if (!stillValid)
                        Log.i(TAG, "switch(" + ctx + ") superseded at write → " + desiredCtx);
                }
                if (stillValid) {
                    com.luka.carplay.cluster.ClusterLayerController.reapply();
                }
            } else {
                d.switchContext(CTX_STOCK_CLUSTER, TERMINAL_CLUSTER, null);
                synchronized (LOCK) {
                    if (dm == d) currentCtx = (desiredCtx == ctx) ? ctx : -1;
                    clusterActive = false;
                }
                com.luka.carplay.cluster.ClusterLayerController.reapply();
            }
            Log.i(TAG, "cluster -> ctx " + ctx + " (active=" + clusterActive + ")");
        } catch (Throwable t) {
            Log.w(TAG, "switch(" + ctx + ") failed: " + t);
            synchronized (LOCK) {
                currentCtx = -1;
                clusterActive = false;
            }
            /* Throttle the retry: the bounce write and the stock path have no settle sleep, so a
             * persistently-throwing switchContext would otherwise hot-spin (busy loop + log flood). */
            try { Thread.sleep(BOUNCE_SLEEP_MS); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
    }
}
