package br.controletv.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Códigos infravermelhos, para celulares com emissor. A TV não tem como pedir autorização. */
public final class Infra {
    private Infra() {}
    public interface Emissor { void emitir(int hz, int[] pulsos); }
    private static final Map<String, Map<String, Integer>> C = new HashMap<>();
    private static void por(String m, Object... kv) {
        Map<String, Integer> t = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) t.put((String) kv[i], (Integer) kv[i + 1]);
        C.put(m, t);
    }
    static {
        por("samsung", "POWER", 0x02, "VOL+", 0x07, "VOL-", 0x0B, "MUTE", 0x0F, "CH+", 0x12, "CH-", 0x10, "UP", 0x60, "DOWN", 0x61,
                "LEFT", 0x65, "RIGHT", 0x62, "OK", 0x68, "BACK", 0x58, "HOME", 0x79, "MENU", 0x1A, "INPUT", 0x01, "PLAY", 0x47, "PAUSE", 0x4A, "STOP", 0x46);
        por("lg", "POWER", 0x08, "VOL+", 0x02, "VOL-", 0x03, "MUTE", 0x09, "CH+", 0x00, "CH-", 0x01, "UP", 0x40, "DOWN", 0x41,
                "LEFT", 0x07, "RIGHT", 0x06, "OK", 0x44, "BACK", 0x28, "HOME", 0x7C, "MENU", 0x43, "INPUT", 0x0B, "PLAY", 0xB0, "PAUSE", 0xBA, "STOP", 0xB1);
        por("sony", "POWER", 21, "VOL+", 18, "VOL-", 19, "MUTE", 20, "CH+", 16, "CH-", 17, "UP", 116, "DOWN", 117,
                "LEFT", 52, "RIGHT", 51, "OK", 101, "HOME", 96, "INPUT", 37);
    }
    public static String marca(String nome) {
        String n = nome.toLowerCase(java.util.Locale.ROOT);
        return n.contains("samsung") ? "samsung" : n.matches("(?s).*\\blg\\b.*") ? "lg" : n.contains("sony") ? "sony" : null;
    }
    public static java.util.Set<String> teclas(String marca) { return C.get(marca).keySet(); }
    public static int hz(String marca) { return marca.equals("sony") ? 40000 : 38000; }

    public static int[] pulsos(String marca, String tecla) {
        int c = C.get(marca).get(tecla);
        List<Integer> p = new ArrayList<>();
        if (marca.equals("sony")) {                   // SIRC 12 bits, repetido 3 vezes
            for (int r = 0; r < 3; r++) {
                int ini = p.size(), total = 0;
                p.add(2400); p.add(600);
                int v = c | 1 << 7;
                for (int i = 0; i < 12; i++) { p.add((v >> i & 1) == 1 ? 1200 : 600); p.add(600); }
                for (int i = ini; i < p.size(); i++) total += p.get(i);
                p.set(p.size() - 1, 600 + 45000 - total);
            }
        } else {                                      // NEC (LG) e variante Samsung
            boolean s = marca.equals("samsung");
            int e = s ? 0x07 : 0x04;
            int[] b = {e, s ? e : ~e & 255, c, ~c & 255};
            p.add(s ? 4500 : 9000); p.add(4500);
            for (int x : b) for (int i = 0; i < 8; i++) { p.add(560); p.add((x >> i & 1) == 1 ? 1690 : 560); }
            p.add(560); p.add(40000);
        }
        int[] r = new int[p.size()];
        for (int i = 0; i < r.length; i++) r[i] = p.get(i);
        return r;
    }
}
