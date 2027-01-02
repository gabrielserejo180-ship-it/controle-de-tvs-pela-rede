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
        private static final Map<String, String[]> APPS = new java.util.HashMap<>();
        static { APPS.put("YOUTUBE", new String[]{"111299001912"}); APPS.put("NETFLIX", new String[]{"3201907018807", "11101200001"}); }
        static final String AVISO = "A TV mostra um aviso perguntando se permite o Controle TV. Aceite com o controle original. É só na primeira vez.";
        static final String SEM_AVISO = "Se o aviso não apareceu, abra na TV: Configurações > Geral > Gerenciador de dispositivos externos > "
                + "Gerenciador de conexão de dispositivos. Em Notificação de acesso, escolha Primeira vez apenas. Em Lista de dispositivos, permita ou apague o Controle TV.";
        private final Cofre cofre; private Ws ws; private volatile boolean seguro, quadro;

        /** tv: identidade do aparelho, para a chave continuar valendo quando o roteador trocar o IP. */
        Samsung(String ip, boolean usaToken, final String tv, final Cofre base) {
            super("samsung", "Samsung Tizen", ip, Estado.PROVAVEL);
            final String ipTv = ip;
            cofre = tv.isEmpty() ? base : new Cofre() {
                private String por(String c) { return c.replace(ipTv, tv); }
                public String ler(String c) { String v = base.ler(por(c)); return v != null ? v : base.ler(c); } // c: gravado por versões antigas
                public void gravar(String c, String v) { base.gravar(por(c), v); if (v == null) base.gravar(c, null); }
            };
            seguro = usaToken || cofre.ler("samsung:" + ip) != null;
            marca = "Samsung"; com(T.keySet());
            for (int i = 0; i < 10; i++) teclas.add("" + i);
            if (usaToken && cofre.ler("samsung:" + ip) == null) { estado = Estado.PRECISA_AUTORIZAR; motivo = AVISO; }
        }

        static Canal sondar(String ip, Cofre cofre) throws Exception {
            Rede.Resposta r = Rede.http("GET", "http://" + ip + ":8001/api/v2/", null, Simples.MS);
            JSONObject d = r.ok() && r.corpo.trim().startsWith("{") ? new JSONObject(r.corpo).optJSONObject("device") : null;
            if (d == null) return null;
            String mac = d.optString("wifiMac");
            Samsung c = new Samsung(ip, "true".equals(d.optString("TokenAuthSupport")), mac.matches("(\\w\\w:){5}\\w\\w") ? mac : "", cofre);
            c.tvNome = d.optString("name"); c.modelo = d.optString("modelName"); c.mac = mac; c.quadro = "true".equals(d.optString("FrameTVSupport"));
            if (c.modelo.matches("[A-Z]{2}\\d{2}[HJ].*")) { c.estado = Estado.BLOQUEADO; c.motivo = Antiga.HJ; return c; }
            for (Map.Entry<String, String[]> e : APPS.entrySet()) if (c.app("GET", e.getKey()) != null) c.teclas.add(e.getKey());
            return c;
        }
        /** Consulta ou abre um app. Devolve o código do app, ou null se a TV não tiver. */
        private String app(String metodo, String t) {
            for (String id : APPS.get(t)) try {
                if (Rede.http(metodo, "http://" + ip + ":8001/api/v2/applications/" + id, metodo.equals("GET") ? null : "", Simples.MS).ok()) return id;
            } catch (java.io.IOException ignorado) {}
            return null;
        }
        private void conectar(long espera) throws Exception {
            if (ws != null && ws.vivo()) return;
            String n = Base64.getEncoder().encodeToString("Controle TV".getBytes(StandardCharsets.UTF_8)).replace("=", "%3D"), tk = cofre.ler("samsung:" + ip);
            String u = (seguro ? "wss://" + ip + ":8002" : "ws://" + ip + ":8001") + "/api/v2/channels/samsung.remote.control?name=" + n;
            Ws w = new Ws(tk == null || !seguro ? u : u + "&token=" + tk, 4000, seguro ? cofre : null);
            long fim = System.nanoTime() + espera * 1000000L;
            try {
                while (true) {
                    String m = w.receber(Math.max(0, (fim - System.nanoTime()) / 1000000L));
                    if (m == null) throw new Negado((w.aberto() ? "Ninguém permitiu o acesso na TV a tempo. " : "A TV recusou a conexão. ") + SEM_AVISO);
                    JSONObject j = new JSONObject(m); String e = j.optString("event");
                    if (e.equals("ms.channel.connect")) {
                        JSONObject d = j.optJSONObject("data"); String novo = d == null ? "" : d.optString("token");
                        if (novo.matches("\\w+")) cofre.gravar("samsung:" + ip, novo);
                        ws = w; estado = Estado.LIVRE; motivo = ""; return;
                    }
                    if (e.equals("ms.channel.timeOut")) throw new Negado("O pedido venceu sem resposta na TV. " + SEM_AVISO);
                    if (e.equals("ms.channel.unauthorized")) {
                        cofre.gravar("samsung:" + ip, null);
                        throw new Negado("Acesso negado na TV. " + SEM_AVISO);
                    }
                }
            } finally { if (ws != w) w.fechar(); }
        }
        @Override public synchronized void autorizar(String x) throws Exception {
            // Alguns modelos não avisam que usam chave: a porta segura vem primeiro, se existir.
            boolean antes = seguro;
            if (!seguro && Rede.aberta(ip, 8002, 1000)) seguro = true;
            try { conectar(35000); }
            catch (Negado e) { throw e; }
            catch (java.io.IOException e) { if (antes || !seguro) throw e; seguro = false; conectar(35000); }
        }
        @Override public synchronized void enviar(String t) throws Exception {
            if (APPS.containsKey(t)) { if (app("POST", t) == null) throw new java.io.IOException("app não abriu"); return; }
            conectar(5000);
            String k = T.containsKey(t) ? T.get(t) : "KEY_" + t;
            if (t.equals("POWER") && quadro && !Boolean.FALSE.equals(ligada())) { // The Frame: um toque só abre o modo arte; é preciso segurar
                for (int i = 0; i < 40; i++) { tecla("Press", k); Thread.sleep(100); }
                tecla("Release", k);
            } else tecla("Click", k);
        }
        private void tecla(String cmd, String k) throws Exception {
            ws.enviar(new JSONObject().put("method", "ms.remote.control").put("params", new JSONObject().put("Cmd", cmd)
                    .put("DataOfCmd", k).put("Option", "false").put("TypeOfRemote", "SendRemoteKey")).toString());
        }
        /** Modelos antigos não informam PowerState. */
        @Override public Boolean ligada() {
            try {
                String p = new JSONObject(Rede.http("GET", "http://" + ip + ":8001/api/v2/", null, 1500).corpo).getJSONObject("device").optString("PowerState");
                return p.isEmpty() ? null : Boolean.valueOf(p.equals("on"));
            } catch (Exception e) { return null; }
        }
        @Override public void esquecer() { cofre.gravar("samsung:" + ip, null); cofre.gravar("cert:" + ip + ":8002", null); }
        @Override public void fechar() { if (ws != null) ws.fechar(); }
    }

    /** Samsung de 2010 a 2013: protocolo binário na porta 55000, com aceite na TV na primeira vez. */
    static final class Antiga extends Canal {
        static final String HJ = "Samsung de 2014 e 2015 usa comunicação criptografada com PIN mostrado na TV. O app ainda não faz esse pareamento.";
        private final Cofre cofre; private java.net.Socket s;
        Antiga(String ip, Cofre cofre) {
            super("samsungantiga", "Samsung 2010 a 2013", ip, Estado.PRECISA_AUTORIZAR); this.cofre = cofre; marca = "Samsung"; motivo = Samsung.AVISO;
            com(Samsung.T.keySet()); teclas.remove("HOME");
            for (int i = 0; i < 10; i++) teclas.add("" + i);
            if (cofre.ler("antiga:" + ip) != null) { estado = Estado.PROVAVEL; motivo = ""; }
        }
        static Canal sondar(String ip, Cofre cofre) throws Exception {
            if (!Rede.aberta(ip, 55000, 1000)) return null;
            // A Panasonic usa a mesma porta, só que com HTTP.
            try { if (Rede.http("GET", "http://" + ip + ":55000/nrc/ddd.xml", null, 1500).codigo > 0) return null; } catch (java.io.IOException ignorado) {}
            return new Antiga(ip, cofre);
        }
        private static byte[] campo(byte[] b) { byte[] r = new byte[b.length + 2]; r[0] = (byte) b.length; r[1] = (byte) (b.length >> 8); System.arraycopy(b, 0, r, 2, b.length); return r; }
        private static byte[] texto(String t) { return campo(Base64.getEncoder().encode(t.getBytes(StandardCharsets.UTF_8))); }
        private static byte[] junta(byte[]... p) { java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); for (byte[] x : p) o.write(x, 0, x.length); return o.toByteArray(); }
        private void mandar(byte[] carga) throws java.io.IOException { s.getOutputStream().write(junta(new byte[]{0, 0, 0}, campo(carga))); s.getOutputStream().flush(); }
        private int curto(java.io.DataInputStream in) throws java.io.IOException { int a = in.readUnsignedByte(); return a | in.readUnsignedByte() << 8; }
        /** Lê até a TV aceitar (true), ou lança Negado. */
        private void resposta() throws java.io.IOException {
            java.io.DataInputStream in = new java.io.DataInputStream(s.getInputStream());
            while (true) {
                in.readUnsignedByte(); in.readFully(new byte[curto(in)]);
                byte[] r = new byte[curto(in)]; in.readFully(r);
                if (r.length == 0) throw new java.io.IOException("resposta vazia");
                if (r[0] == 0x0a) continue;                                       // esperando alguém aceitar
                if (r[0] == 0x64 && r.length > 2 && r[2] == 0 || r[0] == 0x65) throw new Negado("Acesso negado na TV. Apague o Controle TV na lista de dispositivos dela e peça de novo.");
                return;
            }
        }
        private void conectar(int ms) throws Exception {
            if (s != null && !s.isClosed()) return;
            String id = cofre.ler("id:remoto");
            if (id == null) { id = java.util.UUID.randomUUID().toString(); cofre.gravar("id:remoto", id); }
            s = new java.net.Socket(); boolean ok = false;
            try {
                s.connect(new java.net.InetSocketAddress(ip, 55000), 3000); s.setSoTimeout(ms);
                mandar(apresentar(id)); resposta();
                s.setSoTimeout(4000); cofre.gravar("antiga:" + ip, "sim"); estado = Estado.LIVRE; motivo = ""; ok = true;
            } catch (java.net.SocketTimeoutException e) { throw new Negado("Ninguém permitiu o acesso na TV a tempo."); }
            finally { if (!ok) s.close(); }
        }
        static byte[] apresentar(String id) { return junta(new byte[]{0x64, 0}, texto("Controle TV"), texto(id), texto("Controle TV")); }
        static byte[] tecla(String k) { return junta(new byte[]{0, 0, 0}, texto(k)); }
        @Override public synchronized void autorizar(String x) throws Exception { conectar(35000); }
        @Override public synchronized void enviar(String t) throws Exception {
            byte[] k = tecla(t.equals("POWER") ? "KEY_POWEROFF" : Samsung.T.containsKey(t) ? Samsung.T.get(t) : "KEY_" + t);
            for (int i = 0; ; i++) try { conectar(5000); mandar(k); resposta(); return; }
            catch (java.io.IOException e) { fechar(); if (e instanceof Negado || i == 1) throw e; } // a TV derruba conexão parada
        }
        @Override public void esquecer() { cofre.gravar("antiga:" + ip, null); }
        @Override public void fechar() { if (s != null) try { s.close(); } catch (java.io.IOException ignorado) {} }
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
            if (ws != null && ws.vivo() && botoes != null && botoes.vivo()) return;
            fechar();
            boolean ok = false;
            ws = new Ws((seguro ? "wss://" + ip + ":3001" : "ws://" + ip + ":3000") + "/", 4000, seguro ? cofre : null);
            try {
                JSONArray perm = new JSONArray();
                for (String p : new String[]{"CONTROL_AUDIO", "CONTROL_POWER", "CONTROL_INPUT_TV", "CONTROL_INPUT_MEDIA_PLAYBACK",
                        "CONTROL_INPUT_JOYSTICK", "CONTROL_MOUSE_AND_KEYBOARD", "LAUNCH", "READ_NETWORK_STATE"}) perm.put(p);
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
                if (mac.isEmpty()) try { // só serve para ligar a TV depois
                    JSONObject i = pedir(new JSONObject().put("type", "request").put("uri", "ssap://com.webos.service.connectionmanager/getinfo"), "response", 2000);
                    for (String k : new String[]{"wifiInfo", "wiredInfo"}) if (mac.isEmpty() && i.optJSONObject(k) != null) mac = i.getJSONObject(k).optString("macAddress");
                } catch (Negado ignorado) {}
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
