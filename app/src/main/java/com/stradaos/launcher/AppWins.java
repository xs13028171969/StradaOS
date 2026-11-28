package com.stradaos.launcher;

import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * Ventanas de apps sobre el inicio: se pueden añadir, mover, agrandar y se recuerdan al reiniciar.
 * El contenido embebido lo gestiona {@link AppDisplay19} (root + pantalla virtual, API 19+).
 */
final class AppWins {
    static final int MAX = 4;
    static final float MIN_W = 220, MIN_H = 160;
    static final float DEF_W = 440, DEF_H = 300;

    static final class Rec {
        String id;
        String component;
        float x, y, w, h;
    }

    private static List<Rec> cached;

    static List<Rec> list(SharedPreferences p) {
        if (cached != null) return cached;
        ArrayList<Rec> out = new ArrayList<Rec>();
        String raw = p.getString("app_windows", "");
        if (raw != null && raw.length() > 0) {
            String[] lines = raw.split("\n");
            for (int i = 0; i < lines.length; i++) {
                Rec r = parse(lines[i]);
                if (r != null) out.add(r);
            }
        }
        cached = out;
        return out;
    }

    static void save(SharedPreferences p, List<Rec> list) {
        cached = list;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            Rec r = list.get(i);
            if (i > 0) sb.append('\n');
            sb.append(r.id).append('\t')
                .append(r.component == null ? "" : r.component).append('\t')
                .append(Math.round(r.x)).append('\t')
                .append(Math.round(r.y)).append('\t')
                .append(Math.round(r.w)).append('\t')
                .append(Math.round(r.h));
        }
        p.edit().putString("app_windows", sb.toString()).apply();
    }

    private static Rec parse(String line) {
        if (line == null) return null;
        String[] p = line.split("\t", -1);
        if (p.length < 6 || p[0].length() == 0) return null;
        Rec r = new Rec();
        r.id = p[0];
        r.component = p[1];
        try {
            r.x = Float.parseFloat(p[2]);
            r.y = Float.parseFloat(p[3]);
            r.w = Float.parseFloat(p[4]);
            r.h = Float.parseFloat(p[5]);
        } catch (NumberFormatException e) { return null; }
        return r;
    }

    static void attach(final Main main, FrameLayout board, SharedPreferences prefs, float s,
                       float canvasW, float canvasH, float dockTop) {
        List<Rec> list = list(prefs);
        HashSet<String> keys = new HashSet<String>();
        for (int i = 0; i < list.size(); i++) keys.add(list.get(i).id);
        if (android.os.Build.VERSION.SDK_INT >= 19) {
            try { AppDisplay.retainOnly(keys); } catch (Throwable e) { Guard.log("AppDisplay retain: " + e); }
        }
        for (int i = 0; i < list.size(); i++) {
            Rec r = list.get(i);
            clamp(r, canvasW, canvasH);
            AppWinCard card = new AppWinCard(main, r, s, canvasW, canvasH, new AppWinCard.Host() {
                public void onChanged(Rec rec) { persist(main, prefs); }
                public void onClose(Rec rec) { close(main, rec.id); }
                public void onChangeApp(Rec rec) { changeApp(main, rec); }
                public void onOpenFull(Rec rec) { openFull(main, rec); }
            });
            board.addView(card);
        }
        addButton(main, board, prefs, s, canvasW, canvasH, dockTop);
    }

    private static void addButton(final Main main, FrameLayout board, final SharedPreferences prefs,
                                  float s, final float canvasW, final float canvasH, float dockTop) {
        FrameLayout btn = new FrameLayout(main);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Main.RED);
        btn.setBackground(bg);
        ImageView ic = main.makeIcon("add_circle", 26);
        ic.clearColorFilter();
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams((int) (26 * s), (int) (26 * s));
        ilp.gravity = Gravity.CENTER;
        btn.addView(ic, ilp);
        float y = dockTop > 80 ? dockTop - 56 : canvasH - 56;
        if (y < 8) y = 8;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) (48 * s), (int) (48 * s));
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.leftMargin = (int) (12 * s);
        lp.topMargin = (int) (y * s);
        board.addView(btn, lp);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { add(main); }
        });
        btn.setContentDescription(I18n.t("Añadir una ventana"));
    }

    static void add(final Main main) {
        final SharedPreferences p = main.getSharedPreferences("launcher", 0);
        List<Rec> list = list(p);
        if (list.size() >= MAX) {
            toast(main, I18n.t("Ya hay el máximo de ventanas (4)"));
            return;
        }
        main.pickInstalledApp(I18n.t("¿Qué app quieres abrir en la ventana?"), new Main.TargetCb() {
            public void on(String target) {
                if (target == null || !target.startsWith("app:")) return;
                String comp = target.substring(4);
                List<Rec> cur = list(p);
                if (cur.size() >= MAX) {
                    toast(main, I18n.t("Ya hay el máximo de ventanas (4)"));
                    return;
                }
                Rec r = new Rec();
                r.id = nextId(p);
                r.component = comp;
                int n = cur.size();
                r.w = DEF_W;
                r.h = DEF_H;
                r.x = 80 + n * 28;
                r.y = 80 + n * 24;
                cur.add(r);
                save(p, cur);
                main.rebuildHome();
                if (main.settingsOpenHome()) main.refreshHomeSettings();
            }
        });
    }

    static void close(Main main, String id) {
        SharedPreferences p = main.getSharedPreferences("launcher", 0);
        List<Rec> list = list(p);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (id.equals(list.get(i).id)) list.remove(i);
        }
        save(p, list);
        if (android.os.Build.VERSION.SDK_INT >= 19) {
            try { AppDisplay.release(id); } catch (Throwable e) { Guard.log("AppDisplay release: " + e); }
        }
        main.rebuildHome();
        if (main.settingsOpenHome()) main.refreshHomeSettings();
    }

    static void changeApp(final Main main, final Rec rec) {
        main.pickInstalledApp(I18n.t("¿Qué app quieres abrir en la ventana?"), new Main.TargetCb() {
            public void on(String target) {
                if (target == null || !target.startsWith("app:")) return;
                rec.component = target.substring(4);
                persist(main, main.getSharedPreferences("launcher", 0));
                main.rebuildHome();
                if (main.settingsOpenHome()) main.refreshHomeSettings();
            }
        });
    }

    static void edit(final Main main, final String id) {
        Rec rec = find(main.getSharedPreferences("launcher", 0), id);
        if (rec == null) return;
        final Rec r = rec;
        new TB(main, Main.dlg())
            .setTitle(I18n.t("Ventana de app"))
            .setItems(new String[]{ I18n.t("Cambiar la app"), I18n.t("Cerrar la ventana") },
                new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (w == 0) changeApp(main, r);
                        else close(main, r.id);
                    }
                })
            .setNegativeButton("Cancelar", null)
            .show();
    }

    static void openFull(Main main, Rec rec) {
        if (rec == null || rec.component == null || rec.component.length() == 0) return;
        try {
            ComponentName cn = ComponentName.unflattenFromString(rec.component);
            if (cn == null) return;
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory(Intent.CATEGORY_LAUNCHER);
            it.setComponent(cn);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            main.startActivity(it);
        } catch (Throwable e) {
            toast(main, I18n.t("No se pudo abrir la app"));
        }
    }

    private static Rec find(SharedPreferences p, String id) {
        List<Rec> list = list(p);
        for (int i = 0; i < list.size(); i++) if (id.equals(list.get(i).id)) return list.get(i);
        return null;
    }

    private static void persist(Main main, SharedPreferences p) {
        save(p, list(p));
    }

    private static String nextId(SharedPreferences p) {
        int n = p.getInt("app_windows_seq", 0) + 1;
        p.edit().putInt("app_windows_seq", n).apply();
        return "w" + n;
    }

    static void clamp(Rec r, float canvasW, float canvasH) {
        if (r.w < MIN_W) r.w = MIN_W;
        if (r.h < MIN_H) r.h = MIN_H;
        if (r.w > canvasW) r.w = canvasW;
        if (r.h > canvasH) r.h = canvasH;
        if (r.x < 0) r.x = 0;
        if (r.y < 0) r.y = 0;
        if (r.x + r.w > canvasW) r.x = canvasW - r.w;
        if (r.y + r.h > canvasH) r.y = canvasH - r.h;
        if (r.x < 0) r.x = 0;
        if (r.y < 0) r.y = 0;
    }

    static void toast(Main main, String m) {
        Toast.makeText(main, m, Toast.LENGTH_LONG).show();
    }
}
