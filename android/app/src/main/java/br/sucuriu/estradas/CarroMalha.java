package br.sucuriu.estradas;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/* Mapa de estradas por baixo dos trechos na tela do carro (OpenStreetMap, já dentro do app: funciona sem internet).
   Gerado por ferramentas/malha_carro.py a partir de dados/estradas.json e dados/rodovias.
   Coordenadas em metros numa projeção plana única (X = leste, Y = norte). */
public class CarroMalha {
    static final double KX = Math.cos(Math.toRadians(-20.0)) * 111320.0, KY = 110540.0;
    static double mx(double lon) { return lon * KX; }
    static double my(double lat) { return lat * KY; }

    /* classes da malha: 0..2 asfalto, 3/4/6 vicinal, 5/7 estrada de terra / carreador */
    static boolean asfalto(int c) { return c <= 2; }
    static boolean terra(int c) { return c == 5 || c == 7; }

    public static class Rod { char tipo; boolean semAsfalto; String nome; double[] x, y; double x0, y0, x1, y1; }

    static volatile boolean pronta = false;
    private static boolean carregando = false;
    static double[] NX, NY;          /* nós */
    static int[] EA, EB; static byte[] EC; /* arestas */
    static int[] FO; static double[] FX, FY; /* forma das estradas: pontos do meio da aresta i = FO[i]..FO[i+1]-1 */
    static List<Rod> rods = new ArrayList<>();
    static final double CEL = 2000;  /* grade de 2 km para achar as estradas perto */
    static HashMap<Long, int[]> grade = new HashMap<>();

    static long chave(long gx, long gy) { return (gx << 32) ^ (gy & 0xffffffffL); }

    /* abre o mapa uma vez (≈1 s, fora da tela principal) */
    static void carregar(Context c) {
        synchronized (CarroMalha.class) { if (pronta || carregando) return; carregando = true; }
        try (InputStream in = c.getAssets().open("malha.bin")) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(5 << 20);
            byte[] t = new byte[1 << 16]; int r;
            while ((r = in.read(t)) > 0) bo.write(t, 0, r);
            ByteBuffer b = ByteBuffer.wrap(bo.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
            if (b.get() != 'M' || b.get() != 'L' || b.get() != 'H' || b.get() != '2') return;
            int x0 = b.getInt(), y0 = b.getInt(), nn = b.getInt();
            double[] X = new double[nn], Y = new double[nn];
            for (int i = 0; i < nn; i++) { X[i] = mx((b.getInt() + x0) / 1e5); Y[i] = my((b.getInt() + y0) / 1e5); }
            int ne = b.getInt();
            int[] A = new int[ne], B = new int[ne], O = new int[ne + 1]; byte[] C = new byte[ne];
            double[] SX = new double[1 << 18], SY = new double[1 << 18]; int ns = 0;
            for (int i = 0; i < ne; i++) {
                A[i] = b.getInt(); B[i] = b.getInt(); C[i] = b.get(); int nf = b.getShort();
                O[i] = ns;
                if (ns + nf > SX.length) { int t2 = Math.max(SX.length * 2, ns + nf); SX = java.util.Arrays.copyOf(SX, t2); SY = java.util.Arrays.copyOf(SY, t2); }
                for (int k = 0; k < nf; k++) { SX[ns] = mx((b.getInt() + x0) / 1e5); SY[ns] = my((b.getInt() + y0) / 1e5); ns++; }
            }
            O[ne] = ns;
            int nr = b.getInt(); List<Rod> R = new ArrayList<>(nr);
            for (int i = 0; i < nr; i++) {
                Rod o = new Rod(); o.tipo = (char) b.get(); o.semAsfalto = b.get() == 1;
                byte[] nb = new byte[b.getShort()]; b.get(nb); o.nome = new String(nb, StandardCharsets.UTF_8);
                int np = b.getInt(); o.x = new double[np]; o.y = new double[np];
                o.x0 = o.y0 = 1e18; o.x1 = o.y1 = -1e18;
                for (int k = 0; k < np; k++) {
                    o.x[k] = mx(b.getFloat()); o.y[k] = my(b.getFloat());
                    o.x0 = Math.min(o.x0, o.x[k]); o.x1 = Math.max(o.x1, o.x[k]); o.y0 = Math.min(o.y0, o.y[k]); o.y1 = Math.max(o.y1, o.y[k]);
                }
                R.add(o);
            }
            /* grade: cada estrada entra em todas as células por onde passa (estradas longas também aparecem) */
            HashMap<Long, int[]> G = new HashMap<>(); HashMap<Long, Integer> n = new HashMap<>(); java.util.HashSet<Long> marca = new java.util.HashSet<>();
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < ne; i++) {
                    long ult = Long.MIN_VALUE;
                    int np = O[i + 1] - O[i] + 2;
                    for (int q = 0; q + 1 < np; q++) {
                        double ax = q == 0 ? X[A[i]] : SX[O[i] + q - 1], ay = q == 0 ? Y[A[i]] : SY[O[i] + q - 1];
                        double bx = q + 1 == np - 1 ? X[B[i]] : SX[O[i] + q], by = q + 1 == np - 1 ? Y[B[i]] : SY[O[i] + q];
                        int passos = 1 + (int) (Math.hypot(bx - ax, by - ay) / (CEL / 2));
                        for (int st = 0; st <= passos; st++) {
                            double u = (double) st / passos;
                            long k = chave((long) Math.floor((ax + (bx - ax) * u) / CEL), (long) Math.floor((ay + (by - ay) * u) / CEL));
                            if (k == ult) continue; ult = k;
                            if (pass == 0) { if (marca.add(k)) n.merge(k, 1, Integer::sum); }
                            else if (marca.add(k)) { int[] a = G.get(k); int p = n.merge(k, -1, Integer::sum); a[a.length - 1 - p] = i; }
                        }
                    }
                    marca.clear();
                }
                if (pass == 0) for (java.util.Map.Entry<Long, Integer> en : n.entrySet()) G.put(en.getKey(), new int[en.getValue()]);
            }
            NX = X; NY = Y; EA = A; EB = B; EC = C; FO = O; FX = SX; FY = SY; rods = R; grade = G; pronta = true;
        } catch (Exception e) { /* sem o mapa de estradas: o carro mostra só os trechos */ }
        finally { synchronized (CarroMalha.class) { carregando = false; } }
    }

    /* estradas (índices) dentro do quadrado [x0..x1]×[y0..y1]; pode repetir — quem usa marca as já vistas */
    static void perto(double x0, double y0, double x1, double y1, IntLista out) {
        long gx0 = (long) Math.floor(x0 / CEL), gx1 = (long) Math.floor(x1 / CEL), gy0 = (long) Math.floor(y0 / CEL), gy1 = (long) Math.floor(y1 / CEL);
        for (long gx = gx0; gx <= gx1; gx++) for (long gy = gy0; gy <= gy1; gy++) {
            int[] a = grade.get(chave(gx, gy));
            if (a != null) out.add(a);
        }
    }

    static double distSeg(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, L = dx * dx + dy * dy;
        double u = L > 0 ? Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / L)) : 0;
        return Math.hypot(ax + u * dx - px, ay + u * dy - py);
    }

    /* em que estrada o carro está: "BR-158 · asfalto", "MS-112 · terra", "Estrada de terra", "Vicinal" (ou null se longe de tudo) */
    static String estradaAqui(double x, double y) {
        if (!pronta) return null;
        Rod melhor = null; double dm = 45;
        for (Rod r : rods) {
            if (x < r.x0 - dm || x > r.x1 + dm || y < r.y0 - dm || y > r.y1 + dm) continue;
            for (int k = 1; k < r.x.length; k++) {
                double d = distSeg(x, y, r.x[k - 1], r.y[k - 1], r.x[k], r.y[k]);
                if (d < dm) { dm = d; melhor = r; }
            }
        }
        if (melhor != null) return melhor.nome + (melhor.semAsfalto ? " · terra" : " · asfalto");
        IntLista l = new IntLista(); perto(x - 40, y - 40, x + 40, y + 40, l);
        int cls = -1; double de = 40;
        for (int j = 0; j < l.n; j++) {
            int i = l.v[j];
            double d = distAresta(i, x, y);
            if (d < de) { de = d; cls = EC[i]; }
        }
        if (cls < 0) return null;
        return asfalto(cls) ? "Estrada asfaltada" : terra(cls) ? "Estrada de terra" : "Vicinal";
    }

    /* ponto q da aresta i (0 = nó A, último = nó B) */
    static int pontos(int i) { return FO[i + 1] - FO[i] + 2; }
    static double px(int i, int q) { int np = pontos(i); return q == 0 ? NX[EA[i]] : q == np - 1 ? NX[EB[i]] : FX[FO[i] + q - 1]; }
    static double py(int i, int q) { int np = pontos(i); return q == 0 ? NY[EA[i]] : q == np - 1 ? NY[EB[i]] : FY[FO[i] + q - 1]; }
    static double distAresta(int i, double x, double y) {
        double b = 1e18; int np = pontos(i);
        for (int q = 0; q + 1 < np; q++) b = Math.min(b, distSeg(x, y, px(i, q), py(i, q), px(i, q + 1), py(i, q + 1)));
        return b;
    }

    static class IntLista {
        int[] v = new int[1024]; int n = 0;
        void add(int[] a) {
            if (n + a.length > v.length) v = java.util.Arrays.copyOf(v, Math.max(v.length * 2, n + a.length));
            System.arraycopy(a, 0, v, n, a.length); n += a.length;
        }
    }
}
