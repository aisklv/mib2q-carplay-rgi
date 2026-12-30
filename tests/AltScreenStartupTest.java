package com.luka.carplay.core;

import com.luka.carplay.framework.Log;
import de.audi.atip.hmi.view.IDisplayManager;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Exercise the shipping context worker with a cold/unavailable renderer. */
public final class AltScreenStartupTest {
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }
    private static Field field(String name) throws Exception {
        Field f = AltScreenModule.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    /* This test isolates the context worker. Transport/lifecycle validation is
     * exercised with the real module in AltscreenControlTransportTest. */
    private static void setRendererReady(boolean ready) throws Exception {
        Object lock = field("LOCK").get(null);
        synchronized (lock) {
            field("rendererReady").setBoolean(null, ready);
            lock.notifyAll();
        }
    }
    private static final class Display implements InvocationHandler {
        final LinkedBlockingQueue<Integer> writes = new LinkedBlockingQueue<Integer>();
        final CountDownLatch bounce = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean holdBounce;
        volatile int current = 74;
        volatile int rate = 30;
        volatile int rateCalls = 0;
        volatile boolean stockMovesDuringRelease;

        public Object invoke(Object proxy, Method method, Object[] args) throws Exception {
            String name = method.getName();
            if ("switchContext".equals(name)) {
                current = ((Integer)args[0]).intValue();
                writes.add(Integer.valueOf(current));
                if (current == 72 && holdBounce) {
                    bounce.countDown();
                    check(release.await(3, TimeUnit.SECONDS), "bounce release timeout");
                }
            } else if ("setUpdateRate".equals(name)) {
                rate = ((Integer)args[1]).intValue();
                rateCalls++;
                if (rate == 0 && stockMovesDuringRelease) {
                    /* the HMI thread asks for another context and rate while the release is writing */
                    stockMovesDuringRelease = false;
                    AltScreenModule.noteStockClusterContext(75);
                    AltScreenModule.noteStockClusterRate(1);
                }
            } else if ("getCurrentContextID".equals(name)) {
                return Integer.valueOf(current);
            }
            return null;
        }
        IDisplayManager manager() {
            return (IDisplayManager)Proxy.newProxyInstance(
                IDisplayManager.class.getClassLoader(), new Class[]{IDisplayManager.class}, this);
        }
        void expect(int context) throws Exception {
            Integer next = writes.poll(3, TimeUnit.SECONDS);
            check(next != null && next.intValue() == context,
                "expected context " + context + ", got " + next);
        }
        void expectQuiet() throws Exception {
            check(writes.poll(400, TimeUnit.MILLISECONDS) == null,
                "physical context changed before a renderer frame was ready");
        }
    }
    private static void publishStop(AltScreenModule module) throws Exception {
        field("enabled").setBoolean(module, true);
        module.stop();
        check(!field("rendererReady").getBoolean(null), "stop retained the previous session's readiness");
    }
    public static void main(String[] args) throws Exception {
        Log.setLevel(-1);
        final AltScreenModule module = new AltScreenModule();
        Display display = new Display();
        String scenario = args[0];
        boolean fpkNoRate = "fpk-no-rate".equals(scenario);
        boolean most = scenario.startsWith("most-");
        field("useMostEncoderRate").setBoolean(null, !fpkNoRate);
        if (!most) {
            /* Scenarios below predate the MOST release target: pin the recorded stock state to
             * the old fixed release (74 at 30 fps) so they keep testing the worker alone. */
            field("stockClusterCtx").setInt(null, 74);
            field("stockClusterRate").setInt(null, 30);
        }
        int takeoverRate = 10;
        if ("most-fps-file".equals(scenario) || "most-fps-bad".equals(scenario)) {
            java.io.File knob = java.io.File.createTempFile("cluster_fps", ".txt");
            knob.deleteOnExit();
            java.io.FileOutputStream out = new java.io.FileOutputStream(knob);
            out.write(("most-fps-file".equals(scenario) ? " 20\n" : "45\n").getBytes("US-ASCII"));
            out.close();
            field("mostFpsPath").set(null, knob.getPath());
            if ("most-fps-file".equals(scenario)) takeoverRate = 20;   /* "45" is above 30: default 10 */
        } else {
            field("mostFpsPath").set(null, "/nonexistent/carplay/cluster_fps");
        }
        if ("most-recorded".equals(scenario)) {
            AltScreenModule.noteStockClusterContext(75);
            AltScreenModule.noteStockClusterRate(1);
            AltScreenModule.noteStockClusterContext(81);   /* our own ids are never a stock target */
            AltScreenModule.noteStockClusterRate(99);      /* out of range: ignored */
        }
        display.holdBounce = "bounce-loss".equals(scenario);
        field("dm").set(module, display.manager());
        field("connected").setBoolean(null, true);
        field("desiredCtx").setInt(null, 81);
        if ("warm".equals(scenario) || fpkNoRate || display.holdBounce || most)
            setRendererReady(true);
        final CountDownLatch started = new CountDownLatch(1);
        Thread worker = new Thread(new Runnable() {
            public void run() {
                try {
                    Method m = AltScreenModule.class.getDeclaredMethod("switchLoop");
                    m.setAccessible(true);
                    started.countDown();
                    m.invoke(module);
                } catch (Exception e) { throw new AssertionError(e); }
            }
        });
        worker.setDaemon(true);
        worker.start();
        check(started.await(3, TimeUnit.SECONDS), "worker start timeout");
        check(AltScreenModule.isConnected(), "ownership intent must precede readiness");
        check(AltScreenModule.consumeSteeringWheelScale(0), "roller pin lost during startup");

        if (most) {
            display.expect(72);
            display.expect(81);
            /* the worker sets the rate right AFTER the context write: wait for that call */
            for (int i = 0; i < 300 && display.rateCalls == 0; i++) Thread.sleep(10);
            check(display.rate == takeoverRate,
                "MOST takeover rate " + display.rate + ", expected " + takeoverRate);
            check(AltScreenModule.ownsMostClusterRate(), "CarPlay must hold the MOST encoder rate");
            AltScreenModule.setNavActive(true);
            display.expectQuiet();   /* guidance keeps 81: 80 would show plane 98 alone on MOST */
            check(field("desiredCtx").getInt(null) == 81, "MOST guidance selected " + field("desiredCtx").getInt(null));
            java.lang.reflect.Method cards =
                AltScreenModule.class.getDeclaredMethod("rgiReplacesPhoneCardsLocked", new Class[0]);
            cards.setAccessible(true);
            check(!((Boolean) cards.invoke(null, new Object[0])).booleanValue(),
                "MOST guidance must keep the phone's turn card");
            field("useMostEncoderRate").setBoolean(null, false);
            check(((Boolean) cards.invoke(null, new Object[0])).booleanValue(),
                "FPK guidance must hide the phone's turn card");
            field("useMostEncoderRate").setBoolean(null, true);
            AltScreenModule.setNavActive(false);
            boolean race = "most-release-race".equals(scenario);
            display.stockMovesDuringRelease = race;
            if ("most-recorded".equals(scenario))
                AltScreenModule.noteStockClusterRate(0);   /* stock turned the map off meanwhile */
            publishStop(module);
            boolean recorded = "most-recorded".equals(scenario);
            display.expect(recorded ? 75 : 72);
            if (race) display.expect(75);
            display.expectQuiet();
            check(display.rate == (recorded ? 0 : race ? 1 : 10),
                "MOST release restored rate " + display.rate);
            check(!AltScreenModule.ownsMostClusterRate(), "MOST rate still held after release");
        } else if ("stop".equals(scenario)) {
            display.expectQuiet();
            publishStop(module);
            display.expect(74);
            display.expectQuiet();
            check(display.rate == 30, "stock frame rate was not restored");
        } else {
            if ("cold".equals(scenario)) {
                display.expectQuiet();
                check(!field("videoAvailable").getBoolean(null), "unexpected video");
                setRendererReady(true);
            } else if (display.holdBounce) {
                check(display.bounce.await(3, TimeUnit.SECONDS), "bounce did not start");
                display.expect(72);
                setRendererReady(false);
                display.holdBounce = false;
                display.release.countDown();
                display.expectQuiet();
                setRendererReady(true);
            }
            display.expect(72);
            display.expect(81);
            check(!field("videoAvailable").getBoolean(null), "PRISM required decoded video");
            display.expectQuiet();
            publishStop(module);
            display.expect(74);
            display.expectQuiet();
            if (fpkNoRate) {
                check(!AltScreenModule.isConnected() && display.rateCalls == 0,
                    "FPK direct-LVDS must never call setUpdateRate, got " + display.rateCalls);
            } else {
                check(!AltScreenModule.isConnected() && display.rate == 30 && display.rateCalls > 0,
                    "release failed");
            }
        }
        System.out.println("AltScreenStartupTest: " + scenario + " PASS");
    }
}
