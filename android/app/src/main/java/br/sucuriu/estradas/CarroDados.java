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
    public static class Linha { String nome; int n; int cor; boolean cascalho; double[] p; }
    public static class Ponto { double lat, lon; String tipo; }

    static final String ARQ = "carro.json", ARQ_PTS = "carro_pontos.json";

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
    static long lidoEm = -1;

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
                l.nome = o.optString("f", ""); l.n = o.optInt("n", 0); l.cascalho = o.optInt("k", 0) == 1;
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
        } catch (Exception e) { /* sem dados ainda: o mapa do carro fica só com a posição */ }
        linhas = L; pontos = P;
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
