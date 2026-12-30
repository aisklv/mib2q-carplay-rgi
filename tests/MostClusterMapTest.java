package com.luka.carplay.core;

import com.luka.carplay.cluster.MostClusterMap;
import com.luka.carplay.framework.Log;
import de.audi.atip.base.IFrameworkAccess;
import de.audi.atip.hmi.view.IDisplayListener;
import de.audi.atip.hmi.view.IDisplayManager;
import de.audi.tghu.fwhmi.DisplayManagerMIB2High;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/** MOST cluster: stock keeps terminal 1 and only the picture of its map context changes.
 *  Shipping worker + shipping DisplayManagerMIB2High; the display service is a recorder. */
public final class MostClusterMapTest {
    private static volatile int variant = 1;
    private static volatile Thread hmiThread;
    private static final List<Integer> contexts = new ArrayList<Integer>();   /* sent to the display service */
    private static final List<Integer> rates = new ArrayList<Integer>();
    private static final List<Integer> opacity99 = new ArrayList<Integer>();
    private static final List<Integer> told = new ArrayList<Integer>();       /* stock's listener */

    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why + " contexts=" + contexts + " rates=" + rates + " told=" + told);
    }
    private static Field field(Class<?> c, String name) throws Exception {
        for (; c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException e) { }
        }
        throw new NoSuchFieldException(name);
    }
    private static Field module(String name) throws Exception { return field(AltScreenModule.class, name); }

    private static Object plain(Class<?> type) {
        if (type == Integer.TYPE) return Integer.valueOf(0);
        if (type == Boolean.TYPE) return Boolean.FALSE;
        if (type == Long.TYPE) return Long.valueOf(0L);
        return null;
    }
    private static Object proxy(Class<?> type, final InvocationHandler handler) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) throws Throwable {
                if (m.getName().equals("hashCode")) return Integer.valueOf(System.identityHashCode(p));
                if (m.getName().equals("equals")) return Boolean.valueOf(p == a[0]);
                Object result = handler == null ? null : handler.invoke(p, m, a);
                if (result != null) return result;
                Class<?> r = m.getReturnType();
                return r.isInterface() ? proxy(r, null) : plain(r);
            }
        });
    }

    private static int size() { synchronized (contexts) { return contexts.size(); } }
    private static int last() { synchronized (contexts) { return contexts.isEmpty() ? -1 : contexts.get(contexts.size() - 1).intValue(); } }
    private static void await(int ctx, String why) throws Exception {
        for (int i = 0; i < 400 && last() != ctx; i++) Thread.sleep(10);
        check(last() == ctx, why + ": want " + ctx);
    }
    private static void quiet(int before, String why) throws Exception {
        Thread.sleep(500);
        check(size() == before, why);
    }
    private static void awaitComposed(boolean composed) throws Exception {
        for (int i = 0; i < 400 && MostClusterMap.isComposed() != composed; i++) Thread.sleep(10);
        check(MostClusterMap.isComposed() == composed, "composed != " + composed);
        Thread.sleep(50);   /* the reapply that follows on the HMI thread */
    }
    private static void session(AltScreenModule m, boolean on) throws Exception {
        Object lock = module("LOCK").get(null);
        synchronized (lock) {
            module("connected").setBoolean(null, on);
            module("videoAvailable").setBoolean(null, false);
            module("rendererReady").setBoolean(null, false);
            module("rendererEpoch").setInt(null, 7);
        }
        republish();
    }
    private static void republish() throws Exception {
        Method r = AltScreenModule.class.getDeclaredMethod("republish");
        r.setAccessible(true); r.invoke(null);
    }

    /** The display service confirms a switch from its own thread; stock waits for it. */
    private static void acknowledge(final DisplayManagerMIB2High dm, final int ctx) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    synchronized (dm) {
                        ((boolean[]) field(DisplayManagerMIB2High.class, "lastRequestAnswered").get(dm))[1] = true;
                        ((int[]) field(DisplayManagerMIB2High.class, "confirmedActiveContext").get(null))[1] = ctx;
                        dm.notifyAll();
                    }
                } catch (Exception e) { throw new RuntimeException(e); }
            }
        }, "display-service").start();
    }

    public static void main(String[] args) throws Exception {
        final ExecutorService hmi = Executors.newSingleThreadExecutor(new ThreadFactory() {
            public Thread newThread(Runnable r) { hmiThread = new Thread(r, "hmi"); hmiThread.setDaemon(true); return hmiThread; }
        });
        final InvocationHandler dispatcher = new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                if (m.getName().equals("postEvent") && a[0] instanceof de.audi.atip.hmi.event.RunnableEvent)
                    hmi.execute(((de.audi.atip.hmi.event.RunnableEvent) a[0]).getRunnable());
                return null;
            }
        };
        final Object service = proxy(de.audi.atip.hmi.HMIService.class, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                return m.getName().equals("getEventDispatcher") ? proxy(m.getReturnType(), dispatcher) : null;
            }
        });
        Constructor<?> silent = Class.forName("com.luka.carplay.rgd.BAPBridge$SilentLogChannel").getDeclaredConstructor();
        silent.setAccessible(true);
        final Object log = silent.newInstance();
        IFrameworkAccess fw = (IFrameworkAccess) proxy(IFrameworkAccess.class, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                if (m.getName().equals("getSysConst")) return Integer.valueOf(((Integer) a[0]).intValue() == 541 ? variant : 0);
                if (m.getName().equals("getLogChannel")) return log;
                if (m.getName().equals("getHMIService")) return service;
                return null;
            }
        });
        Log.setLevel(-1);
        final DisplayManagerMIB2High dm = new DisplayManagerMIB2High(fw);
        Field dsi = field(DisplayManagerMIB2High.class, "dsiDispMgmt");
        dsi.set(dm, proxy(dsi.getType(), new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                if (m.getName().equals("switchContext")) {
                    synchronized (contexts) { contexts.add((Integer) a[0]); }
                    acknowledge(dm, ((Integer) a[0]).intValue());
                }
                else if (m.getName().equals("setUpdateRate")) rates.add((Integer) a[1]);
                else if (m.getName().equals("setOpacity") && ((Integer) a[0]).intValue() == 99) opacity99.add((Integer) a[2]);
                return null;
            }
        }));
        field(DisplayManagerMIB2High.class, "initialized").setBoolean(dm, true);
        IDisplayListener stock = new IDisplayListener() {
            public void activeContext(int ctx, int terminal) { told.add(Integer.valueOf(ctx)); }
        };
        IDisplayListener[] listeners = (IDisplayListener[]) field(DisplayManagerMIB2High.class, "displayListeners").get(dm);

        final AltScreenModule m = new AltScreenModule();
        module("dm").set(m, (IDisplayManager) dm);
        module("platformFw").set(null, fw);
        File knob = File.createTempFile("cluster_fps", ".txt");
        knob.deleteOnExit();
        FileOutputStream out = new FileOutputStream(knob);
        out.write(" 20\n".getBytes("US-ASCII")); out.close();
        module("mostFpsPath").set(null, "/nonexistent/cluster_fps");

        /* Before CarPlay: untouched stock. */
        dm.switchContext(72, 1, stock);
        dm.setUpdateRate(1, 10);
        check(last() == 72 && rates.get(0).intValue() == 10, "stock request changed without CarPlay");

        Thread worker = new Thread(new Runnable() {
            public void run() {
                try { Method l = AltScreenModule.class.getDeclaredMethod("switchLoop"); l.setAccessible(true); l.invoke(m); }
                catch (Exception e) { throw new RuntimeException(e); }
            }
        }, "most-worker");
        worker.setDaemon(true);
        worker.start();

        /* Connected, renderer not ready: the stock map stays and stock keeps the terminal. */
        session(m, true);
        check(AltScreenModule.isMostCluster() && AltScreenModule.isConnected(), "MOST session not recognised");
        check(!AltScreenModule.ownsClusterContext(), "CarPlay must not own terminal 1 on MOST");
        check(AltScreenModule.holdsSmartphoneNavigation(), "smartphone-navigation state not held");
        int n = size();
        quiet(n, "context written before the renderer was ready");
        check(!AltScreenModule.consumeSteeringWheelScale(1), "roller taken while the stock map is shown");

        /* Ready: 72 becomes 81, stock's listener still hears 72. */
        AltScreenModule.applyRendererState(7, true, false);
        await(81, "map not substituted");
        awaitComposed(true);
        check(opacity99.toString().equals("[0, 100]"), "plane 99 opacity " + opacity99);
        listeners[1].activeContext(81, 1);
        for (int i = 0; i < told.size(); i++)
            check(told.get(i).intValue() == 72, "stock heard a CarPlay context");
        check(told.size() >= 3, "stock's listener was not told");
        check(AltScreenModule.consumeSteeringWheelScale(0), "roller must zoom CarPlay's map");

        /* Every other stock view stays stock's, with stock's listener. */
        dm.switchContext(73, 1, stock);
        check(last() == 73, "arrows view was replaced");
        check(listeners[1] == stock, "listener wrapped without a substitution");
        dm.switchContext(75, 1, stock);
        check(last() == 75, "blank context was replaced");
        dm.setUpdateRate(1, 1);
        check(rates.get(rates.size() - 1).intValue() == 1, "reduced rate was replaced");
        dm.setUpdateRate(1, 10);
        dm.switchContext(76, 1, stock);
        check(last() == 81, "alternative map not substituted");
        dm.switchContext(dm.getCurrentContextID(1), 1, stock);
        check(AltScreenModule.lastStockClusterContext() == 76, "re-issued context 81 recorded as stock's");
        dm.switchContext(72, 1, stock);

        /* Guidance changes nothing on terminal 1. */
        n = size();
        AltScreenModule.setNavActive(true);
        quiet(n, "guidance switched the cluster context");
        AltScreenModule.setNavActive(false);
        check(!AltScreenModule.isNavActive(), "MOST waits for a KDK hide that never comes");

        /* A new window 99 needs a real context change, even when both edges are missed. */
        Object lock = module("LOCK").get(null);
        n = size();
        synchronized (lock) {
            module("mostFpsPath").set(null, knob.getPath());
            module("rendererReady").setBoolean(null, false);
            AltScreenModule.applyRendererState(7, true, true);
        }
        for (int i = 0; i < 400 && size() < n + 2; i++) Thread.sleep(10);
        awaitComposed(true);
        check(size() == n + 2 && contexts.get(n).intValue() == 72 && last() == 81, "encoder not re-pointed at the new window");
        check(rates.get(rates.size() - 1).intValue() == 20, "cluster_fps ignored");

        /* Renderer lost: stock map back; ready again while the driver is on the arrows view. */
        AltScreenModule.applyRendererState(7, false, false);
        await(72, "stock map not restored without a renderer");
        check(rates.get(rates.size() - 1).intValue() == 10, "stock rate not restored");
        dm.switchContext(73, 1, stock);
        n = size();
        AltScreenModule.applyRendererState(7, true, true);
        awaitComposed(true);
        quiet(n, "arrows view disturbed");
        dm.switchContext(72, 1, stock);
        check(last() == 81, "map view not CarPlay's after the arrows view");

        /* Disconnect. */
        session(m, false);
        await(72, "disconnect did not restore stock");
        awaitComposed(false);
        check(!AltScreenModule.holdsSmartphoneNavigation(), "smartphone-navigation state still held");

        /* Early boot: the coding still reads as a Virtual Cockpit when the phone connects. */
        variant = 2;
        session(m, true);
        check(AltScreenModule.ownsClusterContext(), "Virtual Cockpit path expected");
        AltScreenModule.applyRendererState(7, true, true);
        await(81, "Virtual Cockpit takeover");
        Thread.sleep(100);
        n = size();
        dm.switchContext(73, 1, stock);
        check(size() == n, "Virtual Cockpit must block stock switches");
        variant = 1;
        await(73, "stock's request not re-issued after the type changed");
        check(!AltScreenModule.ownsClusterContext(), "ownership kept after the type changed");
        awaitComposed(true);
        dm.switchContext(72, 1, stock);
        check(last() == 81, "map not substituted after the type changed");
        System.out.println("MostClusterMapTest: PASS");
    }
}
