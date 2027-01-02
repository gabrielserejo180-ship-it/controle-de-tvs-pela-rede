package br.controletv.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

public final class Rede {
    private Rede() {}
    private static final int LIMITE = 512 * 1024;

    public static final class Resposta {
        public int codigo; public String corpo = ""; public String appUrl;
        public boolean ok() { return codigo >= 200 && codigo < 300; }
    }

    /** cab: pares nome, valor. Não segue redirecionamento, para nunca sair do IP da TV. */
    public static Resposta http(String metodo, String url, String corpo, int ms, String... cab) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
        try {
            c.setRequestMethod(metodo);
            c.setConnectTimeout(ms); c.setReadTimeout(ms);
            c.setInstanceFollowRedirects(false); c.setUseCaches(false);
            for (int i = 0; i + 1 < cab.length; i += 2) c.setRequestProperty(cab[i], cab[i + 1]);
            if (corpo != null) {
                byte[] b = corpo.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true); c.setFixedLengthStreamingMode(b.length);
                c.getOutputStream().write(b);
            }
            Resposta r = new Resposta();
            r.codigo = c.getResponseCode();
            r.appUrl = c.getHeaderField("Application-URL");
            InputStream in = r.codigo >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) r.corpo = texto(in);
            return r;
        } finally { c.disconnect(); }
    }

    private static String texto(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096]; int n;
        while (o.size() < LIMITE && (n = in.read(b)) > 0) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    public static boolean aberta(String ip, int porta, int ms) {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress(ip, porta), ms); return true; }
        catch (IOException e) { return false; }
    }

    public static String tag(String xml, String nome) {
        Matcher m = Pattern.compile("<(?:\\w+:)?" + nome + "(?:\\s[^>]*)?>([^<]*)<").matcher(xml);
        return m.find() ? m.group(1).trim().replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&") : "";
    }

    /**
     * TLS com o certificado próprio da TV, que nenhuma autoridade assina.
     * Com cofre, fixa o certificado do primeiro uso e recusa se ele mudar,
     * para a chave de pareamento não ir parar em outro aparelho.
     */
    public static SSLSocket tls(String ip, int porta, int ms, Cofre cofre) throws IOException { return tls(ip, porta, ms, cofre, null); }

    /** Com km, apresenta também o certificado deste celular. */
    static SSLSocket tls(String ip, int porta, int ms, final Cofre cofre, javax.net.ssl.KeyManager km) throws IOException {
        final String nomeCert = "cert:" + ip + ":" + porta;
        X509TrustManager tm = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
                if (cofre == null) return;
                String d;
                try {
                    StringBuilder sb = new StringBuilder();
                    for (byte x : MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded())) sb.append(String.format("%02x", x));
                    d = sb.toString();
                } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
                String salvo = cofre.ler(nomeCert);
                if (salvo == null) cofre.gravar(nomeCert, d);
                else if (!salvo.equals(d)) throw new CertificateException("certificado mudou");
            }
        };
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, porta), ms);
            s.setSoTimeout(ms);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(km == null ? null : new javax.net.ssl.KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
            SSLSocket t = (SSLSocket) ctx.getSocketFactory().createSocket(s, ip, porta, true);
            t.startHandshake();
            return t;
        } catch (Exception e) {
            s.close();
            for (Throwable x = e; x != null; x = x.getCause())
                if ("certificado mudou".equals(x.getMessage()))
                    throw new Canal.Negado("O certificado deste IP mudou: pode ser outro aparelho. Esqueça a TV e autorize de novo.");
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    public static byte[] pacoteWol(String mac) {
        String h = mac.replaceAll("[^0-9A-Fa-f]", "");
        if (h.length() != 12 || h.matches("0+")) return null;
        byte[] p = new byte[102];
        for (int i = 0; i < 6; i++) p[i] = (byte) 0xff;
        for (int i = 6; i < 102; i++) { int k = (i % 6) * 2; p[i] = (byte) Integer.parseInt(h.substring(k, k + 2), 16); }
        return p;
    }

    public static boolean acordar(String mac, String ip) {
        byte[] p = pacoteWol(mac);
        if (p == null) return false;
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            boolean foi = false;
            // Repete: a placa da TV em espera costuma perder pacotes soltos.
            for (int i = 0; i < 5; i++) {
                for (String d : new String[]{"255.255.255.255", ip.substring(0, ip.lastIndexOf('.')) + ".255", ip}) for (int porta : new int[]{9, 7})
                    try { s.send(new DatagramPacket(p, p.length, InetAddress.getByName(d), porta)); foi = true; } catch (IOException ignorado) {}
                Thread.sleep(150);
            }
            return foi;
        } catch (IOException e) { return false; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }
}
