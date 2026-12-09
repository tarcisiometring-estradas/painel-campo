package br.sucuriu.estradas;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.provider.OpenableColumns;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import org.json.JSONObject;
import java.util.Locale;
import android.util.Base64;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** App Estradas Sucuriú: abre o app web e recebe PDFs do WhatsApp ("Abrir com" e "Compartilhar"). */
public class MainActivity extends Activity {
    static final String BASE = "https://tarcisiometring-estradas.github.io/painel-campo/";
    WebView web;
    ValueCallback<Uri[]> escolha;
    GeolocationPermissions.Callback geoCb; String geoOrigem;
    /* arquivos recebidos esperando a página buscar */
    final List<String> nomes = new ArrayList<>();
    final List<byte[]> dados = new ArrayList<>();
    /* "Fala, Piá": reconhecimento de voz e fala do próprio Android (funciona sem internet com o pacote de voz offline) */
    SpeechRecognizer rec; TextToSpeech tts; boolean ttsOk = false;
    void js(String fn, String arg) { final String c = "window." + fn + "&&window." + fn + "(" + JSONObject.quote(arg) + ")"; runOnUiThread(() -> web.evaluateJavascript(c, null)); }
    void iniciarTts() {
        if (tts != null) return;
        tts = new TextToSpeech(this, st -> {
            if (st != TextToSpeech.SUCCESS) return;
            Locale br = new Locale("pt", "BR"); tts.setLanguage(br); ttsOk = true;
            try { /* prefere voz masculina e que funcione sem internet */
                Voice esc = null;
                for (Voice v : tts.getVoices()) {
                    if (v.getLocale() == null || !"pt".equals(v.getLocale().getLanguage())) continue;
                    if (v.isNetworkConnectionRequired()) continue;
                    String n = v.getName().toLowerCase(Locale.ROOT);
                    boolean masc = n.contains("ptd") || n.contains("male") && !n.contains("female") || v.getFeatures() != null && v.getFeatures().contains("male");
                    if (masc) { esc = v; break; }
                }
                if (esc != null) tts.setVoice(esc);
            } catch (Exception e) { }
            tts.setPitch(1.2f); tts.setSpeechRate(1.1f);
        });
    }
    void ouvirAgora() {
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) { js("piaErro", "sem-reconhecedor"); return; }
            if (rec == null) rec = SpeechRecognizer.createSpeechRecognizer(this);
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR");
            i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            rec.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle p) { js("piaPronto", ""); }
                public void onBeginningOfSpeech() { }
                public void onRmsChanged(float v) { }
                public void onBufferReceived(byte[] b) { }
                public void onEndOfSpeech() { }
                public void onError(int e) { js("piaErro", e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || e == SpeechRecognizer.ERROR_SERVER ? "sem-pacote" : e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ? "microfone" : e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || e == SpeechRecognizer.ERROR_NO_MATCH ? "nada" : "erro-" + e); }
                public void onResults(Bundle r) { ArrayList<String> L = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION); js("piaResultado", L != null && !L.isEmpty() ? L.get(0) : ""); }
                public void onPartialResults(Bundle r) { ArrayList<String> L = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION); if (L != null && !L.isEmpty()) js("piaParcial", L.get(0)); }
                public void onEvent(int t, Bundle p) { }
            });
            rec.startListening(i);
        } catch (Exception e) { js("piaErro", "erro"); }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        /* Android 15+ desenha por baixo das barras do sistema: a moldura afasta o app da barra de status e dos botões */
        final android.widget.FrameLayout moldura = new android.widget.FrameLayout(this);
        moldura.setBackgroundColor(0xFF1B3A2F);
        moldura.addView(web, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(moldura);
        if (Build.VERSION.SDK_INT >= 30) moldura.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets i = ins.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return android.view.WindowInsets.CONSUMED;
        });
        /* Android 13+ (e obrigatório no 16): botão voltar volta a tela do app em vez de fechar */
        if (Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> { if (web.canGoBack()) web.goBack(); else finish(); });
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setAllowFileAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.addJavascriptInterface(new Ponte(), "EstradasApp");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (u.toString().startsWith(BASE)) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onGeolocationPermissionsShowPrompt(String origem, GeolocationPermissions.Callback cb) {
                if (temLocal()) cb.invoke(origem, true, true);
                else { geoCb = cb; geoOrigem = origem; requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1); }
            }
            @Override public void onPermissionRequest(PermissionRequest r) { r.grant(r.getResources()); }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (escolha != null) escolha.onReceiveValue(null);
                escolha = cb;
                /* campo de foto com "capture": abre a CÂMERA direto */
                if (p.isCaptureEnabled()) { abrirCamera(); return true; }
                try { startActivityForResult(p.createIntent(), 2); } catch (Exception e) { escolha = null; return false; }
                return true;
            }
        });
        if (Build.VERSION.SDK_INT >= 23 && !temLocal())
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
        /* só lê o arquivo numa abertura nova; voltar de outro app (ou o Android recriar a tela) não importa de novo */
        boolean deHistorico = (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        boolean chegou = b == null && !deHistorico && receber(getIntent());
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (b != null) web.restoreState(b);
        else web.loadUrl(chegou ? BASE + "meusmapas.html?app=1" : BASE);
    }

    Uri fotoUri;
    void abrirCamera() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 4); return;
        }
        try {
            File dir = new File(getCacheDir(), "fotos"); dir.mkdirs();
            File f = new File(dir, "foto_" + System.currentTimeMillis() + ".jpg");
            fotoUri = FileProvider.getUriForFile(this, getPackageName() + ".arquivos", f);
            Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, fotoUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, 3);
        } catch (Exception e) { if (escolha != null) { escolha.onReceiveValue(null); escolha = null; } }
    }

    /* pede (uma vez) para o Android não pôr o app para dormir: sem isso a Samsung corta o GPS com a tela apagada */
    void pedirBateria() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) return;
            android.content.SharedPreferences sp = getSharedPreferences("app", MODE_PRIVATE);
            if (sp.getInt("bateria_pedida", 0) >= 2) return;
            sp.edit().putInt("bateria_pedida", sp.getInt("bateria_pedida", 0) + 1).apply();
            runOnUiThread(() -> { try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) { } });
        } catch (Exception e) { }
    }
    @JavascriptInterface public boolean bateriaLivre() { try { return Build.VERSION.SDK_INT < 23 || ((PowerManager) getSystemService(POWER_SERVICE)).isIgnoringBatteryOptimizations(getPackageName()); } catch (Exception e) { return true; } }

    boolean temLocal() {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        if (req == 9) { if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) ouvirAgora(); else js("piaErro", "microfone"); return; }
        if (req == 1 && geoCb != null) { geoCb.invoke(geoOrigem, temLocal(), true); geoCb = null; }
        if (req == 4) { if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) abrirCamera(); else if (escolha != null) { escolha.onReceiveValue(null); escolha = null; } }
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (receber(i)) web.loadUrl(BASE + "meusmapas.html?app=1");
        setIntent(new Intent(Intent.ACTION_MAIN));
    }

    /** lê o(s) PDF(s) que vieram do WhatsApp */
    boolean receber(Intent i) {
        if (i == null) return false;
        List<Uri> us = new ArrayList<>();
        String a = i.getAction();
        if (Intent.ACTION_VIEW.equals(a) && i.getData() != null) us.add(i.getData());
        else if (Intent.ACTION_SEND.equals(a)) { Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM); if (u != null) us.add(u); }
        else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) { ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) us.addAll(l); }
        boolean ok = false;
        for (Uri u : us) {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                synchronized (dados) { dados.add(out.toByteArray()); nomes.add(nome(u)); }
                ok = true;
            } catch (Exception e) { }
        }
        return ok;
    }

    String nome(Uri u) {
        String n = null;
        try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) { int k = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (k >= 0) n = c.getString(k); }
        } catch (Exception e) { }
        if (n == null) { n = u.getLastPathSegment(); }
        if (n == null) n = "Mapa.pdf";
        if (!n.toLowerCase().endsWith(".pdf")) n = n + ".pdf";
        return n;
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (req == 3 && escolha != null) { escolha.onReceiveValue(res == RESULT_OK && fotoUri != null ? new Uri[]{fotoUri} : null); escolha = null; return; }
        if (req == 2 && escolha != null) {
            Uri[] r = null;
            if (res == RESULT_OK && d != null) {
                if (d.getClipData() != null) { int n = d.getClipData().getItemCount(); r = new Uri[n]; for (int k = 0; k < n; k++) r[k] = d.getClipData().getItemAt(k).getUri(); }
                else if (d.getData() != null) r = new Uri[]{d.getData()};
            }
            escolha.onReceiveValue(r); escolha = null;
        }
    }

    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else super.onBackPressed(); }
    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); web.saveState(b); }

    /** ponte JavaScript ⇄ celular */
    class Ponte {
        @JavascriptInterface public int quantos() { synchronized (dados) { return dados.size(); } }
        @JavascriptInterface public String nome(int k) { synchronized (dados) { return k < nomes.size() ? nomes.get(k) : ""; } }
        @JavascriptInterface public int tamanho(int k) { synchronized (dados) { return k < dados.size() ? dados.get(k).length : 0; } }
        /* pedaços de até 512 KB em base64, para não travar a ponte com PDF grande */
        @JavascriptInterface public String pedaco(int k, int ini, int len) {
            synchronized (dados) {
                if (k >= dados.size()) return "";
                byte[] d = dados.get(k); int fim = Math.min(d.length, ini + len);
                if (ini >= fim) return "";
                return Base64.encodeToString(d, ini, fim - ini, Base64.NO_WRAP);
            }
        }
        @JavascriptInterface public void limpar() { synchronized (dados) { dados.clear(); nomes.clear(); } }
        /* exportar anotações: abre WhatsApp / e-mail com o arquivo */
        @JavascriptInterface public void compartilhar(String nomeArq, String b64, String mime, String texto) {
            try {
                File dir = new File(getCacheDir(), "exportar"); dir.mkdirs();
                File f = new File(dir, nomeArq.replaceAll("[^\\w\\-. ]", "_"));
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(Base64.decode(b64, Base64.DEFAULT)); }
                Uri u = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".arquivos", f);
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType(mime); i.putExtra(Intent.EXTRA_STREAM, u); i.putExtra(Intent.EXTRA_TEXT, texto); i.putExtra(Intent.EXTRA_SUBJECT, nomeArq);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> startActivity(Intent.createChooser(i, "Enviar anotações")));
            } catch (Exception e) { }
        }
        @JavascriptInterface public String versao() { return "2.2"; }
        /* Android Auto: o app deixa os trechos e pontos prontos para o carro e recolhe o que foi marcado no carro */
        @JavascriptInterface public void carroDados(String j) { CarroDados.gravar(MainActivity.this, CarroDados.ARQ, j); }
        @JavascriptInterface public String carroPontos() { return CarroDados.recolher(MainActivity.this); }
        @JavascriptInterface public String carroFinais() { return CarroDados.recolherFinais(MainActivity.this); }
        @JavascriptInterface public boolean carroCamada(String nome, String b64) { return CarroDados.gravarCamada(MainActivity.this, nome, b64); }
        @JavascriptInterface public String carroCamadas() { return CarroDados.camadasGuardadas(MainActivity.this); }
        @JavascriptInterface public void carroCamadasLimpar() { CarroDados.limparCamadas(MainActivity.this); }
        @JavascriptInterface public boolean bateriaOk() { return bateriaLivre(); }
        @JavascriptInterface public boolean temVoz() { return true; }
        @JavascriptInterface public void ouvir() {
            runOnUiThread(() -> {
                iniciarTts();
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 9);
                else ouvirAgora();
            });
        }
        @JavascriptInterface public void pararOuvir() { runOnUiThread(() -> { try { if (rec != null) rec.stopListening(); } catch (Exception e) { } }); }
        @JavascriptInterface public void falar(String t) {
            runOnUiThread(() -> { iniciarTts(); if (ttsOk) tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "pia");
                else web.postDelayed(() -> { if (ttsOk) tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "pia"); }, 900); });
        }
        @JavascriptInterface public void prepararVoz() { runOnUiThread(() -> iniciarTts()); }
        /* trilha com a tela desligada (serviço em primeiro plano) */
        @JavascriptInterface public boolean trilhaIniciar() {
            if (!temLocal()) { runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1)); return false; }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                runOnUiThread(() -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 5));
            pedirBateria();
            try { TrilhaServico.iniciar(MainActivity.this); return true; } catch (Exception e) { return false; }
        }
        @JavascriptInterface public void trilhaParar() { TrilhaServico.pararServico(MainActivity.this); }
        @JavascriptInterface public boolean trilhaAtiva() { return TrilhaServico.ativo; }
        @JavascriptInterface public int trilhaQuantos() { return TrilhaServico.quantos(MainActivity.this); }
        @JavascriptInterface public String trilhaPontos(int desde) { return TrilhaServico.pontos(MainActivity.this, desde); }
        @JavascriptInterface public void trilhaLimpar() { TrilhaServico.pararServico(MainActivity.this); TrilhaServico.limpar(MainActivity.this); }
    }
}
