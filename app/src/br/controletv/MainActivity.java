package br.controletv;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.ConsumerIrManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import br.controletv.core.Canal;
import br.controletv.core.Cofre;
import br.controletv.core.Infra;
import br.controletv.core.Motor;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView web;
    private Motor motor;
    private ConsumerIrManager ir;
    private final ExecutorService comandos = Executors.newSingleThreadExecutor(), tarefas = Executors.newCachedThreadPool();
    private final AtomicBoolean procurando = new AtomicBoolean();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        final SharedPreferences sp = getSharedPreferences("tvs", MODE_PRIVATE);
        Cofre cofre = new Cofre() {
            public String ler(String c) { return sp.getString(c, null); }
            public void gravar(String c, String v) { sp.edit().putString(c, v).apply(); }
        };
        ConsumerIrManager m = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
        ir = m != null && m.hasIrEmitter() ? m : null;
        Infra.Emissor em = ir == null ? null : (hz, p) -> ir.transmit(hz, p);
        motor = new Motor(cofre, new Motor.Ouvinte() {
            public void tv(String j) { js("aoAcharTv", j); }
            public void progresso(String t) { js("aoProgredir", JSONObject.quote(t)); }
        }, em);
        web = new WebView(this);
        web.setBackgroundColor(0xFF12161C);
        web.getSettings().setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            // A ponte só pode existir para a tela embutida no app.
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(new Ponte(), "app");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private void js(String funcao, String json) {
        String seguro = json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        runOnUiThread(() -> web.evaluateJavascript(funcao + "(" + seguro + ")", null));
    }

    /**
     * Endereços em volta do celular: Wi-Fi, cabo, ou o ponto de acesso do próprio celular com a TV conectada nele.
     * Também prende o app ao Wi-Fi: sem internet, o Android mandaria o tráfego pelos dados móveis.
     */
    private synchronized List<String> vizinhos() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        List<String> meus = new ArrayList<>(); Network wifi = null; vpn = false;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n); LinkProperties p = cm.getLinkProperties(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) { vpn = true; continue; }
            if (c == null || p == null || !(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            for (LinkAddress a : p.getLinkAddresses()) if (a.getAddress() instanceof Inet4Address) { meus.add(a.getAddress().getHostAddress()); wifi = n; }
        }
        boolean pontoDeAcesso = false;
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!i.isUp() || i.isLoopback() || i.isPointToPoint() || i.getName().matches("(rmnet|ccmni|radio|tun|ppp|dummy|v4-).*")) continue;
                for (InetAddress a : Collections.list(i.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress() && !meus.contains(a.getHostAddress())) { meus.add(a.getHostAddress()); pontoDeAcesso = true; }
            }
        } catch (java.net.SocketException ignorado) {}
        cm.bindProcessToNetwork(pontoDeAcesso ? null : wifi);
        vpn = vpn && meus.isEmpty(); // na mesma rede, o caminho direto é melhor
        motor.remoto(meus.isEmpty());
        if (vpn) return motor.redesConhecidas();
        List<String> l = new ArrayList<>();
        for (String ip : meus) {
            String base = ip.substring(0, ip.lastIndexOf('.') + 1);
            for (int i = 1; i < 255; i++) if (!l.contains(base + i) && !meus.contains(base + i)) l.add(base + i);
        }
        return l;
    }
    private volatile boolean vpn;
    private static final String SEM_REDE = "Só com os dados móveis o celular não alcança a TV. Veja abaixo como usar sem Wi-Fi.",
            VPN_NOVA = "VPN ligada, mas o app ainda não conhece nenhuma TV. Na aba Pelo IP, digite o IP dela.";

    private interface Busca { String fazer(List<String> ips) throws Exception; }
    private void buscar(Busca b) {
        if (!procurando.compareAndSet(false, true)) return;
        tarefas.execute(() -> {
            WifiManager w = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            WifiManager.MulticastLock tr = w.createMulticastLock("controletv");
            String erro;
            try { tr.acquire(); List<String> ips = vizinhos(); erro = ips.isEmpty() && !vpn ? SEM_REDE : b.fazer(ips); }
            catch (Canal.Negado e) { erro = e.getMessage(); }
            catch (Exception e) { erro = "A busca falhou: " + e.getMessage(); }
            finally { if (tr.isHeld()) tr.release(); procurando.set(false); }
            js("aoTerminar", JSONObject.quote(erro));
        });
    }

    private interface Acao { JSONObject fazer() throws Exception; }
    private void responder(ExecutorService e, int id, String ip, Acao a) {
        e.execute(() -> {
            JSONObject r = new JSONObject();
            try {
                try { r = a.fazer(); } catch (Exception x) { r.put("ok", false).put("msg", "Erro: " + x.getMessage()); }
                r.put("tv", new JSONObject("{\"x\":" + motor.estado(ip) + "}").opt("x"));
            } catch (org.json.JSONException ignorado) {}
            js("aoResponder", "[" + id + "," + r + "]");
        });
    }

    private final class Ponte {
        @JavascriptInterface public boolean temInfra() { return ir != null; }
        @JavascriptInterface public void procurar() { buscar(ips -> { if (ips.isEmpty()) return VPN_NOVA; motor.procurar(ips); return ""; }); }
        @JavascriptInterface public void adivinhar(String faixa) { buscar(ips -> { motor.adivinhar(faixa, ips); return ""; }); }
        @JavascriptInterface public void parar() { motor.parar(); }
        @JavascriptInterface public String desligadas() { return motor.desligadas(); }
        @JavascriptInterface public void conectar(int id, String ip) {
            responder(tarefas, id, ip, () -> vizinhos().isEmpty() && !vpn ? new JSONObject().put("ok", false).put("msg", SEM_REDE) : motor.conectar(ip));
        }
        @JavascriptInterface public void enviar(int id, String ip, String tecla) {
            runOnUiThread(() -> web.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY));
            responder(comandos, id, ip, () -> motor.enviar(ip, tecla));
        }
        @JavascriptInterface public void infra(int id, String marca, String tecla) { responder(comandos, id, "", () -> motor.infra(marca, tecla)); }
        @JavascriptInterface public void autorizar(int id, String ip, String canal, String chave) { responder(tarefas, id, ip, () -> motor.autorizar(ip, canal, chave)); }
        @JavascriptInterface public void esquecer(String ip) { motor.esquecer(ip); }
    }

    /** O Wi-Fi pode ter caído ou voltado enquanto o app estava fechado. */
    @Override protected void onResume() { super.onResume(); tarefas.execute(this::vizinhos); }
    @Override public void onBackPressed() {
        web.evaluateJavascript("voltar()", r -> { if (!"true".equals(r)) finish(); });
    }
    @Override protected void onDestroy() { comandos.shutdown(); tarefas.shutdown(); web.destroy(); super.onDestroy(); }
}
