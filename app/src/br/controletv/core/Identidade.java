package br.controletv.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import javax.net.ssl.X509KeyManager;

/** Certificado deste celular, criado uma vez. É por ele que a Android TV reconhece quem foi pareado. */
final class Identidade implements X509KeyManager {
    final X509Certificate cert; private final PrivateKey chave;
    private Identidade(X509Certificate c, PrivateKey k) { cert = c; chave = k; }

    static synchronized Identidade obter(Cofre cofre) throws Exception {
        String c = cofre.ler("id:cert"), k = cofre.ler("id:chave");
        if (c == null || k == null) {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048);
            KeyPair p = g.generateKeyPair();
            c = Base64.getEncoder().encodeToString(assinar(p)); k = Base64.getEncoder().encodeToString(p.getPrivate().getEncoded());
            cofre.gravar("id:cert", c); cofre.gravar("id:chave", k);
        }
        return new Identidade((X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(c))),
                KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(k))));
    }

    // O Android não tem API pública para criar certificado com chave exportável; monta o X.509 em DER.
    private static byte[] der(int tag, byte[]... partes) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); int n = 0;
        for (byte[] p : partes) n += p.length;
        o.write(tag);
        if (n < 128) o.write(n); else if (n < 256) { o.write(0x81); o.write(n); } else { o.write(0x82); o.write(n >> 8); o.write(n); }
        for (byte[] p : partes) o.write(p, 0, p.length);
        return o.toByteArray();
    }
    private static byte[] assinar(KeyPair p) throws Exception {
        byte[] alg = der(0x30, new byte[]{6, 9, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 1, 1, 11}, new byte[]{5, 0});
        byte[] nome = der(0x30, der(0x31, der(0x30, new byte[]{6, 3, 0x55, 4, 3}, der(0x0c, "Controle TV".getBytes(StandardCharsets.UTF_8)))));
        byte[] validade = der(0x30, der(0x17, "200101000000Z".getBytes(StandardCharsets.US_ASCII)), der(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] tbs = der(0x30, der(0xa0, new byte[]{2, 1, 2}), der(2, new BigInteger(64, new SecureRandom()).setBit(64).toByteArray()),
                alg, nome, validade, nome, p.getPublic().getEncoded());
        Signature s = Signature.getInstance("SHA256withRSA"); s.initSign(p.getPrivate()); s.update(tbs);
        return der(0x30, tbs, alg, der(3, new byte[]{0}, s.sign()));
    }

    // Sempre oferece o certificado, mesmo que a TV liste outros emissores.
    public String chooseClientAlias(String[] t, Principal[] e, Socket s) { for (String x : t) if (x.startsWith("RSA")) return "tv"; return null; }
    public String[] getClientAliases(String t, Principal[] e) { return new String[]{"tv"}; }
    public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{cert}; }
    public PrivateKey getPrivateKey(String a) { return chave; }
    public String[] getServerAliases(String t, Principal[] e) { return null; }
    public String chooseServerAlias(String t, Principal[] e, Socket s) { return null; }
}
