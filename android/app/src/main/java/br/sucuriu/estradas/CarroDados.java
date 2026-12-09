package br.sucuriu.estradas;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/* Dados que o app do celular deixa prontos para o carro (trechos coloridos e pontos marcados)
   e os pontos marcados no carro, que o app do celular recolhe depois. Tudo dentro do próprio app (pasta privada). */
public class CarroDados {
    public static class Linha { String nome, mapa; int n; int cor; boolean cascalho; double[] p; }
    /* mapa detalhado de estradas (PDF oficial) guardado para o carro: pixel → lat = A0+A1·x+A2·y, lon = B0+B1·x+B2·y */
    public static class Cam { String arq; double[] A, B; int w, h; double x0, y0, x1, y1; }
    static final int COR_PRONTO = 0xFF2E8B57;
    public static class Ponto { double lat, lon; String tipo; }

    static final String ARQ = "carro.json", ARQ_PTS = "carro_pontos.json", ARQ_FIN = "carro_finais.json", PASTA_CAM = "carro_cam";

    static String ler(Context c, String nome) {
        File f = new File(c.getFilesDir(), nome);
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()]; int off = 0, r;
            while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) off += r;
            return new String(b, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }
    static synchronized void gravar(Context c, String nome, String txt) {
        File tmp = new File(c.getFilesDir(), nome + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(txt.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        tmp.renameTo(new File(c.getFilesDir(), nome));
    }

    /* formato: {"l":[{"f":"Hemas · Acesso","n":11,"c":"#2E8B57","k":1,"p":[lat,lon,lat,lon,…]}],"pt":[[lat,lon,"Buraco"],…]} */
    static List<Linha> linhas = new ArrayList<>();
    static List<Ponto> pontos = new ArrayList<>();
    static List<Cam> cams = new ArrayList<>();
    static boolean podeFinalizar = false;
    static long lidoEm = -1;
    static volatile int rev = 0; /* muda quando um trecho é finalizado no carro: o mapa do carro se refaz */

    static synchronized void carregar(Context c) {
        File f = new File(c.getFilesDir(), ARQ);
        long m = f.exists() ? f.lastModified() : 0;
        if (m == lidoEm) return;
        lidoEm = m;
        List<Linha> L = new ArrayList<>(); List<Ponto> P = new ArrayList<>();
        try {
            JSONObject j = new JSONObject(ler(c, ARQ));
            JSONArray a = j.optJSONArray("l");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i); Linha l = new Linha();
                l.nome = o.optString("f", ""); l.mapa = o.optString("i", ""); l.n = o.optInt("n", 0); l.cascalho = o.optInt("k", 0) == 1;
                try { l.cor = android.graphics.Color.parseColor(o.optString("c", "#A9ADA6")); } catch (Exception e) { l.cor = 0xFFA9ADA6; }
                JSONArray p = o.getJSONArray("p"); l.p = new double[p.length()];
                for (int k = 0; k < p.length(); k++) l.p[k] = p.getDouble(k);
                if (l.p.length >= 4) L.add(l);
            }
            JSONArray q = j.optJSONArray("pt");
            for (int i = 0; q != null && i < q.length(); i++) {
                JSONArray o = q.getJSONArray(i); Ponto pt = new Ponto();
                pt.lat = o.getDouble(0); pt.lon = o.getDouble(1); pt.tipo = o.optString(2, "Ponto"); P.add(pt);
            }
            podeFinalizar = j.optInt("pf", 0) == 1;
            List<Cam> C = new ArrayList<>();
            JSONArray ca = j.optJSONArray("cam");
            for (int i = 0; ca != null && i < ca.length(); i++) {
                JSONObject o = ca.getJSONObject(i); Cam cm = new Cam();
                cm.arq = limpo(o.optString("a", "")); cm.w = o.optInt("w", 0); cm.h = o.optInt("h", 0);
                JSONArray a1 = o.getJSONArray("A"), b1 = o.getJSONArray("B");
                cm.A = new double[]{a1.getDouble(0), a1.getDouble(1), a1.getDouble(2)};
                cm.B = new double[]{b1.getDouble(0), b1.getDouble(1), b1.getDouble(2)};
                if (cm.arq.isEmpty() || cm.w <= 0 || cm.h <= 0 || !new File(new File(c.getFilesDir(), PASTA_CAM), cm.arq + ".jpg").exists()) continue;
                cm.x0 = cm.y0 = 1e18; cm.x1 = cm.y1 = -1e18;
                for (int k = 0; k < 4; k++) {
                    double u = (k & 1) * cm.w, v = (k >> 1) * cm.h;
                    double x = CarroMalha.mx(cm.B[0] + cm.B[1] * u + cm.B[2] * v), y = CarroMalha.my(cm.A[0] + cm.A[1] * u + cm.A[2] * v);
                    cm.x0 = Math.min(cm.x0, x); cm.x1 = Math.max(cm.x1, x); cm.y0 = Math.min(cm.y0, y); cm.y1 = Math.max(cm.y1, y);
                }
                C.add(cm);
            }
            cams = C;
        } catch (Exception e) { /* sem dados ainda: o mapa do carro fica só com a posição */ }
        /* trecho finalizado no carro que o celular ainda não recolheu: continua verde */
        try {
            String t = ler(c, ARQ_FIN);
            if (!t.isEmpty()) { JSONArray fa = new JSONArray(t); for (int i = 0; i < fa.length(); i++) { JSONArray o = fa.getJSONArray(i); pintar(L, o.getString(0), o.getInt(1)); } }
        } catch (Exception e) { }
        linhas = L; pontos = P;
    }

    static String limpo(String s) { return s.replaceAll("[^A-Za-z0-9_\\-]", "_"); }
    static void pintar(List<Linha> L, String mapa, int n) { for (Linha l : L) if (l.n == n && mapa.equals(l.mapa)) l.cor = COR_PRONTO; }

    /* trecho finalizado no carro: guarda para o celular levar ao Painel de Campo e já pinta de verde no carro */
    static synchronized void finalizar(Context c, String mapa, int n) {
        JSONArray a;
        try { String t = ler(c, ARQ_FIN); a = t.isEmpty() ? new JSONArray() : new JSONArray(t); } catch (Exception e) { a = new JSONArray(); }
        try { JSONArray o = new JSONArray(); o.put(mapa); o.put(n); o.put(System.currentTimeMillis()); a.put(o); } catch (Exception e) { return; }
        gravar(c, ARQ_FIN, a.toString());
        pintar(linhas, mapa, n); rev++;
    }
    static synchronized String recolherFinais(Context c) {
        String t = ler(c, ARQ_FIN);
        new File(c.getFilesDir(), ARQ_FIN).delete();
        return t.isEmpty() ? "[]" : t;
    }

    /* mapas oficiais para o carro (vêm do celular, só para quem tem liberação dos mapas) */
    static boolean gravarCamada(Context c, String nome, String b64) {
        try {
            File d = new File(c.getFilesDir(), PASTA_CAM); d.mkdirs();
            byte[] b = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            File tmp = new File(d, limpo(nome) + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(b); }
            return tmp.renameTo(new File(d, limpo(nome) + ".jpg"));
        } catch (Exception e) { return false; }
    }
    static String camadasGuardadas(Context c) {
        JSONArray a = new JSONArray();
        File[] fs = new File(c.getFilesDir(), PASTA_CAM).listFiles();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".jpg")) a.put(f.getName().substring(0, f.getName().length() - 4));
        return a.toString();
    }
    static void limparCamadas(Context c) {
        File[] fs = new File(c.getFilesDir(), PASTA_CAM).listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }

    /* ponto marcado no carro: guarda para o celular recolher e já mostra no mapa do carro */
    static synchronized void marcar(Context c, double lat, double lon, String tipo) {
        JSONArray a;
        try { String t = ler(c, ARQ_PTS); a = t.isEmpty() ? new JSONArray() : new JSONArray(t); } catch (Exception e) { a = new JSONArray(); }
        try {
            JSONArray o = new JSONArray(); o.put(lat); o.put(lon); o.put(tipo); o.put(System.currentTimeMillis());
            a.put(o);
        } catch (Exception e) { return; }
        gravar(c, ARQ_PTS, a.toString());
        Ponto p = new Ponto(); p.lat = lat; p.lon = lon; p.tipo = tipo;
        List<Ponto> nova = new ArrayList<>(pontos); nova.add(p); pontos = nova;
    }

    /* o celular recolhe os pontos marcados no carro (e o arquivo é zerado) */
    static synchronized String recolher(Context c) {
        String t = ler(c, ARQ_PTS);
        new File(c.getFilesDir(), ARQ_PTS).delete();
        return t.isEmpty() ? "[]" : t;
    }
}
