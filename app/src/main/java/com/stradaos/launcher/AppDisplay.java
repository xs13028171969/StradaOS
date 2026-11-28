package com.stradaos.launcher;

import android.content.Context;
import android.os.Build;
import android.view.Surface;

import java.util.Set;

/**
 * Fachada de las pantallas virtuales. Las clases de API 19 ({@link AppDisplay19}) solo se cargan
 * en Android 4.4 o superior, para no romper Android 4.1–4.3.
 */
final class AppDisplay {
    static final int WAITING = 0, NO_ROOT = 1, LAUNCHING = 2, RUNNING = 3, FAILED = 4;

    interface Listener {
        void onState(int phase, String message);
    }

    interface Session {
        void setListener(Listener l);
        void attachSurface(Surface s, int viewW, int viewH, int dpi);
        void detachSurface(Surface old);
        void onViewResized(int viewW, int viewH, int dpi);
        void launch();
        void changeComponent(String component);
        void tap(int x, int y);
        void swipe(int x1, int y1, int x2, int y2, int durationMs);
        void back();
        int vdWidth();
        int vdHeight();
    }

    static Session session(Context c, String key, String component) {
        if (Build.VERSION.SDK_INT < 19) return null;
        return wrap(AppDisplay19.session(c, key, component));
    }

    static void release(String key) {
        if (Build.VERSION.SDK_INT < 19) return;
        AppDisplay19.release(key);
    }

    static void retainOnly(Set<String> keys) {
        if (Build.VERSION.SDK_INT < 19) return;
        AppDisplay19.retainOnly(keys);
    }

    private static Session wrap(final AppDisplay19.Session s) {
        return new Session() {
            public void setListener(final Listener l) {
                s.setListener(l == null ? null : new AppDisplay19.Listener() {
                    public void onState(int phase, String message) { l.onState(phase, message); }
                });
            }
            public void attachSurface(Surface surf, int viewW, int viewH, int dpi) { s.attachSurface(surf, viewW, viewH, dpi); }
            public void detachSurface(Surface old) { s.detachSurface(old); }
            public void onViewResized(int viewW, int viewH, int dpi) { s.onViewResized(viewW, viewH, dpi); }
            public void launch() { s.launch(); }
            public void changeComponent(String component) { s.changeComponent(component); }
            public void tap(int x, int y) { s.tap(x, y); }
            public void swipe(int x1, int y1, int x2, int y2, int durationMs) { s.swipe(x1, y1, x2, y2, durationMs); }
            public void back() { s.back(); }
            public int vdWidth() { return s.vdWidth(); }
            public int vdHeight() { return s.vdHeight(); }
        };
    }
}
