package br.controletv.core;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Args: IP da TV simulada, arquivo onde ela "mostra" o código, log dela. */
public class TesteAndroidTv {
    static int falhas = 0; static Path log;
    static void ok(String n, boolean b) { System.out.println((b ? "ok     " : "FALHOU ") + n); if (!b) falhas++; }
    static boolean viu(String s) throws Exception { for (int i = 0; i < 40; i++) { if (new String(Files.readAllBytes(log)).contains(s)) return true; Thread.sleep(50); } return false; }
    public static void main(String[] a) throws Exception {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"));
        String ip = a[0]; Path cod = Paths.get(a[1]); log = Paths.get(a[2]);
        Map<String, String> mem = new ConcurrentHashMap<>();
        Cofre c = new Cofre() { public String ler(String k) { return mem.get(k); } public void gravar(String k, String v) { if (v == null) mem.remove(k); else mem.put(k, v); } };
        Motor.Ouvinte o = new Motor.Ouvinte() { public void tv(String j) {} public void progresso(String t) {} };
        Motor m = new Motor(c, o, null); m.examinar(ip, Collections.<String>emptySet());
        ok("achar a TV não mostra código", !Files.exists(cod) && m.estado(ip).contains("PRECISA_AUTORIZAR"));
        ok("seta não pede código sozinha", !m.enviar(ip, "UP").getBoolean("ok") && !Files.exists(cod));
        ok("pede o código", m.autorizar(ip, "androidtv", "").getBoolean("ok") && m.estado(ip).contains("\"codigo\":true"));
        String certo = new String(Files.readAllBytes(cod)), errado = (certo.charAt(0) == '0' ? "1" : "0") + certo.substring(1);
        ok("código errado explica e deixa tentar de novo", m.autorizar(ip, "androidtv", errado).getString("msg").contains("errado") && m.estado(ip).contains("\"codigo\":true"));
        ok("código malformado", !m.autorizar(ip, "androidtv", "12").getBoolean("ok"));
        org.json.JSONObject r = m.autorizar(ip, "androidtv", certo.toLowerCase());
        ok("código certo libera", r.getBoolean("ok") && viu("PAREADO") && m.estado(ip).contains("LIVRE")); if (!r.getBoolean("ok")) System.out.println(r);
        String[][] k = {{"UP", "DPAD_UP"}, {"DOWN", "DPAD_DOWN"}, {"LEFT", "DPAD_LEFT"}, {"RIGHT", "DPAD_RIGHT"}, {"OK", "DPAD_CENTER"}, {"BACK", "BACK"}, {"HOME", "HOME"},
                {"MENU", "MENU"}, {"INPUT", "TV_INPUT"}, {"POWER", "POWER"}, {"VOL+", "VOLUME_UP"}, {"VOL-", "VOLUME_DOWN"}, {"MUTE", "VOLUME_MUTE"}, {"CH+", "CHANNEL_UP"},
                {"CH-", "CHANNEL_DOWN"}, {"PLAY", "MEDIA_PLAY"}, {"PAUSE", "MEDIA_PAUSE"}, {"STOP", "MEDIA_STOP"}, {"0", "0"}, {"9", "9"}};
        for (String[] x : k) ok("tecla " + x[0], m.enviar(ip, x[0]).getBoolean("ok") && viu("TECLA KEYCODE_" + x[1] + " SHORT"));
        ok("YouTube", m.enviar(ip, "YOUTUBE").getBoolean("ok") && viu("APP https://www.youtube.com"));
        ok("responde ping", viu("PONG 300"));
        ok("lê a marca", m.estado(ip).contains("TesteTV"));
        Files.delete(cod);
        Motor n = new Motor(c, o, null); n.examinar(ip, Collections.<String>emptySet());
        ok("reabrir o app não pede código", n.enviar(ip, "UP").getBoolean("ok") && !Files.exists(cod));
        mem.remove("id:cert"); Motor z = new Motor(c, o, null); z.examinar(ip, Collections.<String>emptySet());
        ok("celular não pareado continua barrado", !z.enviar(ip, "UP").getBoolean("ok") && z.estado(ip).contains("PRECISA_AUTORIZAR"));
        System.out.println(falhas == 0 ? "TUDO OK" : falhas + " FALHAS"); System.exit(falhas);
    }
}
