package br.controletv.core;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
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
    private final ExecutorService pool = Executors.newFixedThreadPool(160, r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
    // Separado: examinar() espera por estas tarefas e não pode ocupar a mesma fila.
    private final ExecutorService sondas = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });

    public Motor(Cofre cofre, Ouvinte ouvinte, Infra.Emissor ir) { this.cofre = cofre; this.ouvinte = ouvinte; this.ir = ir; }

    // ---------- descoberta ----------
    public void procurar(List<String> ips) throws Exception {
        ouvinte.progresso("Ouvindo as TVs que se anunciam");
        Map<String, Set<String>> locais = new ConcurrentHashMap<>();
        Set<String> meus = new TreeSet<>(ips), vistos = ConcurrentHashMap.newKeySet();
        ssdp("239.255.255.250", 3000, locais);
        List<Future<?>> f = new ArrayList<>();
        for (String ip : locais.keySet()) if (meus.contains(ip) && vistos.add(ip)) f.add(sondas.submit(() -> anunciar(ip, locais.get(ip))));
        ouvinte.progresso("Testando " + ips.size() + " endereços da rede");
        List<Future<?>> v = new ArrayList<>();
        for (int porta : PORTAS) for (String ip : ips) v.add(pool.submit(() -> {
            if (!vistos.contains(ip) && Rede.aberta(ip, porta, 700) && vistos.add(ip)) {
                Map<String, Set<String>> l = new ConcurrentHashMap<>();
                try { ssdp(ip, 1200, l); } catch (Exception ignorado) {}
                anunciar(ip, l.containsKey(ip) ? l.get(ip) : Collections.<String>emptySet());
            }
        }));
        f.addAll(v);
        for (Future<?> x : f) x.get();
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
        s.add(() -> Pareados.Lg.sondar(ip, cofre));
        for (String l : locais) { s.add(() -> Simples.Dlna.sondar(ip, l)); s.add(() -> Simples.Dial.sondar(ip, l)); }
        s.add(() -> Cast.sondar(ip));
        List<Future<Canal>> f = new ArrayList<>();
        for (Callable<Canal> c : s) f.add(sondas.submit(c));
        Tv t = new Tv(ip); Set<String> ids = new TreeSet<>();
        for (Future<Canal> x : f) try { Canal c = x.get(); if (c != null && ids.add(c.id)) t.canais.add(c); } catch (Exception ignorado) {}
        if (Rede.aberta(ip, 6466, 700)) t.restricoes.add(new String[]{"Controle do Android TV / Google TV",
                "Setas e botões exigem digitar um código que aparece na TV. O app ainda não faz esse pareamento."});
        if (!ids.contains("philips") && Rede.aberta(ip, 1926, 700)) t.restricoes.add(new String[]{"Philips JointSpace", Simples.Philips.PIN});
        if (Rede.aberta(ip, 7345, 700)) t.restricoes.add(new String[]{"Vizio SmartCast", "Exige um PIN que aparece na TV. O app ainda não faz esse pareamento."});
        if (Rede.aberta(ip, 36669, 700)) t.restricoes.add(new String[]{"Hisense VIDAA", "Exige um código que aparece na TV. O app ainda não faz esse pareamento."});
        if (!ids.contains("viera") && Rede.aberta(ip, 55000, 700)) t.restricoes.add(new String[]{"Samsung antiga (2010 a 2015)",
                "Esses modelos pedem confirmação ou PIN na TV. O app ainda não faz esse pareamento."});
        if (t.canais.isEmpty() && t.restricoes.isEmpty()) return null;
        String mac = t.dado(3);
        if (!mac.isEmpty()) cofre.gravar("mac:" + ip, mac);
        Tv velha = tvs.put(ip, t);
        if (velha != null) for (Canal c : velha.canais) c.fechar();
        return t;
    }

    // ---------- comandos ----------
    /** Tenta cada caminho até um aceitar. Devolve {ok, via, msg}. Nunca dispara pedido de autorização sabendo que é obrigatório. */
    public JSONObject enviar(String ip, String tecla) throws Exception {
        Tv t = tvs.get(ip);
        if (t == null) return resultado(false, "", "Procure a TV de novo.");
        String erro = ""; boolean negou = false;
        for (Canal c : t.para(tecla)) try {
            c.enviar(tecla); c.estado = Canal.Estado.LIVRE;
            return resultado(true, c.nome, "");
        } catch (Canal.Negado e) {
            c.estado = c.id.equals("samsung") || c.id.equals("lg") || c.id.equals("bravia") ? Canal.Estado.PRECISA_AUTORIZAR : Canal.Estado.BLOQUEADO;
            c.motivo = e.getMessage(); erro = e.getMessage(); negou = true;
        } catch (Exception e) { erro = "A TV não respondeu por " + c.nome + "."; }
        String m = Infra.marca(t.dado(1));
        if (ir != null && m != null && Infra.teclas(m).contains(tecla)) return infra(m, tecla);
        if (tecla.equals("POWER") && !negou) { // quem negou está ligada: acordar não ajudaria
            String mac = cofre.ler("mac:" + ip);
            if (mac != null && Rede.acordar(mac, ip)) return resultado(true, "Wake-on-LAN", "Pedido para ligar enviado. Se a TV já está ligada, nada muda.");
        }
        if (erro.isEmpty()) erro = "Nenhum caminho liberado nesta TV aceita esta tecla. Veja o diagnóstico.";
        return resultado(false, "", erro);
    }
    public JSONObject infra(String marca, String tecla) throws Exception {
        if (ir == null || !Infra.teclas(marca).contains(tecla)) return resultado(false, "", "Tecla sem código infravermelho.");
        ir.emitir(Infra.hz(marca), Infra.pulsos(marca, tecla));
        return resultado(true, "Infravermelho", "");
    }
    public JSONObject autorizar(String ip, String canal, String chave) throws Exception {
        Tv t = tvs.get(ip);
        if (t != null) for (Canal c : t.canais) if (c.id.equals(canal)) try { c.autorizar(chave); return resultado(true, c.nome, "Autorizado."); }
        catch (Canal.Negado e) { return resultado(false, "", e.getMessage()); }
        catch (Exception e) { return resultado(false, "", "A TV não respondeu ao pedido."); }
        return resultado(false, "", "Procure a TV de novo.");
    }
    public void esquecer(String ip) {
        for (String k : new String[]{"samsung:", "lg:", "psk:", "mac:"}) cofre.gravar(k + ip, null);
        for (int p : new int[]{8002, 3001}) cofre.gravar("cert:" + ip + ":" + p, null);
        Tv t = tvs.remove(ip);
        if (t != null) for (Canal c : t.canais) c.fechar();
    }
    private static JSONObject resultado(boolean ok, String via, String msg) throws Exception {
        return new JSONObject().put("ok", ok).put("via", via).put("msg", msg);
    }

    public String estado(String ip) { Tv t = tvs.get(ip); return t == null ? "null" : json(t).toString(); }

    JSONObject json(Tv t) {
        try {
            JSONArray cs = new JSONArray(); Set<String> tk = new TreeSet<>();
            for (Canal c : t.canais) {
                cs.put(new JSONObject().put("id", c.id).put("nome", c.nome).put("estado", c.estado.name()).put("motivo", c.motivo));
                if (c.utilizavel()) tk.addAll(c.teclas);
            }
            for (String[] r : t.restricoes) cs.put(new JSONObject().put("id", "").put("nome", r[0]).put("estado", "BLOQUEADO").put("motivo", r[1]));
            String m = Infra.marca(t.dado(1));
            if (ir != null && m != null) {
                tk.addAll(Infra.teclas(m));
                cs.put(new JSONObject().put("id", "ir").put("nome", "Infravermelho do celular").put("estado", "PROVAVEL").put("motivo", "Aponte o celular para a TV."));
            }
            if (cofre.ler("mac:" + t.ip) != null) tk.add("POWER");
            return new JSONObject().put("ip", t.ip).put("nome", t.dado(0)).put("marca", t.dado(1)).put("modelo", t.dado(2))
                    .put("canais", cs).put("teclas", new JSONArray(tk));
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }
}
