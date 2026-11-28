package com.stradaos.launcher;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.UUID;

/**
 * Shell root persistente. Arranca {@code su} una sola vez (un aviso de Magisk/KernelSU) y ejecuta
 * comandos en serie, delimitados por una marca al final. Si no hay root o se deniega, {@link #run}
 * devuelve un código distinto de 0 y no lanza excepciones.
 */
final class RootShell {
    private static final String TAG_MARK = "__STRADAOS_END_";
    private static final String[] SU_PATHS = {
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
        "/system/sbin/su", "/vendor/bin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su",
    };

    private static final Object LOCK = new Object();
    private static RootShell inst;

    private Process proc;
    private OutputStreamWriter writer;
    private BufferedReader reader;
    private Boolean rooted;

    static final class Result {
        final int code;
        final String out;
        Result(int code, String out) {
            this.code = code;
            this.out = out == null ? "" : out;
        }
        boolean ok() { return code == 0; }
    }

    static RootShell get() {
        synchronized (LOCK) {
            if (inst == null) inst = new RootShell();
            return inst;
        }
    }

    static boolean suBinaryExists() {
        for (int i = 0; i < SU_PATHS.length; i++) {
            try { if (new File(SU_PATHS[i]).exists()) return true; } catch (Throwable ignored) { }
        }
        try {
            String path = System.getenv("PATH");
            if (path != null) {
                String[] dirs = path.split(":");
                for (int i = 0; i < dirs.length; i++) {
                    if (dirs[i].length() == 0) continue;
                    if (new File(dirs[i], "su").exists()) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** true si ya se comprobó que {@code su} da uid 0. No dispara el aviso si aún no se ha pedido. */
    boolean knownRoot() {
        synchronized (LOCK) { return rooted != null && rooted.booleanValue(); }
    }

    boolean knownDenied() {
        synchronized (LOCK) { return rooted != null && !rooted.booleanValue(); }
    }

    /** Pide root (hasta 20 s la primera vez) y confirma {@code uid=0}. */
    boolean requestRoot() {
        Result r = run("id", 20000);
        boolean ok = r.ok() && r.out.indexOf("uid=0") >= 0;
        synchronized (LOCK) { rooted = Boolean.valueOf(ok); }
        return ok;
    }

    Result run(String command) {
        return run(command, 12000);
    }

    Result run(String command, int timeoutMs) {
        if (command == null || command.length() == 0) return new Result(-1, "comando vacío");
        synchronized (LOCK) {
            Process p = ensure();
            if (p == null) return new Result(-1, "no se pudo arrancar su");
            String marker = TAG_MARK + UUID.randomUUID().toString().replace("-", "") + "__";
            final boolean[] timedOut = { false };
            final Process watch = p;
            Thread dog = new Thread(new Runnable() {
                public void run() {
                    try { Thread.sleep(timeoutMs); } catch (InterruptedException e) { return; }
                    timedOut[0] = true;
                    try { watch.destroy(); } catch (Throwable ignored) { }
                }
            }, "strada-su-watch");
            dog.setDaemon(true);
            dog.start();
            try {
                writer.write("( " + command + "\n) </dev/null 2>&1\necho \"" + marker + ":$?\"\n");
                writer.flush();
                StringBuilder out = new StringBuilder();
                String line;
                Integer code = null;
                while ((line = reader.readLine()) != null) {
                    int at = line.indexOf(marker + ":");
                    if (at >= 0) {
                        if (at > 0) {
                            if (out.length() > 0) out.append('\n');
                            out.append(line.substring(0, at));
                        }
                        try { code = Integer.valueOf(line.substring(at + marker.length() + 1).trim()); }
                        catch (NumberFormatException e) { code = Integer.valueOf(-1); }
                        break;
                    }
                    if (out.length() > 0) out.append('\n');
                    out.append(line);
                    if (out.length() > 8000) break;
                }
                dog.interrupt();
                if (timedOut[0]) {
                    closeLocked();
                    return new Result(-1, "tiempo agotado");
                }
                if (code == null) {
                    closeLocked();
                    return new Result(-1, out.length() == 0 ? "sin respuesta de su" : out.toString());
                }
                return new Result(code.intValue(), out.toString());
            } catch (Throwable e) {
                closeLocked();
                return new Result(-1, String.valueOf(e));
            }
        }
    }

    private Process ensure() {
        if (proc != null) {
            try { proc.exitValue(); closeLocked(); } catch (IllegalThreadStateException alive) { return proc; }
        }
        String bin = findSu();
        try {
            proc = bin != null ? Runtime.getRuntime().exec(new String[]{ bin })
                : Runtime.getRuntime().exec("su");
            writer = new OutputStreamWriter(proc.getOutputStream(), "UTF-8");
            reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"), 4096);
            return proc;
        } catch (Throwable e) {
            Guard.log("su no arrancó: " + e);
            closeLocked();
            return null;
        }
    }

    private static String findSu() {
        for (int i = 0; i < SU_PATHS.length; i++) {
            try { if (new File(SU_PATHS[i]).canExecute() || new File(SU_PATHS[i]).exists()) return SU_PATHS[i]; }
            catch (Throwable ignored) { }
        }
        return null;
    }

    private void closeLocked() {
        try { if (writer != null) writer.close(); } catch (Throwable ignored) { }
        try { if (reader != null) reader.close(); } catch (Throwable ignored) { }
        try { if (proc != null) proc.destroy(); } catch (Throwable ignored) { }
        writer = null;
        reader = null;
        proc = null;
    }

    /** Escapa un valor para ponerlo entre comillas simples en el shell. */
    static String quote(String v) {
        if (v == null) return "''";
        return "'" + v.replace("'", "'\\''") + "'";
    }

    static boolean validComponent(String c) {
        if (c == null) return false;
        int slash = c.indexOf('/');
        if (slash <= 0 || slash == c.length() - 1) return false;
        for (int i = 0; i < c.length(); i++) {
            char ch = c.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                || ch == '.' || ch == '_' || ch == '/' || ch == '$';
            if (!ok) return false;
        }
        return true;
    }
}
