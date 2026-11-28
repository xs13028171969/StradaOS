package com.stradaos.launcher;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Pantallas virtuales para abrir otras apps dentro de una tarjeta (API 19+).
 *
 * El lanzamiento en esa pantalla ({@code am start --display}) y el reenvío táctil
 * ({@code input -d}) necesitan root. La sesión vive a nivel de proceso: si se reconstruye
 * el inicio, se vuelve a colgar la superficie sin matar la app.
 *
 * Esta clase solo debe cargarse con {@code SDK_INT >= 19}.
 */
final class AppDisplay19 {
    static final int WAITING = 0, NO_ROOT = 1, LAUNCHING = 2, RUNNING = 3, FAILED = 4;

    private static final int FLAG_PUBLIC = 1;
    private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    private static final long RESIZE_DEBOUNCE_MS = 350;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Executor BG = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
        new LinkedBlockingQueue<Runnable>(), new ThreadPoolExecutor.DiscardOldestPolicy());
    private static final Map<String, Session> SESSIONS = new HashMap<String, Session>();

    interface Listener {
        void onState(int phase, String message);
    }

    static Session session(Context c, String key, String component) {
        synchronized (SESSIONS) {
            Session s = SESSIONS.get(key);
            if (s != null) {
                s.changeComponent(component);
                return s;
            }
            s = new Session(c.getApplicationContext(), key, component);
            SESSIONS.put(key, s);
            return s;
        }
    }

    static void release(String key) {
        Session s;
        synchronized (SESSIONS) { s = SESSIONS.remove(key); }
        if (s != null) s.release();
    }

    static void retainOnly(Set<String> keys) {
        HashSet<String> drop = new HashSet<String>();
        synchronized (SESSIONS) {
            Iterator<String> it = SESSIONS.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (!keys.contains(k)) drop.add(k);
            }
        }
        Iterator<String> d = drop.iterator();
        while (d.hasNext()) release(d.next());
    }

    static final class Session {
        final String key;
        private final Context app;
        private String component;
        private VirtualDisplay display;
        private Surface surface;
        private int specW, specH, specDpi;
        private int pendingW, pendingH, pendingDpi;
        private boolean released;
        private Listener listener;
        private int phase = WAITING;
        private String message = "";

        Session(Context app, String key, String component) {
            this.app = app;
            this.key = key;
            this.component = component == null ? "" : component;
        }

        void setListener(Listener l) {
            listener = l;
            if (l != null) l.onState(phase, message);
        }

        int displayId() {
            try {
                if (display != null && display.getDisplay() != null) return display.getDisplay().getDisplayId();
            } catch (Throwable ignored) { }
            return -1;
        }

        int vdWidth() { return specW; }
        int vdHeight() { return specH; }

        void changeComponent(String next) {
            if (next == null) next = "";
            if (next.equals(component)) return;
            component = next;
            if (display != null && component.length() > 0) launch();
        }

        void attachSurface(Surface s, int viewW, int viewH, int dpi) {
            if (released || s == null) return;
            surface = s;
            int[] spec = sizing(viewW, viewH, dpi);
            if (display == null) {
                create(s, spec[0], spec[1], spec[2]);
            } else {
                try { display.setSurface(s); } catch (Throwable e) { Guard.log("VD setSurface: " + e); }
                if (needsResize(spec[0], spec[1], spec[2])) applyResize(spec[0], spec[1], spec[2]);
            }
        }

        void detachSurface(Surface old) {
            if (surface == old) {
                try { if (display != null) display.setSurface(null); } catch (Throwable e) { Guard.log("VD detach: " + e); }
                surface = null;
            }
        }

        void onViewResized(int viewW, int viewH, int dpi) {
            if (released || display == null) return;
            int[] spec = sizing(viewW, viewH, dpi);
            if (!needsResize(spec[0], spec[1], spec[2])) return;
            pendingW = spec[0];
            pendingH = spec[1];
            pendingDpi = spec[2];
            MAIN.removeCallbacks(resizeRun);
            MAIN.postDelayed(resizeRun, RESIZE_DEBOUNCE_MS);
        }

        private final Runnable resizeRun = new Runnable() {
            public void run() { applyResize(pendingW, pendingH, pendingDpi); }
        };

        private void applyResize(int w, int h, int dpi) {
            if (display == null || w <= 0 || h <= 0) return;
            try { display.resize(w, h, dpi); } catch (Throwable e) { Guard.log("VD resize: " + e); }
            specW = w;
            specH = h;
            specDpi = dpi;
        }

        private boolean needsResize(int w, int h, int dpi) {
            return Math.abs(w - specW) > 8 || Math.abs(h - specH) > 8 || Math.abs(dpi - specDpi) > 8;
        }

        private void create(Surface s, int w, int h, int dpi) {
            VirtualDisplay vd = tryCreate(s, w, h, dpi, true);
            if (vd == null) {
                maybeGrantAndRetry(s, w, h, dpi);
                return;
            }
            onCreated(vd, w, h, dpi);
        }

        private VirtualDisplay tryCreate(Surface s, int w, int h, int dpi, boolean ownContent) {
            try {
                DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
                if (dm == null) return null;
                int flags = FLAG_PUBLIC;
                if (ownContent && Build.VERSION.SDK_INT >= 20) flags |= FLAG_OWN_CONTENT_ONLY;
                return dm.createVirtualDisplay("stradaos-" + key, w, h, dpi, s, flags);
            } catch (Throwable e) {
                Guard.log("createVirtualDisplay: " + e);
                return null;
            }
        }

        private void maybeGrantAndRetry(final Surface s, final int w, final int h, final int dpi) {
            BG.execute(new Runnable() {
                public void run() {
                    String pkg = app.getPackageName();
                    RootShell.get().run("appops set " + pkg + " PROJECT_MEDIA allow", 8000);
                    MAIN.post(new Runnable() {
                        public void run() {
                            if (released) return;
                            VirtualDisplay vd = tryCreate(s, w, h, dpi, true);
                            if (vd == null) vd = tryCreate(s, w, h, dpi, false);
                            if (vd == null) {
                                setState(FAILED, I18n.t("El sistema no permitió crear la pantalla virtual"));
                                return;
                            }
                            onCreated(vd, w, h, dpi);
                        }
                    });
                }
            });
        }

        private void onCreated(VirtualDisplay vd, int w, int h, int dpi) {
            display = vd;
            specW = w;
            specH = h;
            specDpi = dpi;
            if (component.length() > 0) launch();
            else setState(WAITING, "");
        }

        void launch() {
            if (released) return;
            final int id = displayId();
            if (id < 0) return;
            if (component.length() == 0 || !RootShell.validComponent(component)) {
                setState(FAILED, I18n.t("Elige una app"));
                return;
            }
            if (!RootShell.suBinaryExists() && !RootShell.get().knownRoot()) {
                setState(NO_ROOT, I18n.t("Se necesitan permisos de root para mostrar otras apps dentro de una tarjeta. En esta pantalla no hay root o se denegó el permiso."));
                return;
            }
            setState(LAUNCHING, I18n.t("Abriendo…"));
            final String target = component;
            BG.execute(new Runnable() {
                public void run() {
                    RootShell sh = RootShell.get();
                    if (!sh.knownRoot() && !sh.requestRoot()) {
                        MAIN.post(new Runnable() {
                            public void run() {
                                if (released || !target.equals(component)) return;
                                setState(NO_ROOT, I18n.t("Se necesitan permisos de root para mostrar otras apps dentro de una tarjeta. En esta pantalla no hay root o se denegó el permiso."));
                            }
                        });
                        return;
                    }
                    String q = RootShell.quote(target);
                    String[] cmds = new String[] {
                        "am start -n " + q + " --display " + id + " -f 0x18000000",
                        "am start-activity -n " + q + " --display " + id + " -f 0x18000000",
                        "am start -n " + q + " --display " + id,
                    };
                    RootShell.Result last = new RootShell.Result(-1, "");
                    boolean ok = false;
                    for (int i = 0; i < cmds.length; i++) {
                        last = sh.run(cmds[i], 10000);
                        if (last.ok() && !looksFailed(last.out)) { ok = true; break; }
                    }
                    final boolean launched = ok;
                    final String err = last.out;
                    MAIN.post(new Runnable() {
                        public void run() {
                            if (released || displayId() != id || !target.equals(component)) return;
                            if (launched) setState(RUNNING, "");
                            else {
                                String tip = err;
                                if (tip == null || tip.length() == 0) tip = I18n.t("No se pudo abrir la app en la tarjeta");
                                else {
                                    int nl = tip.lastIndexOf('\n');
                                    if (nl >= 0 && nl < tip.length() - 1) tip = tip.substring(nl + 1);
                                    if (tip.length() > 180) tip = tip.substring(0, 180);
                                }
                                if (Build.VERSION.SDK_INT < 26) {
                                    tip = I18n.t("Esta versión de Android no permite abrir la app dentro de la tarjeta (hace falta Android 8 o superior, con root).") + " " + tip;
                                }
                                setState(FAILED, tip);
                            }
                        }
                    });
                }
            });
        }

        void tap(int x, int y) {
            send("input -d " + displayId() + " tap " + clamp(x) + " " + clamp(y));
        }

        void swipe(int x1, int y1, int x2, int y2, int durationMs) {
            if (durationMs < 1) durationMs = 1;
            if (durationMs > 8000) durationMs = 8000;
            send("input -d " + displayId() + " swipe " + clamp(x1) + " " + clamp(y1) + " " + clamp(x2) + " " + clamp(y2) + " " + durationMs);
        }

        void back() {
            send("input -d " + displayId() + " keyevent 4");
        }

        private void send(final String cmd) {
            if (released || phase != RUNNING || displayId() < 0) return;
            BG.execute(new Runnable() {
                public void run() { RootShell.get().run(cmd, 4000); }
            });
        }

        void release() {
            released = true;
            MAIN.removeCallbacks(resizeRun);
            try { if (display != null) display.release(); } catch (Throwable e) { Guard.log("VD release: " + e); }
            display = null;
            surface = null;
            listener = null;
        }

        private void setState(int p, String msg) {
            phase = p;
            message = msg == null ? "" : msg;
            Listener l = listener;
            if (l != null) l.onState(phase, message);
        }

        private static boolean looksFailed(String out) {
            if (out == null) return false;
            String l = out.toLowerCase();
            return l.indexOf("error") >= 0 || l.indexOf("exception") >= 0
                || l.indexOf("unknown option") >= 0 || l.indexOf("securityexception") >= 0;
        }

        private static int clamp(int v) { return v < 0 ? 0 : v; }
    }

    /** Tamaño de la pantalla virtual: al menos 240×180 px y densidad para que quepan ~280 dp de ancho. */
    static int[] sizing(int viewW, int viewH, int screenDpi) {
        int w = viewW < 240 ? 240 : viewW;
        int h = viewH < 180 ? 180 : viewH;
        int dpi = screenDpi < 120 ? 120 : screenDpi;
        if (w * 160 / dpi < 280) {
            int d = w * 160 / 280;
            if (d < 120) d = 120;
            dpi = d;
        }
        return new int[]{ w, h, dpi };
    }
}
