package com.stradaos.launcher;

import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Tarjeta-ventana sobre el inicio: barra de título (mover), esquina para agrandar,
 * y un TextureView que muestra la app en una pantalla virtual.
 */
final class AppWinCard extends FrameLayout implements AppDisplay.Listener {
    interface Host {
        void onChanged(AppWins.Rec rec);
        void onClose(AppWins.Rec rec);
        void onChangeApp(AppWins.Rec rec);
        void onOpenFull(AppWins.Rec rec);
    }

    private static final float TITLE = 36;
    private static final float HANDLE = 28;

    private final Main main;
    private final AppWins.Rec rec;
    private final float s;
    private final float canvasW, canvasH;
    private final Host host;
    private final TextView titleTv;
    private final TextView statusTv;
    private final TextView retryTv;
    private final TextView fullTv;
    private final LinearLayout overlay;
    private TextureView tex;
    private Surface surface;
    private AppDisplay.Session session;
    private int phase = AppDisplay.WAITING;
    private int downX, downY, downW, downH, startPx, startPy;
    private boolean moving, resizing;
    private float startTx, startTy;
    private long downAt;
    private boolean forwarded;

    AppWinCard(final Main main, final AppWins.Rec rec, float s, float canvasW, float canvasH, Host host) {
        super(main);
        this.main = main;
        this.rec = rec;
        this.s = s;
        this.canvasW = canvasW;
        this.canvasH = canvasH;
        this.host = host;
        setBackground(round(Main.CARD, 16));
        if (Build.VERSION.SDK_INT >= 21) {
            try { setElevation(10 * s); } catch (Throwable ignored) { }
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) (rec.w * s), (int) (rec.h * s));
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.leftMargin = (int) (rec.x * s);
        lp.topMargin = (int) (rec.y * s);
        setLayoutParams(lp);

        LinearLayout bar = new LinearLayout(main);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xEE000000 | (Main.BTN & 0x00FFFFFF));
        bar.setPadding((int) (8 * s), 0, (int) (6 * s), 0);

        titleTv = new TextView(main);
        titleTv.setTextColor(Main.TEXT);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13 * s * Main.FONT);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleTv.setIncludeFontPadding(false);
        titleTv.setText(label());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(titleTv, tlp);

        bar.addView(barBtn("arrow_back", new OnClickListener() { public void onClick(View v) { goBack(); } }));
        bar.addView(barBtn("autorenew", new OnClickListener() { public void onClick(View v) { host.onChangeApp(rec); } }));
        TextView close = new TextView(main);
        close.setText("✕");
        close.setTextColor(Main.TEXT);
        close.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16 * s);
        close.setGravity(Gravity.CENTER);
        close.setPadding((int) (8 * s), 0, (int) (8 * s), 0);
        close.setOnClickListener(new OnClickListener() { public void onClick(View v) { host.onClose(rec); } });
        bar.addView(close, new LinearLayout.LayoutParams((int) (32 * s), (int) (TITLE * s)));

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (TITLE * s));
        blp.gravity = Gravity.TOP;
        addView(bar, blp);

        bar.setOnTouchListener(new OnTouchListener() {
            public boolean onTouch(View v, MotionEvent ev) {
                return drag(ev, false);
            }
        });

        FrameLayout body = new FrameLayout(main);
        FrameLayout.LayoutParams bodyLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        bodyLp.topMargin = (int) (TITLE * s);
        addView(body, bodyLp);

        if (Build.VERSION.SDK_INT >= 19) {
            tex = new TextureView(main);
            body.addView(tex, new FrameLayout.LayoutParams(-1, -1));
            tex.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { bind(st, w, h); }
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                    if (session != null) session.onViewResized(w, h, dpi());
                }
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    if (session != null && surface != null) session.detachSurface(surface);
                    if (surface != null) { try { surface.release(); } catch (Throwable ignored) { } }
                    surface = null;
                    return true;
                }
                public void onSurfaceTextureUpdated(SurfaceTexture st) { }
            });
            tex.setOnTouchListener(new OnTouchListener() {
                public boolean onTouch(View v, MotionEvent ev) { return contentTouch(ev); }
            });
        }

        overlay = new LinearLayout(main);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setBackgroundColor(0xCC111318);
        overlay.setPadding((int) (16 * s), (int) (12 * s), (int) (16 * s), (int) (12 * s));
        statusTv = new TextView(main);
        statusTv.setTextColor(Main.TEXT);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 14 * s * Main.FONT);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setSingleLine(false);
        overlay.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));
        retryTv = link(I18n.t("Reintentar"), new OnClickListener() { public void onClick(View v) { retry(); } });
        overlay.addView(retryTv);
        fullTv = link(I18n.t("Abrir a pantalla completa"), new OnClickListener() {
            public void onClick(View v) { host.onOpenFull(rec); }
        });
        overlay.addView(fullTv);
        body.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        View handle = new View(main);
        handle.setBackground(round(Main.RED, 4));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams((int) (HANDLE * s), (int) (HANDLE * s));
        hlp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
        hlp.rightMargin = (int) (4 * s);
        hlp.bottomMargin = (int) (4 * s);
        addView(handle, hlp);
        handle.setOnTouchListener(new OnTouchListener() {
            public boolean onTouch(View v, MotionEvent ev) { return drag(ev, true); }
        });

        showStatus(Build.VERSION.SDK_INT < 19
            ? I18n.t("Esta función necesita Android 4.4 o superior")
            : I18n.t("Abriendo…"), true, false);

        if (Build.VERSION.SDK_INT >= 19 && rec.component != null && rec.component.length() > 0) {
            try {
                session = AppDisplay.session(main, rec.id, rec.component);
                session.setListener(this);
            } catch (Throwable e) {
                Guard.log("AppDisplay session: " + e);
                showStatus(I18n.t("No se pudo abrir la app en la tarjeta"), true, true);
            }
        } else if (rec.component == null || rec.component.length() == 0) {
            showStatus(I18n.t("Elige una app"), true, false);
        }
    }

    private TextView link(String text, OnClickListener l) {
        TextView t = new TextView(main);
        t.setText(text);
        t.setTextColor(Main.RED);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, 14 * s * Main.FONT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, (int) (10 * s), 0, 0);
        t.setOnClickListener(l);
        return t;
    }

    private View barBtn(String icon, OnClickListener l) {
        ImageView iv = main.makeIcon(icon, 18);
        iv.setPadding((int) (6 * s), (int) (8 * s), (int) (6 * s), (int) (8 * s));
        iv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (30 * s), (int) (TITLE * s));
        iv.setLayoutParams(lp);
        return iv;
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(r * s);
        return d;
    }

    private String label() {
        if (rec.component == null || rec.component.length() == 0) return I18n.t("Ventana de app");
        try {
            ComponentName cn = ComponentName.unflattenFromString(rec.component);
            PackageManager pm = main.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(cn.getPackageName(), 0)));
        } catch (Throwable e) {
            return rec.component;
        }
    }

    private void bind(SurfaceTexture st, int w, int h) {
        if (surface != null) { try { surface.release(); } catch (Throwable ignored) { } }
        surface = new Surface(st);
        if (session == null && rec.component != null && rec.component.length() > 0 && Build.VERSION.SDK_INT >= 19) {
            try { session = AppDisplay.session(main, rec.id, rec.component); session.setListener(this); }
            catch (Throwable e) { Guard.log("AppDisplay bind: " + e); }
        }
        if (session != null) session.attachSurface(surface, w, h, dpi());
    }

    private int dpi() {
        DisplayMetrics m = main.getResources().getDisplayMetrics();
        return m.densityDpi;
    }

    private void retry() {
        if (session != null) session.launch();
        else if (Build.VERSION.SDK_INT >= 19 && rec.component != null && rec.component.length() > 0) {
            try {
                session = AppDisplay.session(main, rec.id, rec.component);
                session.setListener(this);
                if (surface != null && tex != null) session.attachSurface(surface, tex.getWidth(), tex.getHeight(), dpi());
                else session.launch();
            } catch (Throwable e) {
                showStatus(String.valueOf(e), true, true);
            }
        } else host.onChangeApp(rec);
    }

    private void goBack() {
        if (session != null) session.back();
    }

    public void onState(int p, String message) {
        phase = p;
        boolean running = p == AppDisplay.RUNNING;
        if (running) {
            overlay.setVisibility(GONE);
            return;
        }
        String msg = message;
        if (msg == null || msg.length() == 0) {
            if (p == AppDisplay.LAUNCHING) msg = I18n.t("Abriendo…");
            else if (p == AppDisplay.NO_ROOT) msg = I18n.t("Se necesitan permisos de root para mostrar otras apps dentro de una tarjeta. En esta pantalla no hay root o se denegó el permiso.");
            else if (p == AppDisplay.WAITING) msg = I18n.t("Elige una app");
            else msg = I18n.t("No se pudo abrir la app en la tarjeta");
        }
        boolean retry = p == AppDisplay.FAILED || p == AppDisplay.NO_ROOT;
        boolean full = p == AppDisplay.FAILED || p == AppDisplay.NO_ROOT;
        showStatus(msg, retry, full);
    }

    private void showStatus(String msg, boolean retry, boolean full) {
        overlay.setVisibility(VISIBLE);
        statusTv.setText(msg);
        retryTv.setVisibility(retry ? VISIBLE : GONE);
        fullTv.setVisibility(full ? VISIBLE : GONE);
    }

    private boolean drag(MotionEvent ev, boolean resize) {
        int act = ev.getAction() & MotionEvent.ACTION_MASK;
        if (act == MotionEvent.ACTION_DOWN) {
            bringToFront();
            moving = !resize;
            resizing = resize;
            startPx = (int) ev.getRawX();
            startPy = (int) ev.getRawY();
            downX = Math.round(rec.x);
            downY = Math.round(rec.y);
            downW = Math.round(rec.w);
            downH = Math.round(rec.h);
            getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (!moving && !resizing) return false;
        if (act == MotionEvent.ACTION_MOVE) {
            float dx = (ev.getRawX() - startPx) / s;
            float dy = (ev.getRawY() - startPy) / s;
            if (resizing) {
                rec.w = downW + dx;
                rec.h = downH + dy;
            } else {
                rec.x = downX + dx;
                rec.y = downY + dy;
            }
            AppWins.clamp(rec, canvasW, canvasH);
            applyBounds();
            return true;
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            moving = false;
            resizing = false;
            AppWins.clamp(rec, canvasW, canvasH);
            applyBounds();
            host.onChanged(rec);
            if (session != null && tex != null) session.onViewResized(tex.getWidth(), tex.getHeight(), dpi());
            return true;
        }
        return true;
    }

    private void applyBounds() {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
        lp.width = (int) (rec.w * s);
        lp.height = (int) (rec.h * s);
        lp.leftMargin = (int) (rec.x * s);
        lp.topMargin = (int) (rec.y * s);
        setLayoutParams(lp);
    }

    private boolean contentTouch(MotionEvent ev) {
        if (session == null || phase != AppDisplay.RUNNING) return false;
        int act = ev.getAction() & MotionEvent.ACTION_MASK;
        if (act == MotionEvent.ACTION_DOWN) {
            bringToFront();
            startTx = ev.getX();
            startTy = ev.getY();
            downAt = android.os.SystemClock.uptimeMillis();
            forwarded = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (!forwarded) return false;
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            forwarded = false;
            float x = ev.getX(), y = ev.getY();
            int[] map1 = map(startTx, startTy);
            int[] map2 = map(x, y);
            long dur = android.os.SystemClock.uptimeMillis() - downAt;
            float dist = Math.abs(x - startTx) + Math.abs(y - startTy);
            if (dist < 12 * s && dur < 350) session.tap(map2[0], map2[1]);
            else session.swipe(map1[0], map1[1], map2[0], map2[1], (int) Math.max(40, dur));
            return true;
        }
        return true;
    }

    private int[] map(float x, float y) {
        int vw = tex != null && tex.getWidth() > 0 ? tex.getWidth() : 1;
        int vh = tex != null && tex.getHeight() > 0 ? tex.getHeight() : 1;
        int dw = session != null && session.vdWidth() > 0 ? session.vdWidth() : vw;
        int dh = session != null && session.vdHeight() > 0 ? session.vdHeight() : vh;
        int mx = (int) (x * dw / vw);
        int my = (int) (y * dh / vh);
        if (mx < 0) mx = 0;
        if (my < 0) my = 0;
        if (mx > dw - 1) mx = dw - 1;
        if (my > dh - 1) my = dh - 1;
        return new int[]{ mx, my };
    }

    @Override
    protected void onDetachedFromWindow() {
        if (session != null) {
            session.setListener(null);
            if (surface != null) session.detachSurface(surface);
        }
        super.onDetachedFromWindow();
    }
}
