package br.controletv.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Protocolos HTTP que os fabricantes deixam abertos na rede local. */
public final class Simples {
    private Simples() {}
    static final int MS = 2500;

    static Map<String, String> mapa(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    static void conferir(Rede.Resposta r, String seNegado) throws Exception {
        if (r.codigo == 401 || r.codigo == 403) throw new Canal.Negado(seNegado);
        if (!r.ok()) throw new java.io.IOException("a TV respondeu " + r.codigo);
    }

    // ---------- Roku (External Control Protocol) ----------
    static final class Roku extends Canal {
        static final String LIMITADO = "O Roku está limitando apps de celular. Na TV: Configurações > Sistema > "
                + "Configurações avançadas > Controle por apps móveis > Acesso à rede > Ativado.";
        static final Map<String, String> T = mapa("POWER", "Power", "VOL+", "VolumeUp", "VOL-", "VolumeDown", "MUTE", "VolumeMute",
                "CH+", "ChannelUp", "CH-", "ChannelDown", "UP", "Up", "DOWN", "Down", "LEFT", "Left", "RIGHT", "Right", "OK", "Select",
                "BACK", "Back", "HOME", "Home", "MENU", "Info", "PLAY", "Play", "PAUSE", "Play");

        Roku(String ip, String x) {
            super("roku", "Roku ECP", ip, Estado.PROVAVEL);
            marca = Rede.tag(x, "vendor-name"); if (marca.isEmpty()) marca = "Roku";
            tvNome = Rede.tag(x, "user-device-name"); if (tvNome.isEmpty()) tvNome = Rede.tag(x, "friendly-device-name");
            modelo = Rede.tag(x, "model-name"); mac = Rede.tag(x, "wifi-mac");
            com(T.keySet()); teclas.add("YOUTUBE"); teclas.add("NETFLIX");
            for (int i = 0; i < 10; i++) teclas.add("" + i);
            String modo = Rede.tag(x, "ecp-setting-mode");
            if (modo.equals("limited") || modo.equals("disabled")) { estado = Estado.BLOQUEADO; motivo = LIMITADO; }
        }
        static Canal sondar(String ip) throws Exception {
            Rede.Resposta r = Rede.http("GET", "http://" + ip + ":8060/query/device-info", null, MS);
            return r.ok() && r.corpo.contains("<device-info") ? new Roku(ip, r.corpo) : null;
        }
        @Override public void enviar(String t) throws Exception {
            String c = t.equals("YOUTUBE") ? "launch/837" : t.equals("NETFLIX") ? "launch/12"
                    : "keypress/" + (T.containsKey(t) ? T.get(t) : "Lit_" + t);
            conferir(Rede.http("POST", "http://" + ip + ":8060/" + c, "", MS), LIMITADO);
        }
    }

    // ---------- Philips (JointSpace) ----------
    static final class Philips extends Canal {
        static final Map<String, String> T = mapa("POWER", "Standby", "VOL+", "VolumeUp", "VOL-", "VolumeDown", "MUTE", "Mute",
                "CH+", "ChannelStepUp", "CH-", "ChannelStepDown", "UP", "CursorUp", "DOWN", "CursorDown", "LEFT", "CursorLeft",
                "RIGHT", "CursorRight", "OK", "Confirm", "BACK", "Back", "HOME", "Home", "MENU", "Options", "INPUT", "Source",
                "PLAY", "Play", "PAUSE", "Pause", "STOP", "Stop");
        static final String PIN = "Este modelo Philips só aceita comandos depois de digitar um PIN que aparece na TV.";
        final int v;
        Philips(String ip, int v) {
            super("philips", "Philips JointSpace v" + v, ip, Estado.PROVAVEL);
            this.v = v; marca = "Philips"; com(T.keySet());
            for (int i = 0; i < 10; i++) teclas.add("" + i);
        }
        static Canal sondar(String ip) throws Exception {
            for (int v : new int[]{1, 5, 6}) {
                Rede.Resposta r = Rede.http("GET", "http://" + ip + ":1925/" + v + "/system", null, MS);
                if (!r.ok() || !r.corpo.trim().startsWith("{")) continue;
                Philips p = new Philips(ip, v);
                JSONObject j = new JSONObject(r.corpo);
                p.tvNome = j.optString("name"); p.modelo = j.optString("model");
                if (r.corpo.contains("digest_auth")) { p.estado = Estado.BLOQUEADO; p.motivo = PIN; }
                return p;
            }
            return null;
        }
        @Override public void enviar(String t) throws Exception {
            String k = T.containsKey(t) ? T.get(t) : "Digit" + t;
            conferir(Rede.http("POST", "http://" + ip + ":1925/" + v + "/input/key", new JSONObject().put("key", k).toString(), MS,
                    "Content-Type", "application/json"), PIN);
        }
    }

    // ---------- Panasonic Viera ----------
    static final class Viera extends Canal {
        static final Map<String, String> T = mapa("POWER", "POWER", "VOL+", "VOLUP", "VOL-", "VOLDOWN", "MUTE", "MUTE", "CH+", "CH_UP",
                "CH-", "CH_DOWN", "UP", "UP", "DOWN", "DOWN", "LEFT", "LEFT", "RIGHT", "RIGHT", "OK", "ENTER", "BACK", "RETURN",
                "HOME", "HOME", "MENU", "MENU", "INPUT", "CHG_INPUT", "PLAY", "PLAY", "PAUSE", "PAUSE", "STOP", "STOP");
        static final String PIN = "Este modelo Panasonic exige um PIN mostrado na TV (comunicação criptografada).";
        Viera(String ip) {
            super("viera", "Panasonic Viera", ip, Estado.PROVAVEL); marca = "Panasonic"; com(T.keySet());
            for (int i = 0; i < 10; i++) teclas.add("" + i);
        }
        static Canal sondar(String ip) throws Exception {
            Rede.Resposta r = Rede.http("GET", "http://" + ip + ":55000/nrc/ddd.xml", null, MS);
            if (!r.ok() || !r.corpo.contains("panasonic")) return null;
            Viera c = new Viera(ip);
            c.tvNome = Rede.tag(r.corpo, "friendlyName"); c.modelo = Rede.tag(r.corpo, "modelNumber");
            Rede.Resposta s = Rede.http("GET", "http://" + ip + ":55000/nrc/sdd_0.xml", null, MS);
            if (s.corpo.contains("X_GetEncryptSessionId")) { c.estado = Estado.BLOQUEADO; c.motivo = PIN; }
            return c;
        }
        @Override public void enviar(String t) throws Exception {
            String k = "NRC_" + (T.containsKey(t) ? T.get(t) : "D" + t) + "-ONOFF";
            conferir(soap("http://" + ip + ":55000/nrc/control_0", "urn:panasonic-com:service:p00NetworkControl:1", "X_SendKey",
                    "<X_KeyEvent>" + k + "</X_KeyEvent>"), PIN);
        }
    }

    static Rede.Resposta soap(String url, String servico, String acao, String args) throws Exception {
        return Rede.http("POST", url, "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + acao + " xmlns:u=\"" + servico + "\">" + args
                + "</u:" + acao + "></s:Body></s:Envelope>", MS,
                "Content-Type", "text/xml; charset=\"utf-8\"", "SOAPAction", "\"" + servico + "#" + acao + "\"");
    }

    // ---------- Sony Bravia ----------
    static final class Bravia extends Canal {
        static final Map<String, String> T = mapa("POWER", "TvPower", "VOL+", "VolumeUp", "VOL-", "VolumeDown", "MUTE", "Mute",
                "CH+", "ChannelUp", "CH-", "ChannelDown", "UP", "Up", "DOWN", "Down", "LEFT", "Left", "RIGHT", "Right", "OK", "Confirm",
                "BACK", "Return", "HOME", "Home", "MENU", "Options", "INPUT", "Input", "PLAY", "Play", "PAUSE", "Pause", "STOP", "Stop",
                "NETFLIX", "Netflix");
        static final String PSK = "A Sony exige uma chave. Na TV: Rede > Configuração de rede doméstica > Controle de IP > "
                + "Chave pré-compartilhada. Crie a chave uma vez e digite aqui; depois não precisa mais mexer na TV.";
        final Map<String, String> ircc = new LinkedHashMap<>();
        final Cofre cofre;
        Bravia(String ip, Cofre cofre) { super("bravia", "Sony IRCC-IP", ip, Estado.PRECISA_AUTORIZAR); this.cofre = cofre; marca = "Sony"; motivo = PSK; }

        private static Rede.Resposta rpc(String ip, String serv, String metodo, String psk) throws Exception {
            String b = new JSONObject().put("method", metodo).put("params", new JSONArray()).put("id", 1).put("version", "1.0").toString();
            String u = "http://" + ip + "/sony/" + serv;
            return psk == null ? Rede.http("POST", u, b, MS, "Content-Type", "application/json")
                    : Rede.http("POST", u, b, MS, "Content-Type", "application/json", "X-Auth-PSK", psk);
        }
        static Canal sondar(String ip, Cofre cofre) throws Exception {
            Rede.Resposta r = rpc(ip, "system", "getRemoteControllerInfo", null);
            if (!r.ok() || !r.corpo.contains("\"result\"")) return null;
            Bravia c = new Bravia(ip, cofre);
            JSONArray l = new JSONObject(r.corpo).getJSONArray("result").getJSONArray(1);
            Map<String, String> cod = new LinkedHashMap<>();
            for (int i = 0; i < l.length(); i++) cod.put(l.getJSONObject(i).getString("name"), l.getJSONObject(i).getString("value"));
            if (!cod.containsKey("TvPower") && cod.containsKey("PowerOff")) cod.put("TvPower", cod.get("PowerOff"));
            for (Map.Entry<String, String> e : T.entrySet()) if (cod.containsKey(e.getValue())) c.ircc.put(e.getKey(), cod.get(e.getValue()));
            for (int i = 0; i < 10; i++) if (cod.containsKey("Num" + i)) c.ircc.put("" + i, cod.get("Num" + i));
            c.com(c.ircc.keySet());
            c.testar(cofre.ler("psk:" + ip));
            return c;
        }
        /** Ler o volume exige a mesma permissão das teclas, sem mudar nada na TV. */
        private boolean testar(String psk) throws Exception {
            Rede.Resposta r = rpc(ip, "audio", "getVolumeInformation", psk);
            if (!r.ok() || !r.corpo.contains("\"result\"")) return false;
            try { mac = new JSONObject(rpc(ip, "system", "getSystemInformation", psk).corpo).getJSONArray("result").getJSONObject(0).optString("macAddr"); }
            catch (Exception ignorado) {} // só serve para ligar a TV depois
            estado = Estado.LIVRE; motivo = ""; return true;
        }
        @Override public Boolean ligada() {
            try { String r = rpc(ip, "system", "getPowerStatus", cofre.ler("psk:" + ip)).corpo; return r.contains("\"active\"") ? Boolean.TRUE : r.contains("\"standby\"") ? Boolean.FALSE : null; }
            catch (Exception e) { return null; }
        }
        @Override public void autorizar(String psk) throws Exception {
            if (psk == null || psk.isEmpty() || psk.matches(".*[\\r\\n].*") || !testar(psk)) throw new Negado("A TV não aceitou essa chave.");
            cofre.gravar("psk:" + ip, psk);
        }
        @Override public void enviar(String t) throws Exception {
            String psk = cofre.ler("psk:" + ip), s = "urn:schemas-sony-com:service:IRCC:1";
            conferir(Rede.http("POST", "http://" + ip + "/sony/ircc", "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                    + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:X_SendIRCC xmlns:u=\"" + s + "\"><IRCCCode>"
                    + ircc.get(t) + "</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>", MS, "Content-Type", "text/xml; charset=UTF-8",
                    "SOAPACTION", "\"" + s + "#X_SendIRCC\"", "X-Auth-PSK", psk == null ? "" : psk), PSK);
        }
    }

    // ---------- DLNA / UPnP: volume e reprodução em quase qualquer marca ----------
    static final class Dlna extends Canal {
        static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1", AV = "urn:schemas-upnp-org:service:AVTransport:1";
        final String rc, av;
        Dlna(String ip, String rc, String av) { super("dlna", "DLNA / UPnP", ip, Estado.PROVAVEL); this.rc = rc; this.av = av; }

        static Canal sondar(String ip, String local) throws Exception {
            Rede.Resposta r = Rede.http("GET", local, null, MS);
            if (!r.ok() || !r.corpo.contains("MediaRenderer")) return null;
            String rc = controle(ip, local, r.corpo, "RenderingControl:1"), av = controle(ip, local, r.corpo, "AVTransport:1");
            if (rc == null) return null;
            Dlna c = new Dlna(ip, rc, av);
            c.tvNome = Rede.tag(r.corpo, "friendlyName"); c.marca = Rede.tag(r.corpo, "manufacturer"); c.modelo = Rede.tag(r.corpo, "modelName");
            try {
                c.volume(); c.estado = Estado.LIVRE;
                java.util.Collections.addAll(c.teclas, "VOL+", "VOL-", "MUTE");
                if (av != null) java.util.Collections.addAll(c.teclas, "PLAY", "PAUSE", "STOP");
            } catch (Exception e) {
                c.estado = Estado.BLOQUEADO; c.motivo = "A TV anuncia DLNA, mas recusou a leitura do volume (" + e.getMessage() + ").";
            }
            return c;
        }
        static String controle(String ip, String base, String xml, String serv) throws Exception {
            Matcher m = Pattern.compile("<service>(.*?)</service>", Pattern.DOTALL).matcher(xml);
            while (m.find()) if (m.group(1).contains(serv)) {
                java.net.URL u = new java.net.URL(new java.net.URL(base), Rede.tag(m.group(1), "controlURL"));
                return u.getProtocol().equals("http") && u.getHost().equals(ip) ? u.toString() : null;
            }
            return null;
        }
        private static final String RECUSA = "A TV recusou comandos DLNA deste celular.";
        private String rc(String acao, String args) throws Exception {
            Rede.Resposta r = soap(rc, RC, acao, "<InstanceID>0</InstanceID><Channel>Master</Channel>" + args);
            conferir(r, RECUSA); return r.corpo;
        }
        int volume() throws Exception { return Integer.parseInt(Rede.tag(rc("GetVolume", ""), "CurrentVolume")); }
        @Override public void enviar(String t) throws Exception {
            if (t.startsWith("VOL")) {
                int v = Math.max(0, Math.min(100, volume() + (t.equals("VOL+") ? 2 : -2)));
                rc("SetVolume", "<DesiredVolume>" + v + "</DesiredVolume>");
            } else if (t.equals("MUTE")) {
                String m = Rede.tag(rc("GetMute", ""), "CurrentMute");
                rc("SetMute", "<DesiredMute>" + (m.equals("1") || m.equalsIgnoreCase("true") ? 0 : 1) + "</DesiredMute>");
            } else {
                String a = t.equals("PLAY") ? "Play" : t.equals("PAUSE") ? "Pause" : "Stop";
                conferir(soap(av, AV, a, "<InstanceID>0</InstanceID>" + (a.equals("Play") ? "<Speed>1</Speed>" : "")), RECUSA);
            }
        }
    }

    // ---------- DIAL: abre YouTube e Netflix ----------
    static final class Dial extends Canal {
        final String base;
        Dial(String ip, String base) { super("dial", "DIAL (abrir apps)", ip, Estado.PROVAVEL); this.base = base; }
        static Canal sondar(String ip, String local) throws Exception {
            Rede.Resposta r = Rede.http("GET", local, null, MS);
            if (!r.ok() || r.appUrl == null) return null;
            java.net.URL u = new java.net.URL(r.appUrl);
            if (!u.getProtocol().equals("http") || !u.getHost().equals(ip)) return null;
            Dial c = new Dial(ip, r.appUrl.endsWith("/") ? r.appUrl : r.appUrl + "/");
            c.tvNome = Rede.tag(r.corpo, "friendlyName"); c.marca = Rede.tag(r.corpo, "manufacturer"); c.modelo = Rede.tag(r.corpo, "modelName");
            for (String a : new String[]{"YouTube", "Netflix"}) try {
                if (Rede.http("GET", c.base + a, null, MS).ok()) c.teclas.add(a.toUpperCase(java.util.Locale.ROOT));
            } catch (java.io.IOException ignorado) {}
            return c.teclas.isEmpty() ? null : c;
        }
        @Override public void enviar(String t) throws Exception {
            conferir(Rede.http("POST", base + (t.equals("YOUTUBE") ? "YouTube" : "Netflix"), "", MS, "Content-Type", "text/plain; charset=utf-8"),
                    "A TV não deixa este celular abrir apps.");
        }
    }
}
