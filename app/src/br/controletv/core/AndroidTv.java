package br.controletv.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.HashMap;
import java.util.Map;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/** Android TV Remote v2: pareia na porta 6467 com o código mostrado na TV e comanda pela 6466. */
final class AndroidTv extends Canal {
    static final Map<String, Integer> T = new HashMap<>();
    static {
        Object[] t = {"POWER", 26, "VOL+", 24, "VOL-", 25, "MUTE", 164, "CH+", 166, "CH-", 167, "UP", 19, "DOWN", 20, "LEFT", 21, "RIGHT", 22,
                "OK", 23, "BACK", 4, "HOME", 3, "MENU", 82, "INPUT", 178, "PLAY", 126, "PAUSE", 127, "STOP", 86};
        for (int i = 0; i < t.length; i += 2) T.put((String) t[i], (Integer) t[i + 1]);
        for (int i = 0; i < 10; i++) T.put("" + i, 7 + i);
    }
    static final int RECURSOS = 1 | 2 | 32 | 64 | 512; // ping, teclas, energia, volume, abrir apps
    static final String AVISO = "A TV libera as setas e os botões depois que você digita o código que ela mostra. É só na primeira vez.";
    private final Cofre cofre;
    private SSLSocket par, con;

    AndroidTv(String ip, Cofre cofre) {
        super("androidtv", "Android TV / Google TV", ip, Estado.PRECISA_AUTORIZAR);
        this.cofre = cofre; motivo = AVISO; com(T.keySet()); teclas.add("YOUTUBE"); teclas.add("NETFLIX");
    }

    static Canal sondar(String ip, Cofre cofre) throws Exception {
        if (!Rede.aberta(ip, 6466, 1000)) return null;
        AndroidTv c = new AndroidTv(ip, cofre);
        // Já pareou alguma vez: tenta entrar. Conectar na 6466 não mostra nada na TV, e funciona mesmo se o IP mudou.
        if (cofre.ler("id:pareado") != null) try { c.conectar(); } catch (IOException ignorado) {}
        return c;
    }

    // ---------- pareamento ----------
    @Override public synchronized void autorizar(String codigo) throws Exception {
        if (codigo == null || codigo.isEmpty()) { iniciar(); return; }
        if (par == null) { pedeCodigo = false; throw new Negado("O código venceu. Peça outro."); }
        String h = codigo.replaceAll("\\s", "");
        if (!h.matches("[0-9A-Fa-f]{6}")) throw new Negado("O código tem 6 caracteres: números e letras de A a F.");
        byte[] b = new BigInteger("1" + h, 16).toByteArray(); // o 1 preserva zeros à esquerda; b[1..3] é o código
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        juntar(d, (RSAPublicKey) Identidade.obter(cofre).cert.getPublicKey());
        juntar(d, (RSAPublicKey) par.getSession().getPeerCertificates()[0].getPublicKey());
        d.update(b, 2, 2);
        byte[] segredo = d.digest();
        if (segredo[0] != b[1]) throw new Negado("Código errado. Confira na TV e digite de novo.");
        try {
            mandar(par, polo(40, new Msg().bytes(1, segredo)));
            esperar(41);
        } catch (IOException e) { throw new Negado("A TV não aceitou o código. Peça outro."); }
        finally { cancelar(); }
        cofre.gravar("id:pareado", "sim");
        for (int i = 0; ; i++) try { conectar(); return; } // a TV leva um instante para registrar o celular
        catch (IOException e) { if (i == 3) throw e; Thread.sleep(700); }
    }
    private void iniciar() throws Exception {
        cancelar();
        try {
            par = Rede.tls(ip, 6467, 5000, cofre, Identidade.obter(cofre));
            par.setSoTimeout(10000);
            mandar(par, polo(10, new Msg().texto(1, "atvremote").texto(2, "Controle TV")));
            esperar(11);
            Msg hex = new Msg().num(1, 3).num(2, 6); // código hexadecimal de 6 símbolos
            mandar(par, polo(20, new Msg().msg(1, hex).num(3, 1)));
            esperar(20);
            mandar(par, polo(30, new Msg().msg(1, hex).num(2, 1)));
            esperar(31);
            pedeCodigo = true;
        } finally { if (!pedeCodigo) cancelar(); }
    }
    private void cancelar() { pedeCodigo = false; if (par != null) try { par.close(); } catch (IOException ignorado) {} par = null; }
    private static Msg polo(int campo, Msg m) { return new Msg().num(1, 2).num(2, 200).msg(campo, m); }
    private void esperar(int campo) throws IOException {
        Map<Integer, Object> m = ler(par.getInputStream());
        if (!Long.valueOf(200).equals(m.get(2)) || !m.containsKey(campo)) throw new IOException("a TV recusou o pareamento");
    }
    private static void juntar(MessageDigest d, RSAPublicKey k) {
        for (BigInteger n : new BigInteger[]{k.getModulus(), k.getPublicExponent()}) {
            byte[] b = n.toByteArray(); int i = b[0] == 0 ? 1 : 0; d.update(b, i, b.length - i);
        }
    }

    // ---------- comandos ----------
    private void conectar() throws Exception {
        if (con != null && !con.isClosed()) return;
        SSLSocket s = null; boolean ok = false;
        try {
            s = Rede.tls(ip, 6466, 5000, cofre, Identidade.obter(cofre));
            long fim = System.nanoTime() + 8000000000L;
            while (!ok) {
                if (System.nanoTime() > fim) throw new IOException("a TV não ficou pronta");
                ok = tratar(s, ler(s.getInputStream()));
            }
        } catch (SSLException | EOFException e) { throw new Negado(AVISO); } // é assim que a TV recusa celular não pareado
        finally { if (!ok && s != null) s.close(); }
        s.setSoTimeout(20000); // a TV manda ping a cada poucos segundos
        con = s; estado = Estado.LIVRE; motivo = "";
        final SSLSocket x = s;
        Thread t = new Thread(() -> { try { while (true) tratar(x, ler(x.getInputStream())); } catch (IOException e) { try { x.close(); } catch (IOException i) {} } });
        t.setDaemon(true); t.start();
    }
    /** Responde ao que a TV pede. Devolve true quando ela avisa que está pronta. */
    private boolean tratar(SSLSocket s, Map<Integer, Object> m) throws IOException {
        if (m.get(1) instanceof byte[]) {
            Map<Integer, Object> cfg = Msg.abrir((byte[]) m.get(1));
            recursos = RECURSOS & (cfg.get(1) instanceof Long ? ((Long) cfg.get(1)).intValue() : 0);
            if (cfg.get(2) instanceof byte[]) {
                Map<Integer, Object> d = Msg.abrir((byte[]) cfg.get(2));
                if (d.get(1) instanceof byte[]) modelo = new String((byte[]) d.get(1), StandardCharsets.UTF_8);
                if (d.get(2) instanceof byte[]) marca = new String((byte[]) d.get(2), StandardCharsets.UTF_8);
            }
            mandar(s, new Msg().msg(1, new Msg().num(1, recursos).msg(2, new Msg().num(3, 1).texto(4, "1").texto(5, "atvremote").texto(6, "1.0.0"))));
        } else if (m.containsKey(2)) mandar(s, new Msg().msg(2, new Msg().num(1, recursos)));
        else if (m.get(8) instanceof byte[]) {
            Object v = Msg.abrir((byte[]) m.get(8)).get(1);
            mandar(s, new Msg().msg(9, new Msg().num(1, v instanceof Long ? (Long) v : 0)));
        }
        return m.containsKey(40);
    }
    private volatile int recursos;

    @Override public synchronized void enviar(String t) throws Exception {
        conectar();
        if (T.containsKey(t)) mandar(con, new Msg().msg(10, new Msg().num(1, T.get(t)).num(2, 3))); // 3: toque curto
        else mandar(con, new Msg().msg(90, new Msg().texto(1, t.equals("YOUTUBE") ? "https://www.youtube.com" : "https://www.netflix.com/title")));
    }
    @Override public void fechar() {
        for (SSLSocket s : new SSLSocket[]{par, con}) if (s != null) try { s.close(); } catch (IOException ignorado) {}
    }

    // ---------- protobuf com prefixo de tamanho ----------
    static final class Msg {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();
        private void var(long v) { while ((v & ~127L) != 0) { o.write((int) (v & 127 | 128)); v >>>= 7; } o.write((int) v); }
        Msg num(int c, long v) { var(c << 3); var(v); return this; }
        Msg bytes(int c, byte[] b) { var(c << 3 | 2); var(b.length); o.write(b, 0, b.length); return this; }
        Msg texto(int c, String s) { return bytes(c, s.getBytes(StandardCharsets.UTF_8)); }
        Msg msg(int c, Msg m) { return bytes(c, m.o.toByteArray()); }

        static Map<Integer, Object> abrir(byte[] b) throws IOException {
            Map<Integer, Object> r = new HashMap<>(); java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(b);
            while (in.available() > 0) {
                long k = lerVar(in); int tipo = (int) (k & 7), campo = (int) (k >>> 3);
                if (tipo == 0) r.put(campo, lerVar(in));
                else if (tipo == 2 || tipo == 1 || tipo == 5) {
                    long n = tipo == 2 ? lerVar(in) : tipo == 1 ? 8 : 4;
                    if (n < 0 || n > in.available()) throw new IOException("mensagem inválida");
                    byte[] d = new byte[(int) n]; in.read(d, 0, d.length); r.put(campo, d);
                } else throw new IOException("mensagem inválida");
            }
            return r;
        }
        static long lerVar(InputStream in) throws IOException {
            long r = 0;
            for (int s = 0; s < 64; s += 7) { int x = in.read(); if (x < 0) throw new EOFException(); r |= (long) (x & 127) << s; if (x < 128) return r; }
            throw new IOException("mensagem inválida");
        }
    }
    private static Map<Integer, Object> ler(InputStream in) throws IOException {
        long n = Msg.lerVar(in);
        if (n < 0 || n > 65536) throw new IOException("mensagem inválida");
        byte[] b = new byte[(int) n]; int p = 0;
        while (p < b.length) { int x = in.read(b, p, b.length - p); if (x < 0) throw new EOFException(); p += x; }
        return Msg.abrir(b);
    }
    private static void mandar(SSLSocket s, Msg m) throws IOException {
        byte[] t = new Msg().bytes(0, m.o.toByteArray()).o.toByteArray(); // 1º byte é a etiqueta; sobra tamanho + corpo
        synchronized (s) { s.getOutputStream().write(t, 1, t.length - 1); s.getOutputStream().flush(); }
    }
}
