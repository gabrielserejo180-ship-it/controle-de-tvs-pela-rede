package br.controletv.core;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Samsung Tizen e LG webOS: a TV decide se mostra o aviso; a chave recebida é guardada. */
final class Pareados {
    private Pareados() {}

    static final class Samsung extends Canal {
        static final Map<String, String> T = Simples.mapa("POWER", "KEY_POWER", "VOL+", "KEY_VOLUP", "VOL-", "KEY_VOLDOWN", "MUTE", "KEY_MUTE",
                "CH+", "KEY_CHUP", "CH-", "KEY_CHDOWN", "UP", "KEY_UP", "DOWN", "KEY_DOWN", "LEFT", "KEY_LEFT", "RIGHT", "KEY_RIGHT",
                "OK", "KEY_ENTER", "BACK", "KEY_RETURN", "HOME", "KEY_HOME", "MENU", "KEY_MENU", "INPUT", "KEY_SOURCE",
                "PLAY", "KEY_PLAY", "PAUSE", "KEY_PAUSE", "STOP", "KEY_STOP");
        final boolean usaToken; final Cofre cofre; private Ws ws;

        Samsung(String ip, boolean usaToken, Cofre cofre) {
            super("samsung", "Samsung Tizen", ip, Estado.PROVAVEL);
            this.usaToken = usaToken; this.cofre = cofre; marca = "Samsung"; com(T.keySet());
            for (int i = 0; i < 10; i++) teclas.add("" + i);
            if (usaToken && cofre.ler("samsung:" + ip) == null) { estado = Estado.PRECISA_AUTORIZAR; motivo = AVISO; }
        }
        static final String AVISO = "Este modelo Samsung usa chave de acesso. Ao conectar, a TV pode mostrar um aviso para permitir. É só na primeira vez.";

        static Canal sondar(String ip, Cofre cofre) throws Exception {
            Rede.Resposta r = Rede.http("GET", "http://" + ip + ":8001/api/v2/", null, Simples.MS);
            if (!r.ok()) return null;
            JSONObject d = new JSONObject(r.corpo).optJSONObject("device");
            if (d == null) return null;
            Samsung c = new Samsung(ip, "true".equals(d.optString("TokenAuthSupport")), cofre);
            c.tvNome = d.optString("name"); c.modelo = d.optString("modelName"); c.mac = d.optString("wifiMac");
            return c;
        }
        private void conectar(long espera) throws Exception {
            if (ws != null && ws.aberto()) return;
            String n = Base64.getEncoder().encodeToString("Controle TV".getBytes(StandardCharsets.UTF_8)).replace("=", "%3D"), tk = cofre.ler("samsung:" + ip);
            String u = (usaToken ? "wss://" + ip + ":8002" : "ws://" + ip + ":8001") + "/api/v2/channels/samsung.remote.control?name=" + n;
            Ws w = new Ws(tk == null ? u : u + "&token=" + tk, 4000, usaToken ? cofre : null);
            long fim = System.nanoTime() + espera * 1000000L;
            try {
                while (true) {
                    String m = w.receber(Math.max(0, (fim - System.nanoTime()) / 1000000L));
                    if (m == null) throw new Negado(w.aberto() ? "Ninguém permitiu o acesso na TV a tempo." : "A TV recusou a conexão.");
                    JSONObject j = new JSONObject(m); String e = j.optString("event");
                    if (e.equals("ms.channel.connect")) {
                        JSONObject d = j.optJSONObject("data"); String novo = d == null ? "" : d.optString("token");
                        if (novo.matches("\\w+")) cofre.gravar("samsung:" + ip, novo);
                        ws = w; estado = Estado.LIVRE; motivo = ""; return;
                    }
                    if (e.equals("ms.channel.unauthorized")) {
                        cofre.gravar("samsung:" + ip, null);
                        throw new Negado("Acesso negado na TV. Libere em Configurações > Geral > Gerenciador de dispositivos externos > Gerenciador de conexão de dispositivos.");
                    }
                }
            } finally { if (ws != w) w.fechar(); }
        }
        @Override public synchronized void autorizar(String x) throws Exception { conectar(35000); }
        @Override public synchronized void enviar(String t) throws Exception {
            conectar(5000);
            ws.enviar(new JSONObject().put("method", "ms.remote.control").put("params", new JSONObject().put("Cmd", "Click")
                    .put("DataOfCmd", T.containsKey(t) ? T.get(t) : "KEY_" + t).put("Option", "false").put("TypeOfRemote", "SendRemoteKey")).toString());
        }
        @Override public void fechar() { if (ws != null) ws.fechar(); }
    }

    static final class Lg extends Canal {
        static final Map<String, String> T = Simples.mapa("VOL+", "VOLUMEUP", "VOL-", "VOLUMEDOWN", "MUTE", "MUTE", "CH+", "CHANNELUP",
                "CH-", "CHANNELDOWN", "UP", "UP", "DOWN", "DOWN", "LEFT", "LEFT", "RIGHT", "RIGHT", "OK", "ENTER", "BACK", "BACK",
                "HOME", "HOME", "MENU", "MENU", "PLAY", "PLAY", "PAUSE", "PAUSE", "STOP", "STOP");
        final boolean seguro; final Cofre cofre; private Ws ws, botoes; private int seq;

        Lg(String ip, boolean seguro, Cofre cofre) {
            super("lg", "LG webOS", ip, Estado.PROVAVEL); this.seguro = seguro; this.cofre = cofre; marca = "LG"; com(T.keySet()); teclas.add("POWER");
            for (int i = 0; i < 10; i++) teclas.add("" + i);
            if (cofre.ler("lg:" + ip) == null) {
                estado = Estado.PRECISA_AUTORIZAR;
                motivo = "A LG exige aceitar um aviso na TV na primeira vez. Depois a chave fica salva e não pergunta mais.";
            }
        }
        static Canal sondar(String ip, Cofre cofre) throws Exception {
            for (boolean s : new boolean[]{true, false}) try {
                new Ws((s ? "wss://" + ip + ":3001" : "ws://" + ip + ":3000") + "/", Simples.MS, null).fechar(); // só abre; não registra
                return new Lg(ip, s, cofre);
            } catch (java.io.IOException ignorado) {}
            return null;
        }
        private void conectar(long espera) throws Exception {
            if (ws != null && ws.aberto() && botoes != null && botoes.aberto()) return;
            fechar();
            boolean ok = false;
            ws = new Ws((seguro ? "wss://" + ip + ":3001" : "ws://" + ip + ":3000") + "/", 4000, seguro ? cofre : null);
            try {
                JSONArray perm = new JSONArray();
                for (String p : new String[]{"CONTROL_AUDIO", "CONTROL_POWER", "CONTROL_INPUT_TV", "CONTROL_INPUT_MEDIA_PLAYBACK",
                        "CONTROL_INPUT_JOYSTICK", "CONTROL_MOUSE_AND_KEYBOARD", "LAUNCH"}) perm.put(p);
                JSONObject pl = new JSONObject().put("forcePairing", false).put("pairingType", "PROMPT")
                        .put("manifest", new JSONObject().put("manifestVersion", 1).put("appVersion", "1.0").put("permissions", perm));
                String ch = cofre.ler("lg:" + ip);
                if (ch != null) pl.put("client-key", ch);
                JSONObject r = pedir(new JSONObject().put("type", "register").put("payload", pl), "registered", espera);
                String nova = r.optString("client-key");
                if (!nova.isEmpty()) cofre.gravar("lg:" + ip, nova);
                String cam = pedir(new JSONObject().put("type", "request").put("uri", "ssap://com.webos.service.networkinput/getPointerInputSocket"),
                        "response", 5000).optString("socketPath");
                if (!ip.equals(java.net.URI.create(cam).getHost())) throw new java.io.IOException("endereço de teclas inválido");
                botoes = new Ws(cam, 4000, seguro ? cofre : null);
                estado = Estado.LIVRE; motivo = ""; ok = true;
            } finally { if (!ok) fechar(); }
        }
        private JSONObject pedir(JSONObject o, String tipo, long espera) throws Exception {
            String id = "c" + ++seq; ws.enviar(o.put("id", id).toString());
            long fim = System.nanoTime() + espera * 1000000L;
            while (true) {
                String m = ws.receber(Math.max(0, (fim - System.nanoTime()) / 1000000L));
                if (m == null) throw new Negado("Ninguém permitiu o acesso na TV a tempo.");
                JSONObject j = new JSONObject(m);
                if (!id.equals(j.optString("id"))) continue;
                if (j.optString("type").equals("error")) throw new Negado("A TV recusou: " + j.optString("error"));
                if (j.optString("type").equals(tipo)) return j.optJSONObject("payload") == null ? new JSONObject() : j.getJSONObject("payload");
            }
        }
        @Override public synchronized void autorizar(String x) throws Exception { conectar(60000); }
        @Override public synchronized void enviar(String t) throws Exception {
            conectar(5000);
            if (t.equals("POWER")) ws.enviar(new JSONObject().put("type", "request").put("id", "c" + ++seq).put("uri", "ssap://system/turnOff").toString());
            else botoes.enviar("type:button\nname:" + (T.containsKey(t) ? T.get(t) : t) + "\n\n");
        }
        @Override public void fechar() { if (ws != null) ws.fechar(); if (botoes != null) botoes.fechar(); }
    }
}
