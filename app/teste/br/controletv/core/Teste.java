package br.controletv.core;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.*;

/** TVs simuladas em 127.0.0.x. Provam o protocolo como implementado aqui, não o comportamento de TVs reais. */
public class Teste {
    static final List<String> log = Collections.synchronizedList(new ArrayList<>());
    static int falhas = 0;
    static void ok(String n, boolean b) { System.out.println((b ? "ok     " : "FALHOU ") + n); if (!b) falhas++; }
    static boolean viu(String s) throws Exception { for (int i = 0; i < 20; i++) { if (log.contains(s)) return true; Thread.sleep(50); } return false; }

    interface Rota { String[] r(String metodo, String caminho, String corpo, Map<String, List<String>> cab); }
    static void http(String ip, int porta, Rota r) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress(ip, porta), 0);
        s.setExecutor(Executors.newCachedThreadPool(x -> { Thread t = new Thread(x); t.setDaemon(true); return t; }));
        s.createContext("/", e -> {
            String c = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String[] a = r.r(e.getRequestMethod(), e.getRequestURI().toString(), c, e.getRequestHeaders());
            if (a == null) a = new String[]{"404", ""};
            if (a.length > 2) e.getResponseHeaders().set("Application-URL", a[2]);
            byte[] b = a[1].getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(Integer.parseInt(a[0]), b.length == 0 ? -1 : b.length);
            if (b.length > 0) e.getResponseBody().write(b);
            e.close();
        });
        s.start();
    }
    static void ssdp(String ip, String loc) throws Exception {
        DatagramSocket s = new DatagramSocket(1900, InetAddress.getByName(ip));
        Thread t = new Thread(() -> { try { while (true) {
            DatagramPacket p = new DatagramPacket(new byte[2048], 2048); s.receive(p);
            byte[] b = ("HTTP/1.1 200 OK\r\nLocation: " + loc + "\r\n\r\n").getBytes();
            s.send(new DatagramPacket(b, b.length, p.getSocketAddress()));
        } } catch (Exception e) {} }); t.setDaemon(true); t.start();
    }
    static final List<ServerSocket> abertas = new ArrayList<>(); // guarda a referência: sem ela o Java fecha a porta
    static void muda(String ip, int porta) throws Exception { abertas.add(new ServerSocket(porta, 50, InetAddress.getByName(ip))); }
    static SSLServerSocketFactory fab;
    static void aceitar(ServerSocket ss, java.util.function.Consumer<Socket> f) {
        Thread t = new Thread(() -> { while (true) try { Socket s = ss.accept(); Thread x = new Thread(() -> { try { f.accept(s); } catch (Throwable e) {} }); x.setDaemon(true); x.start(); } catch (IOException e) {} });
        t.setDaemon(true); t.start();
    }
    interface Sala { String r(String caminho, String msg); }
    /** Servidor WebSocket; msg null = acabou de abrir. */
    static void ws(String ip, int porta, boolean tls, Sala sala) throws Exception {
        ServerSocket ss = tls ? fab.createServerSocket(porta, 50, InetAddress.getByName(ip)) : new ServerSocket(porta, 50, InetAddress.getByName(ip));
        aceitar(ss, s -> { try {
            DataInputStream in = new DataInputStream(s.getInputStream()); OutputStream o = s.getOutputStream();
            StringBuilder h = new StringBuilder(); while (h.indexOf("\r\n\r\n") < 0) h.append((char) in.readUnsignedByte());
            String cam = h.toString().split(" ")[1];
            if (!h.toString().contains("Sec-WebSocket-Key")) { // GET comum na mesma porta
                String b = sala.r(cam, "HTTP"); o.write(("HTTP/1.1 200 OK\r\nContent-Length: " + b.length() + "\r\nConnection: close\r\n\r\n" + b).getBytes()); s.close(); return; }
            o.write("HTTP/1.1 101 X\r\n\r\n".getBytes());
            o.write(new byte[]{(byte) 0x89, 1, 'x'}); // ping
            mandar(o, sala.r(cam, null));
            while (true) {
                int a = in.readUnsignedByte(), n = in.readUnsignedByte() & 127; if (n == 126) n = in.readUnsignedShort();
                byte[] m = new byte[4], d = new byte[n]; in.readFully(m); in.readFully(d);
                for (int i = 0; i < n; i++) d[i] ^= m[i & 3];
                if ((a & 15) == 10) { log.add("pong"); continue; }
                if ((a & 15) == 9) { o.write(new byte[]{(byte) 0x8a, 1, d[0]}); continue; }
                mandar(o, sala.r(cam, new String(d, StandardCharsets.UTF_8)));
            }
        } catch (Exception e) {} });
    }
    static void mandar(OutputStream o, String m) throws IOException {
        if (m == null) return; byte[] b = m.getBytes(); ByteArrayOutputStream x = new ByteArrayOutputStream();
        x.write(0x81); if (b.length < 126) x.write(b.length); else { x.write(126); x.write(b.length >> 8); x.write(b.length); } x.write(b); o.write(x.toByteArray()); o.flush();
    }
    static final double[] vol = {0.5}; static final boolean[] mudo = {false};
    static void cast(String ip) throws Exception {
        aceitar(fab.createServerSocket(8009, 50, InetAddress.getByName(ip)), s -> { try {
            DataInputStream in = new DataInputStream(s.getInputStream()); DataOutputStream o = new DataOutputStream(s.getOutputStream());
            while (true) { byte[] b = new byte[in.readInt()]; in.readFully(b); JSONObject j = new JSONObject(Cast.carga(b));
                if (j.getString("type").equals("CONNECT")) continue;
                if (j.getString("type").equals("SET_VOLUME")) { JSONObject v = j.getJSONObject("volume"); vol[0] = v.optDouble("level", vol[0]); mudo[0] = v.optBoolean("muted", mudo[0]); }
                byte[] r = Cast.montar(Cast.REC, "{\"type\":\"RECEIVER_STATUS\",\"requestId\":" + j.getInt("requestId") + ",\"status\":{\"volume\":{\"controlType\":\"attenuation\",\"level\":" + vol[0] + ",\"muted\":" + mudo[0] + "}}}");
                o.writeInt(r.length); o.write(r); o.flush(); }
        } catch (Exception e) {} });
    }
    static String estado(Motor.Tv t, String id) { if (t != null) for (Canal c : t.canais) if (c.id.equals(id)) return c.estado.name(); return "-"; }

    public static void main(String[] a) throws Exception {
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8"));
        KeyStore ks = KeyStore.getInstance("PKCS12"); ks.load(new FileInputStream(a[0]), "simula".toCharArray());
        KeyManagerFactory k = KeyManagerFactory.getInstance("SunX509"); k.init(ks, "simula".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS"); ctx.init(k.getKeyManagers(), null, null); fab = ctx.getServerSocketFactory();

        http("127.0.0.10", 8060, (m, c, b, h) -> { log.add("10 " + m + " " + c); return new String[]{"200", c.contains("device-info") ? "<device-info><vendor-name>TCL</vendor-name><user-device-name>Sala &amp; Bar</user-device-name><wifi-mac>aa:bb:cc:dd:ee:ff</wifi-mac></device-info>" : ""}; });
        http("127.0.0.11", 8060, (m, c, b, h) -> { log.add("11 " + m + " " + c); return m.equals("GET") ? new String[]{"200", "<device-info><vendor-name>TCL</vendor-name></device-info>"} : new String[]{"403", ""}; });
        http("127.0.0.12", 1925, (m, c, b, h) -> { log.add("12 " + c + " " + b); return c.startsWith("/1/") ? new String[]{"200", "{\"name\":\"Phil\",\"model\":\"42PFL\"}"} : null; });
        http("127.0.0.13", 1925, (m, c, b, h) -> { log.add("13 " + c); return c.equals("/6/system") ? new String[]{"200", "{\"featuring\":{\"systemfeatures\":{\"pairing_type\":\"digest_auth_pairing\"}}}"} : null; });
        for (int n : new int[]{14, 15}) http("127.0.0." + n, 55000, (m, c, b, h) -> { if (m.equals("POST")) log.add(n + (b.contains("NRC_VOLUP-ONOFF") ? " vol" : " outro") + h.get("Soapaction"));
            return new String[]{"200", c.contains("ddd") ? "<r><manufacturer>Panasonic</manufacturer>urn:panasonic-com</r>" : n == 15 ? "<x>X_GetEncryptSessionId</x>" : "<x/>"}; });
        // Sony com chave
        http("127.0.0.16", 80, (m, c, b, h) -> { boolean p = Objects.equals(h.get("X-auth-psk"), Arrays.asList("0000"));
            if (b.contains("getRemoteControllerInfo")) return new String[]{"200", "{\"result\":[{},[{\"name\":\"VolumeUp\",\"value\":\"AAAB\"},{\"name\":\"PowerOff\",\"value\":\"AAAC\"}]],\"id\":1}"};
            if (!p) return new String[]{"403", "{\"error\":[403,\"Forbidden\"]}"};
            if (c.equals("/sony/ircc")) log.add("16 " + b.contains("<IRCCCode>AAAB<"));
            return new String[]{"200", "{\"result\":[[]],\"id\":1}"}; });
        muda("127.0.0.16", 8009); // porta que a varredura conhece, mas muda
        // Samsung nova (com chave) que também oferece DLNA e DIAL
        final int[] v = {20}; final boolean[] mu = {false};
        http("127.0.0.17", 9197, (m, c, b, h) -> {
            if (c.equals("/dmr")) return new String[]{"200", "<root><deviceType>MediaRenderer:1</deviceType><friendlyName>Quarto</friendlyName><manufacturer>Samsung Electronics</manufacturer><serviceList><service><serviceType>urn:x:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service><service><serviceType>urn:x:AVTransport:1</serviceType><controlURL>/av</controlURL></service></serviceList></root>", "http://127.0.0.17:9197/ws/app/"};
            if (c.startsWith("/ws/app/")) { log.add("17 " + m + " " + c); return new String[]{c.endsWith("YouTube") ? "200" : "404", "<a/>"}; }
            if (b.contains("u:SetVolume")) v[0] = Integer.parseInt(Rede.tag(b, "DesiredVolume"));
            if (b.contains("u:SetMute")) mu[0] = Rede.tag(b, "DesiredMute").equals("1");
            if (b.contains("u:Play")) log.add("17 play");
            return new String[]{"200", "<r><CurrentVolume>" + v[0] + "</CurrentVolume><CurrentMute>" + (mu[0] ? 1 : 0) + "</CurrentMute></r>"}; });
        ssdp("127.0.0.17", "http://127.0.0.17:9197/dmr");
        http("127.0.0.17", 8001, (m, c, b, h) -> new String[]{"200", "{\"device\":{\"TokenAuthSupport\":\"true\",\"modelName\":\"QN55\",\"name\":\"Quarto\",\"wifiMac\":\"11:22:33:44:55:66\"}}"});
        ws("127.0.0.17", 8002, true, (c, m) -> { log.add("17 ws " + (c.contains("token=777") ? "com chave" : "sem chave")); if (m != null) { log.add("17 " + new JSONObject(m).getJSONObject("params").getString("DataOfCmd")); return null; }
            return "{\"event\":\"ms.channel.connect\",\"data\":{\"token\":\"777\"}}"; });
        // Samsung sem chave, e uma que nega
        for (int n : new int[]{18, 19}) ws("127.0.0." + n, 8001, false, (c, m) -> { if ("HTTP".equals(m)) return "{\"device\":{\"modelName\":\"UN\"}}";
            if (m != null) { log.add(n + " " + new JSONObject(m).getJSONObject("params").getString("DataOfCmd")); return null; }
            return n == 18 ? "{\"event\":\"ms.channel.connect\",\"data\":{}}" : "{\"event\":\"ms.channel.unauthorized\"}"; });
        // Samsung que nega na porta comum e aceita na segura, sem avisar que usa chave
        ws("127.0.0.22", 8001, false, (c, m) -> "HTTP".equals(m) ? "{\"device\":{\"modelName\":\"QA\",\"wifiMac\":\"22:22:22:22:22:22\"}}" : m == null ? "{\"event\":\"ms.channel.unauthorized\"}" : null);
        for (int n : new int[]{22, 24}) ws("127.0.0." + n, 8002, true, (c, m) -> { if (m != null) { log.add(n + " " + new JSONObject(m).getJSONObject("params").getString("DataOfCmd")); return null; }
            log.add(n + (c.contains("token=55") ? " com chave" : " sem chave")); return "{\"event\":\"ms.channel.connect\",\"data\":{\"token\":55}}"; });
        // a mesma TV, depois que o roteador trocou o IP
        ws("127.0.0.24", 8001, false, (c, m) -> "HTTP".equals(m) ? "{\"device\":{\"TokenAuthSupport\":\"true\",\"modelName\":\"QA\",\"wifiMac\":\"22:22:22:22:22:22\"}}" : null);
        // Samsung 2010 a 2013
        abertas.add(new ServerSocket(55000, 50, InetAddress.getByName("127.0.0.23")));
        aceitar(abertas.get(abertas.size() - 1), s -> { try { DataInputStream in = new DataInputStream(s.getInputStream()); boolean dentro = false;
            while (true) { if (in.readUnsignedByte() != 0) { s.close(); return; } in.readFully(new byte[in.readUnsignedByte() | in.readUnsignedByte() << 8]);
                byte[] b = new byte[in.readUnsignedByte() | in.readUnsignedByte() << 8]; in.readFully(b); OutputStream o = s.getOutputStream(); byte[] cab = {0, 2, 0, 't', 'v'};
                if (b[0] == 0x64) { log.add("23 pedido"); o.write(cab); o.write(new byte[]{2, 0, 0x0a, 0}); o.write(cab); o.write(new byte[]{4, 0, 0x64, 0, 1, 0}); dentro = true; }
                else if (dentro) { log.add("23 " + new String(Base64.getDecoder().decode(Arrays.copyOfRange(b, 5, b.length)))); o.write(cab); o.write(new byte[]{4, 0, 0, 0, 0, 0}); }
                if (log.contains("23 KEY_MUTE") && !log.contains("23 caiu")) { log.add("23 caiu"); s.close(); return; } }
        } catch (Exception e) {} });
        // Samsung que informa o estado; a 26 é The Frame (só desliga segurando) e a 27 ignora o comando
        for (int n : new int[]{25, 26, 27}) {
            final boolean[] on = {true}; final int[] seg = {0};
            ws("127.0.0." + n, 8001, false, (c, m) -> { if ("HTTP".equals(m)) return "{\"device\":{\"modelName\":\"QN\",\"PowerState\":\"" + (on[0] ? "on" : "standby") + "\",\"FrameTVSupport\":\"" + (n == 26) + "\"}}";
                if (m == null) return "{\"event\":\"ms.channel.connect\",\"data\":{}}";
                JSONObject p = new JSONObject(m).getJSONObject("params"); String cmd = p.getString("Cmd");
                if (cmd.equals("Press")) seg[0]++; else if (n == 25 || n == 26 && (cmd.equals("Release") && seg[0] > 30 || !on[0])) on[0] = !on[0];
                return null; });
        }
        // LG
        ws("127.0.0.20", 3000, false, (c, m) -> { if (m == null) return null; if (c.equals("/bt")) { log.add("20 " + m.replace("\n", "|")); return null; }
            JSONObject j = new JSONObject(m); if (j.getString("type").equals("register")) { log.add("20 registro " + j.getJSONObject("payload").optString("client-key", "novo")); return "{\"type\":\"registered\",\"id\":\"" + j.getString("id") + "\",\"payload\":{\"client-key\":\"abc\"}}"; }
            log.add("20 " + j.getString("uri")); return "{\"type\":\"response\",\"id\":\"" + j.getString("id") + "\",\"payload\":{\"socketPath\":\"ws://127.0.0.20:3000/bt\"}}"; });
        cast("127.0.0.21"); muda("127.0.0.21", 6466);
        http("127.0.0.21", 8008, (m, c, b, h) -> new String[]{"200", "{\"name\":\"Google TV\"}"});

        Map<String, String> mem = new ConcurrentHashMap<>();
        Cofre cofre = new Cofre() { public String ler(String c) { return mem.get(c); } public void gravar(String c, String x) { if (x == null) mem.remove(c); else mem.put(c, x); } };
        List<String> achadas = Collections.synchronizedList(new ArrayList<>());
        Motor.Ouvinte ouv = new Motor.Ouvinte() { public void tv(String j) { achadas.add(new JSONObject(j).getString("ip")); } public void progresso(String t) {} };
        List<int[]> ir = new ArrayList<>();
        Motor mt = new Motor(cofre, ouv, null);
        List<String> ips = new ArrayList<>(); for (int i = 1; i < 255; i++) ips.add("127.0.0." + i);
        long t0 = System.nanoTime(); mt.procurar(ips);
        System.out.println("busca: " + (System.nanoTime() - t0) / 1000000 + " ms " + new TreeSet<>(achadas));
        ok("acha as 18 TVs", new HashSet<>(achadas).size() == 18 && achadas.size() == 18);
        ok("procurar não abre aviso em Samsung nem LG", log.stream().noneMatch(x -> x.contains(" ws ") || x.contains("registro")));

        ok("Roku: tecla", mt.enviar("127.0.0.10", "VOL+").getBoolean("ok") && viu("10 POST /keypress/VolumeUp"));
        ok("Roku: nome", new JSONObject(mt.estado("127.0.0.10")).getString("nome").equals("Sala & Bar"));
        ok("Roku: YouTube", mt.enviar("127.0.0.10", "YOUTUBE").getBoolean("ok") && viu("10 POST /launch/837"));
        JSONObject r = mt.enviar("127.0.0.11", "VOL+");
        ok("Roku limitado explica", !r.getBoolean("ok") && r.getString("msg").contains("Controle por apps"));
        ok("Philips v1", mt.enviar("127.0.0.12", "OK").getBoolean("ok") && viu("12 /1/input/key {\"key\":\"Confirm\"}"));
        ok("Philips com PIN não é comandada", !mt.enviar("127.0.0.13", "OK").getBoolean("ok") && log.stream().noneMatch(x -> x.startsWith("13") && x.contains("input")));
        ok("Viera antiga", mt.enviar("127.0.0.14", "VOL+").getBoolean("ok") && log.stream().anyMatch(x -> x.startsWith("14 vol") && x.contains("X_SendKey")));
        ok("Viera nova não é comandada", !mt.enviar("127.0.0.15", "VOL+").getBoolean("ok") && log.stream().noneMatch(x -> x.startsWith("15 ")));
        ok("Sony sem chave", !mt.enviar("127.0.0.16", "VOL+").getBoolean("ok"));
        ok("Sony chave errada", !mt.autorizar("127.0.0.16", "bravia", "9").getBoolean("ok"));
        ok("Sony com chave", mt.autorizar("127.0.0.16", "bravia", "0000").getBoolean("ok") && mt.enviar("127.0.0.16", "VOL+").getBoolean("ok") && viu("16 true"));

        r = mt.enviar("127.0.0.17", "VOL+");
        ok("Samsung nova: volume por DLNA sem aviso", r.getString("via").startsWith("DLNA") && v[0] == 22 && log.stream().noneMatch(x -> x.startsWith("17 ws")));
        ok("Samsung nova: mudo por DLNA", mt.enviar("127.0.0.17", "MUTE").getBoolean("ok") && mu[0]);
        ok("Samsung nova: play por DLNA", mt.enviar("127.0.0.17", "PLAY").getBoolean("ok") && viu("17 play"));
        ok("Samsung nova: YouTube por DIAL", mt.enviar("127.0.0.17", "YOUTUBE").getBoolean("ok") && viu("17 POST /ws/app/YouTube"));
        ok("Samsung nova: seta não dispara aviso sozinha", !mt.enviar("127.0.0.17", "UP").getBoolean("ok") && log.stream().noneMatch(x -> x.startsWith("17 ws")));
        r = mt.enviar("127.0.0.17", "POWER");
        ok("desligar sem autorização explica em vez de fingir", !r.getBoolean("ok") && r.getString("msg").contains("autorizar") && !new JSONObject(mt.estado("127.0.0.17")).getJSONArray("teclas").toList().contains("POWER"));
        ok("Samsung nova: autoriza uma vez", mt.autorizar("127.0.0.17", "samsung", "").getBoolean("ok") && mt.enviar("127.0.0.17", "UP").getBoolean("ok") && viu("17 KEY_UP"));
        ok("responde ping", viu("pong"));
        Motor outro = new Motor(cofre, ouv, null); outro.examinar("127.0.0.17", Collections.emptySet());
        ok("Samsung nova: chave vale após reabrir", outro.enviar("127.0.0.17", "UP").getBoolean("ok") && viu("17 ws com chave"));
        cofre.gravar("cert:11:22:33:44:55:66:8002", "outro"); outro = new Motor(cofre, ouv, null); outro.examinar("127.0.0.17", Collections.emptySet());
        ok("certificado trocado é recusado", outro.enviar("127.0.0.17", "UP").getString("msg").contains("certificado"));
        ok("Samsung sem chave", mt.enviar("127.0.0.18", "HOME").getBoolean("ok") && viu("18 KEY_HOME"));
        ok("Samsung que nega", mt.enviar("127.0.0.19", "HOME").getString("msg").contains("Acesso negado"));
        ok("Samsung: porta comum nega, segura aceita", !mt.enviar("127.0.0.22", "UP").getBoolean("ok") && mt.autorizar("127.0.0.22", "samsung", "").getBoolean("ok")
                && mt.enviar("127.0.0.22", "LEFT").getBoolean("ok") && viu("22 KEY_LEFT"));
        Motor ipNovo = new Motor(cofre, ouv, null); ipNovo.examinar("127.0.0.24", Collections.emptySet());
        ok("Samsung: trocar de IP não pede autorização", ipNovo.enviar("127.0.0.24", "DOWN").getBoolean("ok") && viu("24 com chave") && !log.contains("24 sem chave"));
        ipNovo.esquecer("127.0.0.24"); ipNovo.examinar("127.0.0.24", Collections.emptySet());
        ok("Samsung: esquecer apaga a chave", ipNovo.estado("127.0.0.24").contains("PRECISA_AUTORIZAR"));
        ok("Samsung antiga: procurar não abre aviso", !log.contains("23 pedido") && !mt.enviar("127.0.0.23", "UP").getBoolean("ok"));
        ok("Samsung antiga: autoriza e comanda", mt.autorizar("127.0.0.23", "samsungantiga", "").getBoolean("ok") && mt.enviar("127.0.0.23", "UP").getBoolean("ok") && viu("23 KEY_UP"));
        ok("Samsung antiga: desliga com KEY_POWEROFF", mt.enviar("127.0.0.23", "POWER").getBoolean("ok") && viu("23 KEY_POWEROFF"));
        ok("Samsung: desliga e confere", mt.enviar("127.0.0.25", "POWER").getString("msg").equals("TV desligada."));
        ok("Samsung: liga da espera", mt.enviar("127.0.0.25", "POWER").getString("msg").equals("TV ligada."));
        ok("The Frame: desliga segurando", mt.enviar("127.0.0.26", "POWER").getString("msg").equals("TV desligada."));
        ok("The Frame: liga com um toque", mt.enviar("127.0.0.26", "POWER").getString("msg").equals("TV ligada."));
        ok("avisa quando a TV não desliga", mt.enviar("127.0.0.27", "POWER").getString("msg").contains("continua ligada"));
        // TV desligada: some da busca, é lembrada, acorda com Wake-on-LAN e volta sozinha
        cofre.gravar("tvs", "{\"127.0.0.40\":{\"nome\":\"Cozinha\",\"mac\":\"aa:aa:aa:aa:aa:aa\"}}"); cofre.gravar("mac:127.0.0.40", "aa:aa:aa:aa:aa:aa"); cofre.gravar("mac:127.0.0.41", "aa:aa:aa:aa:aa:bb"); mem.put("tvs", mem.get("tvs").replaceFirst("\\{", "{\"127.0.0.17\":{\"mac\":\"11:22:33:44:55:66\"},"));
        ok("TV desligada é lembrada", mt.desligadas().contains("Cozinha"));
        DatagramSocket placa = new DatagramSocket(9, InetAddress.getByName("127.0.0.40")); placa.setSoTimeout(5000);
        ok("pede para ligar", mt.enviar("127.0.0.40", "POWER").getString("msg").contains("Pedido para ligar"));
        DatagramPacket wp = new DatagramPacket(new byte[200], 200); placa.receive(wp); ok("pacote Wake-on-LAN", wp.getLength() == 102 && wp.getData()[6] == (byte) 0xaa);
        http("127.0.0.40", 8060, (m, c, b, h) -> new String[]{"200", "<device-info><vendor-name>TCL</vendor-name></device-info>"});
        for (int i = 0; i < 80 && !achadas.contains("127.0.0.40"); i++) Thread.sleep(100);
        ok("tela se atualiza quando a TV liga", achadas.contains("127.0.0.40"));
        ok("IP inválido ou de fora é recusado", !Motor.privado("8.8.8.8") && !Motor.privado("192.168.0") && !Motor.privado("192.168.0.300") && Motor.privado("192.168.15.7") && Motor.privado("172.20.1.5") && Motor.privado("100.100.1.2") && !Motor.privado("100.1.1.1"));
        mt.remoto(true); ok("pela VPN não promete ligar", mt.redesConhecidas().contains("127.0.0.17") && !mt.enviar("127.0.0.41", "POWER").getBoolean("ok")); mt.remoto(false);
        ok("tentativa testa 254 números sem repetir", new HashSet<>(Motor.finais("10.0.0")).size() == 254 && Motor.finais("10.0.0").get(0).equals("10.0.0.2"));
        mt.enviar("127.0.0.23", "MUTE");
        ok("Samsung antiga: reconecta sozinha", mt.enviar("127.0.0.23", "OK").getBoolean("ok") && viu("23 KEY_ENTER"));
        ok("LG não registra sozinha", !mt.enviar("127.0.0.20", "UP").getBoolean("ok") && log.stream().noneMatch(x -> x.contains("registro")));
        ok("LG autoriza e comanda", mt.autorizar("127.0.0.20", "lg", "").getBoolean("ok") && mt.enviar("127.0.0.20", "UP").getBoolean("ok") && viu("20 type:button|name:UP||"));
        ok("Cast volume", mt.enviar("127.0.0.21", "VOL-").getBoolean("ok") && Math.abs(vol[0] - .46) < .001);
        ok("Cast mudo", mt.enviar("127.0.0.21", "MUTE").getBoolean("ok") && mudo[0]);
        String g = mt.estado("127.0.0.21");
        ok("Android TV: volume livre e setas pedem código", g.contains("PRECISA_AUTORIZAR") && g.contains("código que ela mostra") && g.contains("Google TV"));
        ok("SSDP rejeita endereço de outro aparelho", Motor.local("HTTP/1.1 200 OK\r\nLOCATION: http://10.0.0.9/x\r\n", "10.0.0.5") == null);
        ok("WoL", Rede.pacoteWol("aa:bb:cc:dd:ee:ff").length == 102 && Rede.pacoteWol("00:00:00:00:00:00") == null && Rede.pacoteWol("none") == null);
        Motor mi = new Motor(cofre, ouv, (hz, p) -> ir.add(p)); mi.examinar("127.0.0.19", Collections.emptySet());
        ok("infravermelho assume quando a rede nega", mi.enviar("127.0.0.19", "HOME").getString("via").equals("Infravermelho") && ir.get(0).length == 68);
        int soma = 0; for (int x : Infra.pulsos("sony", "POWER")) soma += x;
        ok("IR Sony repete a cada 45 ms", soma == 135000);
        ok("protobuf ida e volta com acento", Cast.carga(Cast.montar("n", "{\"á\":\"" + new String(new char[300]).replace('\0', 'x') + "\"}")).startsWith("{\"á\""));
        System.out.println(falhas == 0 ? "TUDO OK" : falhas + " FALHAS"); System.exit(falhas);
    }
}
