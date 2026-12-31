package br.controletv.core;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLSocket;
import org.json.JSONObject;

/** Google Cast v2: volume e mudo em Android TV, Google TV e Chromecast. */
final class Cast extends Canal {
    static final String REC = "urn:x-cast:com.google.cast.receiver", CON = "urn:x-cast:com.google.cast.tp.connection";
    Cast(String ip) { super("cast", "Google Cast", ip, Estado.LIVRE); java.util.Collections.addAll(teclas, "VOL+", "VOL-", "MUTE"); }

    static Canal sondar(String ip) throws Exception {
        Cast c = new Cast(ip);
        JSONObject v;
        // Sem fixar certificado: o Cast troca o dele sozinho e aqui não vai nenhum segredo.
        try (SSLSocket s = Rede.tls(ip, 8009, Simples.MS, null)) { v = c.estadoVolume(s, null); }
        if ("fixed".equals(v.optString("controlType"))) { c.estado = Estado.BLOQUEADO; c.motivo = "Este aparelho tem volume fixo pelo Cast."; }
        try {
            JSONObject j = new JSONObject(Rede.http("GET", "http://" + ip + ":8008/setup/eureka_info", null, Simples.MS).corpo);
            c.tvNome = j.optString("name"); c.mac = j.optString("mac_address");
        } catch (Exception ignorado) {}
        return c;
    }

    private JSONObject estadoVolume(SSLSocket s, JSONObject pedido) throws Exception {
        if (pedido == null) {
            mandar(s, CON, new JSONObject().put("type", "CONNECT"));
            pedido = new JSONObject().put("type", "GET_STATUS").put("requestId", 1);
        }
        mandar(s, REC, pedido);
        DataInputStream in = new DataInputStream(s.getInputStream());
        for (int i = 0; i < 20; i++) {
            int n = in.readInt();
            if (n < 0 || n > 65536) throw new IOException("resposta inválida");
            byte[] b = new byte[n]; in.readFully(b);
            String t = carga(b);
            if (!t.startsWith("{")) continue;
            JSONObject j = new JSONObject(t);
            if (j.optInt("requestId") == pedido.getInt("requestId")) {
                if (!j.optString("type").equals("RECEIVER_STATUS")) throw new Negado("O aparelho recusou o comando de volume.");
                return j.getJSONObject("status").getJSONObject("volume");
            }
        }
        throw new IOException("sem resposta do Cast");
    }

    @Override public void enviar(String t) throws Exception {
        try (SSLSocket s = Rede.tls(ip, 8009, Simples.MS, null)) {
            JSONObject v = estadoVolume(s, null), novo = new JSONObject();
            if (t.equals("MUTE")) novo.put("muted", !v.optBoolean("muted"));
            else novo.put("level", Math.max(0, Math.min(1, v.optDouble("level", 0) + (t.equals("VOL+") ? .04 : -.04))));
            estadoVolume(s, new JSONObject().put("type", "SET_VOLUME").put("requestId", 2).put("volume", novo));
        }
    }

    // CastMessage em protobuf: 1 versão, 2 origem, 3 destino, 4 namespace, 5 tipo, 6 texto
    static byte[] montar(String ns, String carga) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(8); o.write(0);
        campo(o, 2, "sender-0"); campo(o, 3, "receiver-0"); campo(o, 4, ns);
        o.write(40); o.write(0);
        campo(o, 6, carga);
        return o.toByteArray();
    }
    private static void campo(ByteArrayOutputStream o, int n, String v) {
        byte[] b = v.getBytes(StandardCharsets.UTF_8);
        o.write(n << 3 | 2);
        int t = b.length;
        while (t > 127) { o.write(t & 127 | 128); t >>>= 7; }
        o.write(t); o.write(b, 0, b.length);
    }
    static String carga(byte[] b) throws IOException {
        int[] p = {0};
        try {
            while (p[0] < b.length) {
                int k = varint(b, p);
                if ((k & 7) == 0) varint(b, p);
                else if ((k & 7) == 2) {
                    int n = varint(b, p);
                    if (n < 0 || n > b.length - p[0]) break;
                    if (k >> 3 == 6) return new String(b, p[0], n, StandardCharsets.UTF_8);
                    p[0] += n;
                } else break;
            }
        } catch (ArrayIndexOutOfBoundsException e) { throw new IOException("resposta inválida"); }
        return "";
    }
    private static int varint(byte[] b, int[] p) {
        int r = 0, s = 0, x;
        do { x = b[p[0]++]; r |= (x & 127) << s; s += 7; } while ((x & 128) != 0 && s < 35);
        return r;
    }
    private static void mandar(SSLSocket s, String ns, JSONObject j) throws IOException {
        byte[] m = montar(ns, j.toString());
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        new java.io.DataOutputStream(o).writeInt(m.length);
        o.write(m, 0, m.length);
        s.getOutputStream().write(o.toByteArray()); s.getOutputStream().flush();
    }
}
