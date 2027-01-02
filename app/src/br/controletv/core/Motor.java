package br.controletv.core;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;

/** Acha TVs, testa todos os caminhos de controle e escolhe o que não pede autorização. */
public final class Motor {
    public interface Ouvinte { void tv(String json); void progresso(String texto); }

    static final int[] PORTAS = {8060, 8001, 3001, 3000, 8009, 1925, 1926, 55000, 6466, 7345, 36669};

    public static final class Tv {
        public final String ip;
        public final List<Canal> canais = new ArrayList<>();
        public final List<String[]> restricoes = new ArrayList<>();
        Tv(String ip) { this.ip = ip; }
        String dado(int qual) {
            for (Canal c : canais) {
                String v = qual == 0 ? c.tvNome : qual == 1 ? c.marca : qual == 2 ? c.modelo : c.mac;
                if (v != null && !v.isEmpty()) return v;
            }
            return "";
        }
        /** Livres primeiro; dentro do mesmo estado, na ordem em que foram testados. */
        List<Canal> para(String tecla) {
            List<Canal> r = new ArrayList<>();
            for (Canal.Estado e : new Canal.Estado[]{Canal.Estado.LIVRE, Canal.Estado.PROVAVEL})
                for (Canal c : canais) if (c.estado == e && c.teclas.contains(tecla)) r.add(c);
            return r;
        }
    }

    private final Cofre cofre; private final Ouvinte ouvinte; private final Infra.Emissor ir;
    private final Map<String, Tv> tvs = new ConcurrentHashMap<>();
    private final ExecutorService sondas = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });

    public Motor(Cofre cofre, Ouvinte ouvinte, Infra.Emissor ir) { this.cofre = cofre; this.ouvinte = ouvinte; this.ir = ir; }

    // ---------- descoberta ----------
    public void procurar(List<String> ips) throws Exception {
        parar = false; tvs.keySet().retainAll(ips); // some da lista quem ficou em outra rede
        ouvinte.progresso("Ouvindo as TVs que se anunciam");
        Map<String, Set<String>> locais = new ConcurrentHashMap<>();
        Set<String> meus = new TreeSet<>(ips), vistos = ConcurrentHashMap.newKeySet();
        ssdp("239.255.255.250", 3000, locais);
        List<Future<?>> f = new ArrayList<>();
        for (String ip : locais.keySet()) if (meus.contains(ip) && vistos.add(ip)) f.add(sondas.submit(() -> anunciar(ip, locais.get(ip))));
        ouvinte.progresso("Testando " + ips.size() + " endereços da rede");
        varrer(ips, vistos, () -> parar, ip -> f.add(sondas.submit(() -> {
            Map<String, Set<String>> l = new ConcurrentHashMap<>();
            try { ssdp(ip, 1200, l); } catch (Exception ignorado) {}
            anunciar(ip, l.containsKey(ip) ? l.get(ip) : Collections.<String>emptySet());
        })));
        for (Future<?> x : f) x.get();
    }

    /** Uma thread só acompanha centenas de conexões: 160 threads atrasavam celulares lentos e escondiam TVs. */
    static void varrer(List<String> ips, Set<String> vistos, java.util.function.BooleanSupplier parar, java.util.function.Consumer<String> achou) throws java.io.IOException {
        final int juntas = 400; final long prazo = 1500000000L;
        java.util.ArrayDeque<Object[]> abertas = new java.util.ArrayDeque<>(); // {canal, ip, início}, em ordem de início
        int i = 0, total = PORTAS.length * ips.size();
        try (Selector sel = Selector.open()) {
            while ((i < total || !abertas.isEmpty()) && !parar.getAsBoolean()) {
                // No máximo 50 por volta, para voltar logo a recolher respostas.
                for (int n = 0; n < 50 && i < total && abertas.size() < juntas; i++) {
                    String ip = ips.get(i % ips.size());
                    if (vistos.contains(ip)) continue;
                    SocketChannel c = SocketChannel.open(); n++;
                    try {
                        c.configureBlocking(false);
                        boolean ja = c.connect(new InetSocketAddress(ip, PORTAS[i / ips.size()]));
                        if (ja) { c.close(); if (vistos.add(ip)) achou.accept(ip); continue; }
                        c.register(sel, SelectionKey.OP_CONNECT, ip);
                        abertas.add(new Object[]{c, ip, System.nanoTime()});
                    } catch (java.io.IOException e) { c.close(); }
                }
                sel.select(20);
                for (SelectionKey k : sel.selectedKeys()) {
                    SocketChannel c = (SocketChannel) k.channel(); String ip = (String) k.attachment();
                    try { if (c.finishConnect() && vistos.add(ip)) achou.accept(ip); } catch (java.io.IOException recusou) {}
                    c.close();
                }
                sel.selectedKeys().clear();
                // Só vence depois de recolher as respostas, para a lentidão do celular não contar contra a TV.
                for (java.util.Iterator<Object[]> it = abertas.iterator(); it.hasNext(); ) {
                    Object[] x = it.next(); SocketChannel c = (SocketChannel) x[0];
                    if (c.isOpen() && System.nanoTime() - (Long) x[2] > prazo) c.close();
                    if (!c.isOpen()) it.remove();
                }
            }
            for (Object[] x : abertas) ((SocketChannel) x[0]).close();
        }
    }

    // ---------- descobrir o IP por tentativa ----------
    /** Faixas de fábrica dos roteadores mais comuns. */
    static final String[] FAIXAS = {"192.168.0", "192.168.1", "192.168.15", "192.168.18", "192.168.100", "192.168.3", "192.168.31", "192.168.68", "192.168.10", "10.0.0"};
    private volatile boolean parar;
    public void parar() { parar = true; }

    /** Os 254 finais, começando pelos que os roteadores costumam entregar primeiro. */
    static List<String> finais(String faixa) {
        List<String> l = new ArrayList<>();
        for (int[] p : new int[][]{{2, 50}, {100, 150}, {51, 99}, {151, 254}, {1, 1}}) for (int i = p[0]; i <= p[1]; i++) l.add(faixa + "." + i);
        return l;
    }
    /** Testa a faixa pedida; sem ela, a do celular, as das TVs conhecidas e as comuns. Para na primeira faixa com TV. */
    public int adivinhar(String faixa, List<String> meus) throws Exception {
        parar = false;
        Set<String> faixas = new java.util.LinkedHashSet<>();
        if (faixa != null && !faixa.isEmpty()) {
            if (!privado(faixa + ".1")) throw new Canal.Negado("Isso não parece o começo de um IP de casa. Exemplo: 192.168.0");
            faixas.add(faixa);
        } else {
            for (String ip : meus) faixas.add(ip.substring(0, ip.lastIndexOf('.')));
            for (String ip : nomes(salvas())) faixas.add(ip.substring(0, ip.lastIndexOf('.')));
            Collections.addAll(faixas, FAIXAS);
        }
        int n = 0;
        for (String x : faixas) {
            if (parar) return 0;
            ouvinte.progresso("Testando " + x + ".1 até " + x + ".254 (faixa " + ++n + " de " + faixas.size() + ")");
            List<Future<Boolean>> f = new ArrayList<>();
            varrer(finais(x), ConcurrentHashMap.newKeySet(), () -> parar, ip -> f.add(sondas.submit(() -> examinarEAnunciar(ip))));
            int achou = 0;
            for (Future<Boolean> y : f) if (y.get()) achou++;
            if (achou > 0) return achou;
        }
        return 0;
    }
    static boolean privado(String ip) {
        if (!ip.matches("(\\d{1,3}\\.){3}\\d{1,3}")) return false;
        String[] p = ip.split("\\."); int[] n = new int[4];
        for (int i = 0; i < 4; i++) if ((n[i] = Integer.parseInt(p[i])) > 255) return false;
        return n[3] > 0 && n[3] < 255 && (n[0] == 10 || n[0] == 100 && n[1] >= 64 && n[1] < 128 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] >= 16 && n[1] < 32 || n[0] == 169 && n[1] == 254);
    }
    /** Controla direto pelo IP digitado. */
    public JSONObject conectar(String ip) throws Exception {
        if (!privado(ip)) return resultado(false, "", "Digite o IP completo da TV, como 192.168.0.15");
        if (examinarEAnunciar(ip)) return resultado(true, "", "");
        return resultado(false, "", "Nenhuma TV respondeu em " + ip + ". Confira o número, se ela está ligada e na mesma rede do celular.");
    }
    private boolean examinarEAnunciar(String ip) {
        Map<String, Set<String>> l = new ConcurrentHashMap<>();
        try { ssdp(ip, 1200, l); } catch (Exception ignorado) {}
        Tv t = examinar(ip, l.containsKey(ip) ? l.get(ip) : Collections.<String>emptySet());
        if (t != null) ouvinte.tv(json(t).toString());
        return t != null;
    }

    // ---------- TVs já vistas, para poder ligar depois ----------
    private JSONObject salvas() {
        try { String s = cofre.ler("tvs"); return s == null ? new JSONObject() : new JSONObject(s); } catch (org.json.JSONException e) { return new JSONObject(); }
    }
    private static List<String> nomes(JSONObject o) { List<String> l = new ArrayList<>(); for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) l.add(i.next()); return l; }
    /** Redes das TVs conhecidas: pela VPN, é onde procurar. */
    public List<String> redesConhecidas() {
        Set<String> l = new java.util.LinkedHashSet<>(nomes(salvas()));
        for (String ip : nomes(salvas())) if (!ip.startsWith("100.")) l.addAll(finais(ip.substring(0, ip.lastIndexOf('.'))));
        return new ArrayList<>(l);
    }
    private volatile boolean remoto;
    /** true quando o celular não está na rede local da TV (só dados móveis ou VPN). */
    public void remoto(boolean r) { remoto = r; }

    private synchronized void lembrar(Tv t) {
        String mac = t.dado(3);
        if (Rede.pacoteWol(mac) == null) return;
        try {
            JSONObject l = salvas(), n = new JSONObject();
            // A mesma TV em outro IP substitui a antiga.
            for (String ip : nomes(l)) if (n.length() < 20 && !mac.equalsIgnoreCase(l.getJSONObject(ip).optString("mac"))) n.put(ip, l.getJSONObject(ip));
            n.put(t.ip, new JSONObject().put("nome", t.dado(0)).put("marca", t.dado(1)).put("modelo", t.dado(2)).put("mac", mac));
            cofre.gravar("tvs", n.toString()); cofre.gravar("mac:" + t.ip, mac);
        } catch (org.json.JSONException ignorado) {}
    }
    /** TVs conhecidas que não responderam agora: só dá para tentar ligar. */
    public String desligadas() {
        JSONArray r = new JSONArray(); JSONObject l = salvas();
        for (String ip : nomes(l)) if (!tvs.containsKey(ip)) try {
            JSONObject x = l.getJSONObject(ip);
            r.put(new JSONObject().put("ip", ip).put("nome", x.optString("nome")).put("marca", x.optString("marca")).put("modelo", x.optString("modelo")).put("desligada", true)
                    .put("teclas", new JSONArray().put("POWER")).put("canais", new JSONArray().put(new JSONObject().put("id", "wol").put("nome", "Ligar pela rede").put("estado", "PROVAVEL")
                            .put("motivo", "Só funciona se a TV permitir. Na Samsung: Configurações > Geral > Rede > Configurações avançadas > Ligar com dispositivo móvel."))));
        } catch (org.json.JSONException ignorado) {}
        return r.toString();
    }

    private void anunciar(String ip, Set<String> locais) {
        Tv t = examinar(ip, locais);
        if (t != null) ouvinte.tv(json(t).toString());
    }

    static void ssdp(String destino, int ms, Map<String, Set<String>> saida) throws Exception {
        try (DatagramSocket s = new DatagramSocket()) {
            for (int rep = 0; rep < 2; rep++)
                for (String st : new String[]{"urn:schemas-upnp-org:device:MediaRenderer:1", "urn:dial-multiscreen-org:service:dial:1", "roku:ecp"}) {
                    byte[] b = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: " + st + "\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII);
                    try { s.send(new DatagramPacket(b, b.length, InetAddress.getByName(destino), 1900)); } catch (java.io.IOException e) { return; }
                }
            long fim = System.nanoTime() + ms * 1000000L; byte[] b = new byte[4096];
            while (true) {
                long falta = (fim - System.nanoTime()) / 1000000L;
                if (falta <= 0) return;
                s.setSoTimeout((int) falta);
                DatagramPacket p = new DatagramPacket(b, b.length);
                try { s.receive(p); } catch (java.io.IOException e) { return; }
                String ip = p.getAddress().getHostAddress(), loc = local(new String(b, 0, p.getLength(), StandardCharsets.UTF_8), ip);
                Set<String> l = saida.computeIfAbsent(ip, k -> ConcurrentHashMap.newKeySet());
                if (loc != null && l.size() < 10) l.add(loc);
            }
        }
    }
    /** Só aceita endereço do próprio aparelho que respondeu. */
    static String local(String resposta, String ip) {
        for (String l : resposta.split("\r?\n")) if (l.regionMatches(true, 0, "LOCATION:", 0, 9)) try {
            java.net.URL u = new java.net.URL(l.substring(9).trim());
            if (u.getProtocol().equals("http") && u.getHost().equals(ip)) return u.toString();
        } catch (java.net.MalformedURLException ignorado) {}
        return null;
    }

    public Tv examinar(String ip, Set<String> locais) {
        List<Callable<Canal>> s = new ArrayList<>();
        s.add(() -> Simples.Roku.sondar(ip));
        s.add(() -> Simples.Philips.sondar(ip));
        s.add(() -> Simples.Viera.sondar(ip));
        s.add(() -> Simples.Bravia.sondar(ip, cofre));
        s.add(() -> Pareados.Samsung.sondar(ip, cofre));
        s.add(() -> Pareados.Antiga.sondar(ip, cofre));
        s.add(() -> Pareados.Lg.sondar(ip, cofre));
        for (String l : locais) { s.add(() -> Simples.Dlna.sondar(ip, l)); s.add(() -> Simples.Dial.sondar(ip, l)); }
        s.add(() -> AndroidTv.sondar(ip, cofre)); // antes do Cast: conexão aberta responde mais rápido
        s.add(() -> Cast.sondar(ip));
        List<Future<Canal>> f = new ArrayList<>();
        for (Callable<Canal> c : s) f.add(sondas.submit(c));
        Tv t = new Tv(ip); Set<String> ids = new TreeSet<>();
        for (Future<Canal> x : f) try { Canal c = x.get(); if (c != null && ids.add(c.id)) t.canais.add(c); } catch (Exception ignorado) {}
        if (!ids.contains("philips") && Rede.aberta(ip, 1926, 700)) t.restricoes.add(new String[]{"Philips JointSpace", Simples.Philips.PIN});
        if (Rede.aberta(ip, 7345, 700)) t.restricoes.add(new String[]{"Vizio SmartCast", "Exige um PIN que aparece na TV. O app ainda não faz esse pareamento."});
        if (Rede.aberta(ip, 36669, 700)) t.restricoes.add(new String[]{"Hisense VIDAA", "Exige um código que aparece na TV. O app ainda não faz esse pareamento."});
        if (!ids.contains("samsung")) try {
            if (Rede.http("GET", "http://" + ip + ":8001/ms/1.0/", null, 1500).ok()) t.restricoes.add(new String[]{"Samsung 2014 e 2015", Pareados.Antiga.HJ});
        } catch (java.io.IOException ignorado) {}
        if (t.canais.isEmpty() && t.restricoes.isEmpty()) return null;
        lembrar(t);
        Tv velha = tvs.put(ip, t);
        if (velha != null) for (Canal c : velha.canais) c.fechar();
        return t;
    }

    // ---------- comandos ----------
    /** Tenta cada caminho até um aceitar. Devolve {ok, via, msg}. Nunca dispara pedido de autorização sabendo que é obrigatório. */
    public JSONObject enviar(String ip, String tecla) throws Exception {
        if (tecla.equals("POWER")) return energia(ip);
        Tv t = tvs.get(ip);
        if (t == null) return resultado(false, "", "A TV está desligada ou fora da rede.");
        return enviar(t, tecla);
    }
    private JSONObject enviar(Tv t, String tecla) throws Exception {
        String erro = "";
        for (Canal c : t.para(tecla)) try {
            c.enviar(tecla); c.estado = Canal.Estado.LIVRE;
            return resultado(true, c.nome, "");
        } catch (Canal.Negado e) {
            c.estado = c.id.startsWith("samsung") || c.id.equals("lg") || c.id.equals("bravia") || c.id.equals("androidtv") ? Canal.Estado.PRECISA_AUTORIZAR : Canal.Estado.BLOQUEADO;
            c.motivo = e.getMessage(); erro = e.getMessage();
        } catch (Exception e) { erro = "A TV não respondeu por " + c.nome + "."; }
        String m = Infra.marca(t.dado(1));
        if (ir != null && m != null && Infra.teclas(m).contains(tecla)) return infra(m, tecla);
        if (erro.isEmpty()) erro = "Nenhum caminho liberado nesta TV aceita esta tecla. Veja o diagnóstico.";
        return resultado(false, "", erro);
    }
    /** Liga ou desliga conforme o estado da TV agora. */
    private JSONObject energia(String ip) throws Exception {
        Tv t = tvs.get(ip);
        Set<String> viva = new TreeSet<>();
        varrer(Collections.singletonList(ip), viva, () -> false, x -> {});
        if (viva.isEmpty()) {
            if (t != null) { String m = Infra.marca(t.dado(1)); if (ir != null && m != null) return infra(m, "POWER"); }
            return ligar(ip);
        }
        if (t == null) t = examinar(ip, Collections.<String>emptySet());
        if (t == null) return ligar(ip);
        Canal sabe = null; Boolean antes = null;
        for (Canal c : t.canais) if ((antes = c.ligada()) != null) { sabe = c; break; }
        JSONObject r = enviar(t, "POWER");
        if (!r.getBoolean("ok")) {
            if (Boolean.FALSE.equals(antes)) return ligar(ip);
            for (Canal c : t.canais) if (c.estado == Canal.Estado.PRECISA_AUTORIZAR)
                return resultado(false, "", "Para desligar, a TV precisa autorizar este celular uma vez. Toque em Liberar todos os botões.");
            return r;
        }
        if (sabe == null) return r;
        // A TV diz o próprio estado: confere em vez de supor.
        for (int i = 0; i < 12; i++) { Thread.sleep(500); if (!antes.equals(sabe.ligada())) return r.put("msg", antes ? "TV desligada." : "TV ligada."); }
        return antes ? resultado(false, "", "A TV recebeu o comando por " + r.getString("via") + ", mas diz que continua ligada.") : ligar(ip);
    }
    private JSONObject ligar(final String ip) throws Exception {
        String mac = cofre.ler("mac:" + ip);
        if (mac == null) return resultado(false, "", "A TV está desligada e não informou o endereço necessário para ligar pela rede. Ligue com o controle original.");
        if (remoto) return resultado(false, "", "A TV não respondeu. Por dados móveis ou VPN, o pedido para ligar não chega até ela: só na mesma rede.");
        if (!Rede.acordar(mac, ip)) return resultado(false, "", "Não consegui enviar o pedido para ligar. O celular está na mesma rede da TV?");
        sondas.submit(() -> { // quando a TV subir, a tela se atualiza sozinha
            for (int i = 0; i < 20; i++) {
                Set<String> v = new TreeSet<>(); varrer(Collections.singletonList(ip), v, () -> false, x -> {});
                if (!v.isEmpty() && examinarEAnunciar(ip)) return null;
                Thread.sleep(1500);
            }
            return null;
        });
        return resultado(true, "", "Pedido para ligar enviado. A TV pode levar até 30 segundos.");
    }
    public JSONObject infra(String marca, String tecla) throws Exception {
        if (ir == null || !Infra.teclas(marca).contains(tecla)) return resultado(false, "", "Tecla sem código infravermelho.");
        ir.emitir(Infra.hz(marca), Infra.pulsos(marca, tecla));
        return resultado(true, "Infravermelho", "");
    }
    public JSONObject autorizar(String ip, String canal, String chave) throws Exception {
        Tv t = tvs.get(ip);
        if (t != null) for (Canal c : t.canais) if (c.id.equals(canal)) try { c.autorizar(chave); lembrar(t); return resultado(true, "", c.pedeCodigo ? "Digite o código que aparece na TV." : "Pronto, controle liberado."); }
        catch (Canal.Negado e) { return resultado(false, "", e.getMessage()); }
        catch (Exception e) { return resultado(false, "", "A TV não respondeu ao pedido."); }
        return resultado(false, "", "Procure a TV de novo.");
    }
    public void esquecer(String ip) {
        for (String k : new String[]{"samsung:", "lg:", "psk:", "mac:"}) cofre.gravar(k + ip, null);
        for (int p : new int[]{8002, 3001, 6466, 6467}) cofre.gravar("cert:" + ip + ":" + p, null);
        JSONObject l = salvas(); l.remove(ip); cofre.gravar("tvs", l.toString());
        Tv t = tvs.remove(ip);
        if (t != null) for (Canal c : t.canais) { c.esquecer(); c.fechar(); }
    }
    private static JSONObject resultado(boolean ok, String via, String msg) throws Exception {
        return new JSONObject().put("ok", ok).put("via", via).put("msg", msg);
    }

    public String estado(String ip) { Tv t = tvs.get(ip); return t == null ? "null" : json(t).toString(); }

    JSONObject json(Tv t) {
        try {
            JSONArray cs = new JSONArray(); Set<String> tk = new TreeSet<>();
            for (Canal c : t.canais) {
                cs.put(new JSONObject().put("id", c.id).put("nome", c.nome).put("estado", c.estado.name()).put("motivo", c.motivo).put("codigo", c.pedeCodigo));
                if (c.utilizavel()) tk.addAll(c.teclas);
            }
            for (String[] r : t.restricoes) cs.put(new JSONObject().put("id", "").put("nome", r[0]).put("estado", "BLOQUEADO").put("motivo", r[1]));
            String m = Infra.marca(t.dado(1));
            if (ir != null && m != null) {
                tk.addAll(Infra.teclas(m));
                cs.put(new JSONObject().put("id", "ir").put("nome", "Infravermelho do celular").put("estado", "PROVAVEL").put("motivo", "Aponte o celular para a TV."));
            }
            return new JSONObject().put("ip", t.ip).put("nome", t.dado(0)).put("marca", t.dado(1)).put("modelo", t.dado(2))
                    .put("canais", cs).put("teclas", new JSONArray(tk));
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }
}
