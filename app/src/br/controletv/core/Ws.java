package br.controletv.core;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Cliente WebSocket mínimo (RFC 6455), só texto. */
public final class Ws {
    private final Socket s;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom sr = new SecureRandom();
    private final LinkedBlockingQueue<String> fila = new LinkedBlockingQueue<>(100);
    private volatile boolean aberto = true;
    private volatile long ultimo = System.nanoTime();

    public Ws(String url, int ms, Cofre cofre) throws IOException {
        URI u = URI.create(url);
        boolean seguro = "wss".equals(u.getScheme());
        int porta = u.getPort() > 0 ? u.getPort() : seguro ? 443 : 80;
        if (seguro) s = Rede.tls(u.getHost(), porta, ms, cofre);
        else { s = new Socket(); s.connect(new InetSocketAddress(u.getHost(), porta), ms); }
        try {
            s.setSoTimeout(ms); s.setTcpNoDelay(true);
            in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream()));
            out = s.getOutputStream();
            byte[] k = new byte[16]; sr.nextBytes(k);
            String cam = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            if (u.getRawQuery() != null) cam += "?" + u.getRawQuery();
            out.write(("GET " + cam + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + porta + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: " + Base64.getEncoder().encodeToString(k)
                    + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            StringBuilder h = new StringBuilder();
            while (h.indexOf("\r\n\r\n") < 0) {
                if (h.length() > 16384) throw new IOException("resposta inválida");
                h.append((char) in.readUnsignedByte());
            }
            String l = h.substring(0, h.indexOf("\r\n"));
            if (l.contains(" 401") || l.contains(" 403")) throw new Canal.Negado("A TV recusou a conexão deste celular.");
            if (!l.contains(" 101")) throw new IOException("WebSocket recusado: " + l);
            s.setSoTimeout(0);
        } catch (IOException e) { s.close(); throw e; }
        Thread t = new Thread(this::lerSempre, "ws-" + u.getHost());
        t.setDaemon(true); t.start();
    }

    private void lerSempre() {
        java.io.ByteArrayOutputStream msg = new java.io.ByteArrayOutputStream();
        try {
            while (aberto) {
                int a = in.readUnsignedByte(), b = in.readUnsignedByte(), op = a & 15;
                long n = b & 127;
                if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
                if (n < 0 || n + msg.size() > (1 << 20)) throw new IOException("mensagem grande demais");
                byte[] mk = null;
                if ((b & 128) != 0) { mk = new byte[4]; in.readFully(mk); }
                byte[] d = new byte[(int) n]; in.readFully(d);
                ultimo = System.nanoTime();
                if (mk != null) for (int i = 0; i < d.length; i++) d[i] ^= mk[i & 3];
                if (op == 8) break;
                if (op == 9) { quadro(10, d); continue; }
                if (op == 10) continue;
                msg.write(d, 0, d.length);
                if ((a & 128) != 0) { fila.offer(new String(msg.toByteArray(), StandardCharsets.UTF_8)); msg.reset(); }
            }
        } catch (IOException ignorado) {
        } finally { fechar(); }
    }

    private synchronized void quadro(int op, byte[] d) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        o.write(128 | op);
        if (d.length < 126) o.write(128 | d.length);
        else if (d.length < 65536) { o.write(128 | 126); o.write(d.length >> 8); o.write(d.length); }
        else throw new IOException("mensagem grande demais");
        byte[] mk = new byte[4]; sr.nextBytes(mk); o.write(mk, 0, 4);
        for (int i = 0; i < d.length; i++) o.write(d[i] ^ mk[i & 3]);
        out.write(o.toByteArray()); out.flush();
    }

    public void enviar(String t) throws IOException {
        if (!aberto) throw new IOException("conexão fechada");
        quadro(1, t.getBytes(StandardCharsets.UTF_8));
    }

    /** Próxima mensagem, ou null se o tempo acabar ou a TV fechar. */
    public String receber(long ms) throws InterruptedException {
        long fim = System.nanoTime() + ms * 1000000L;
        while (true) {
            String m = fila.poll(100, TimeUnit.MILLISECONDS);
            if (m != null) return m;
            if (!aberto && fila.isEmpty() || System.nanoTime() > fim) return null;
        }
    }

    /** Uma TV que desligou não avisa. Depois de um tempo parada, confere se ela ainda responde. */
    public boolean vivo() throws InterruptedException {
        long antes = ultimo;
        if (!aberto || System.nanoTime() - antes < 10000000000L) return aberto;
        try { quadro(9, new byte[]{1}); } catch (IOException e) { fechar(); return false; }
        for (int i = 0; i < 30 && aberto; i++) { if (ultimo != antes) return true; Thread.sleep(50); }
        fechar(); return false;
    }

    public boolean aberto() { return aberto; }
    public void fechar() { aberto = false; try { s.close(); } catch (IOException ignorado) {} }
}
