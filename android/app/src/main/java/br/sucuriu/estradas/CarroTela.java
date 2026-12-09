package br.sucuriu.estradas;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import androidx.annotation.NonNull;
import androidx.car.app.AppManager;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.SurfaceCallback;
import androidx.car.app.SurfaceContainer;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarColor;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MessageInfo;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/* Tela do carro.
   Por baixo: mapa de estradas (BR e MS com placa do nome, asfalto, vicinais e estradas de terra tracejadas), dentro do app, sem internet.
   Por cima: os trechos nas cores do app (verde pronto, amarelo em andamento, vermelho nada feito, tracejado azul = rota para cascalho),
   os pontos marcados e a sua seta no centro (o mapa gira com o carro).
   No topo: perigo à frente, o trecho em que está ou a estrada em que está ("BR-158 · asfalto", "Estrada de terra").
   Fluidez: o desenho roda numa linha própria a ~30 quadros/s; entre um sinal do GPS e outro (1 por segundo) a posição é
   estimada pela velocidade e direção, então a seta anda lisa em vez de pular; o mapa de estradas da região é montado
   uma vez (em segundo plano) e só reaproveitado a cada quadro. */
public class CarroTela extends Screen implements SurfaceCallback, LocationListener {
    /* ---- estado compartilhado (GPS na linha principal, desenho na linha própria) ---- */
    private volatile SurfaceContainer sup;
    private volatile Rect area;
    private volatile Location loc;
    private volatile double fixX, fixY, vel; private volatile float rumoFix; private volatile long fixT;
    private volatile double mpp = 4.0; /* metros por pixel */
    private volatile boolean ativo = false;
    private String tituloAtual = "";
    private boolean gpsLigado = false;

    /* posição e direção mostradas (suavizadas) */
    private double dX, dY; private float dRumo; private boolean temD = false;

    private HandlerThread linha; private Handler h;
    private final ExecutorService fundo = Executors.newSingleThreadExecutor();
    private volatile boolean montando = false;
    private volatile Mapa mapa;   /* estradas e trechos já montados em volta do carro */
    private long ultTitulo = 0;

    private final Paint pFundoRod = new Paint(Paint.ANTI_ALIAS_FLAG), pBR = new Paint(Paint.ANTI_ALIAS_FLAG), pMS = new Paint(Paint.ANTI_ALIAS_FLAG),
        pAsf = new Paint(Paint.ANTI_ALIAS_FLAG), pVic = new Paint(Paint.ANTI_ALIAS_FLAG), pTer = new Paint(Paint.ANTI_ALIAS_FLAG),
        pLinha = new Paint(Paint.ANTI_ALIAS_FLAG), pChuva = new Paint(Paint.ANTI_ALIAS_FLAG), pPonto = new Paint(Paint.ANTI_ALIAS_FLAG),
        pTexto = new Paint(Paint.ANTI_ALIAS_FLAG), pSeta = new Paint(Paint.ANTI_ALIAS_FLAG), pBorda = new Paint(Paint.ANTI_ALIAS_FLAG),
        pPlaca = new Paint(Paint.ANTI_ALIAS_FLAG), pPlacaTxt = new Paint(Paint.ANTI_ALIAS_FLAG), pCam = new Paint(Paint.FILTER_BITMAP_FLAG);

    CarroTela(@NonNull CarContext c) {
        super(c);
        for (Paint p : new Paint[]{pFundoRod, pBR, pMS, pAsf, pVic, pTer, pLinha, pChuva}) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        }
        pFundoRod.setColor(0xFF15130F);
        pBR.setColor(0xFFF4EFE6); pMS.setColor(0xFFE0D3B8); pAsf.setColor(0xFFC9C1B3);
        pVic.setColor(0xFF9A8F7D); pTer.setColor(0xFF857A67);
        pChuva.setColor(0xFF3D66AD); pChuva.setStrokeCap(Paint.Cap.BUTT);
        pPonto.setStyle(Paint.Style.FILL); pPonto.setColor(0xFFD32F2F);
        pTexto.setColor(0xFFFFFFFF); pTexto.setTextAlign(Paint.Align.CENTER); pTexto.setFakeBoldText(true);
        pSeta.setStyle(Paint.Style.FILL); pSeta.setColor(0xFF1A73E8);
        pBorda.setStyle(Paint.Style.STROKE); pBorda.setColor(0xFFFFFFFF);
        pPlaca.setStyle(Paint.Style.FILL);
        pPlacaTxt.setTextAlign(Paint.Align.CENTER); pPlacaTxt.setFakeBoldText(true);
        c.getCarService(AppManager.class).setSurfaceCallback(this);
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onStart(@NonNull LifecycleOwner o) { ligarGps(); comecar(); }
            @Override public void onStop(@NonNull LifecycleOwner o) { desligarGps(); parar(); }
            @Override public void onDestroy(@NonNull LifecycleOwner o) { fundo.shutdownNow(); if (linha != null) linha.quitSafely(); }
        });
        fundo.execute(() -> { CarroMalha.carregar(getCarContext()); mapa = null; });
    }

    /* ---------- tela (modelo do Android Auto) ---------- */
    @NonNull @Override public Template onGetTemplate() {
        ActionStrip barra = new ActionStrip.Builder()
            .addAction(acao("Buraco", () -> marcar("Buraco")))
            .addAction(acao("Erosão", () -> marcar("Erosão")))
            .addAction(acao("Ponto", () -> marcar("Ponto")))
            .addAction(acao("✔ Pronto", this::finalizar))
            .build();
        ActionStrip zoom = new ActionStrip.Builder()
            .addAction(icone(R.drawable.ic_mais, () -> mpp = Math.max(0.05, mpp / 1.6)))
            .addAction(icone(R.drawable.ic_menos, () -> mpp = Math.min(5000, mpp * 1.6)))
            .build();
        NavigationTemplate.Builder b = new NavigationTemplate.Builder().setActionStrip(barra).setMapActionStrip(zoom)
            .setBackgroundColor(CarColor.createCustom(0xFF1F2420, 0xFF1F2420));
        tituloAtual = titulo();
        b.setNavigationInfo(new MessageInfo.Builder(tituloAtual).build());
        return b.build();
    }
    private Action acao(String t, Runnable r) { return new Action.Builder().setTitle(t).setOnClickListener(r::run).build(); }
    private Action icone(int res, Runnable r) {
        return new Action.Builder().setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), res)).build()).setOnClickListener(r::run).build();
    }

    private void marcar(String tipo) {
        Location l = loc;
        if (l == null) { CarToast.makeText(getCarContext(), "Esperando o sinal do GPS…", CarToast.LENGTH_SHORT).show(); return; }
        CarroDados.marcar(getCarContext(), l.getLatitude(), l.getLongitude(), tipo);
        CarToast.makeText(getCarContext(), tipo + " marcado. Abra o MalhaMaps no celular para pôr foto.", CarToast.LENGTH_LONG).show();
    }

    /* ✔ Pronto: o trecho em que o carro está fica finalizado (verde), como no Painel de Campo.
       Só para quem tem a liberação; pede um segundo toque para confirmar. O celular leva para o painel. */
    private String confMapa = null; private int confN = -1; private long confT = 0;
    private void finalizar() {
        Location l = loc;
        if (l == null) { CarToast.makeText(getCarContext(), "Esperando o sinal do GPS…", CarToast.LENGTH_SHORT).show(); return; }
        CarroDados.carregar(getCarContext());
        if (!CarroDados.podeFinalizar) { CarToast.makeText(getCarContext(), "Você não tem liberação para marcar trecho pronto.", CarToast.LENGTH_LONG).show(); return; }
        CarroDados.Linha at = null; double best = 60;
        for (CarroDados.Linha li : CarroDados.linhas) {
            if (li.mapa == null || li.mapa.isEmpty() || li.n <= 0) continue;
            double d = distLinha(li, l.getLatitude(), l.getLongitude());
            if (d < best) { best = d; at = li; }
        }
        if (at == null) { CarToast.makeText(getCarContext(), "Nenhum trecho aqui. Pare em cima do trecho.", CarToast.LENGTH_LONG).show(); return; }
        if (at.cor == CarroDados.COR_PRONTO) { CarToast.makeText(getCarContext(), "T" + at.n + " já está pronto.", CarToast.LENGTH_SHORT).show(); return; }
        long agora = SystemClock.elapsedRealtime();
        if (!(at.mapa.equals(confMapa) && at.n == confN && agora - confT < 6000)) {
            confMapa = at.mapa; confN = at.n; confT = agora;
            CarToast.makeText(getCarContext(), "T" + at.n + " · " + at.nome + ": toque de novo em ✔ Pronto para confirmar", CarToast.LENGTH_LONG).show();
            return;
        }
        confMapa = null; confN = -1;
        CarroDados.finalizar(getCarContext(), at.mapa, at.n);
        mapa = null;
        CarToast.makeText(getCarContext(), "T" + at.n + " pronto. Abra o MalhaMaps no celular para levar ao painel.", CarToast.LENGTH_LONG).show();
    }

    /* aviso no topo: perigo à frente (até 400 m, na direção em que anda), o trecho em que está, ou a estrada em que está */
    private String titulo() {
        if (!temPermissao()) return "Abra o MalhaMaps no celular e libere a localização";
        Location l = loc;
        if (l == null) return "MalhaMaps · procurando o GPS…";
        CarroDados.carregar(getCarContext());
        float rumo = rumoFix;
        float[] r = new float[2]; String perigo = null; float dp = 401;
        for (CarroDados.Ponto p : CarroDados.pontos) {
            Location.distanceBetween(l.getLatitude(), l.getLongitude(), p.lat, p.lon, r);
            float dif = Math.abs(((r[1] - rumo) % 360 + 540) % 360 - 180);
            if (r[0] < dp && r[0] > 15 && dif < 60) { dp = r[0]; perigo = p.tipo; }
        }
        if (perigo != null) return "⚠ " + perigo + " a " + (Math.round(dp / 10) * 10) + " m";
        CarroDados.Linha at = null; double best = 60;
        for (CarroDados.Linha li : CarroDados.linhas) {
            double d = distLinha(li, l.getLatitude(), l.getLongitude());
            if (d < best) { best = d; at = li; }
        }
        if (at != null) return "No T" + at.n + (at.nome.isEmpty() ? "" : " · " + at.nome);
        String e = CarroMalha.estradaAqui(CarroMalha.mx(l.getLongitude()), CarroMalha.my(l.getLatitude()));
        return e != null ? e : "MalhaMaps";
    }
    private static double distLinha(CarroDados.Linha l, double lat, double lon) {
        double kx = Math.cos(Math.toRadians(lat)) * 111320.0, ky = 110540.0, b = 1e12;
        for (int i = 2; i + 1 < l.p.length; i += 2) {
            double ax = (l.p[i - 1] - lon) * kx, ay = (l.p[i - 2] - lat) * ky, bx = (l.p[i + 1] - lon) * kx, by = (l.p[i] - lat) * ky;
            double dx = bx - ax, dy = by - ay, L = dx * dx + dy * dy, u = L > 0 ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / L)) : 0;
            b = Math.min(b, Math.hypot(ax + u * dx, ay + u * dy));
        }
        return b;
    }
    /* o título é calculado fora da linha principal; só troca o topo da tela quando o texto muda */
    private void atualizarTitulo() {
        long agora = SystemClock.elapsedRealtime();
        if (agora - ultTitulo < 1500) return;
        ultTitulo = agora;
        fundo.execute(() -> {
            String t = titulo();
            if (!t.equals(tituloAtual)) new Handler(Looper.getMainLooper()).post(this::invalidate);
        });
    }

    /* ---------- GPS ---------- */
    private boolean temPermissao() {
        return ContextCompat.checkSelfPermission(getCarContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private void ligarGps() {
        if (gpsLigado || !temPermissao()) return;
        try {
            LocationManager lm = (LocationManager) getCarContext().getSystemService(Context.LOCATION_SERVICE);
            Location u = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (u != null) onLocationChanged(u);
            /* o mais rápido que o GPS der (sem filtro de tempo nem distância) */
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, this, Looper.getMainLooper());
            gpsLigado = true;
        } catch (SecurityException e) { /* sem permissão */ }
    }
    private void desligarGps() {
        try { ((LocationManager) getCarContext().getSystemService(Context.LOCATION_SERVICE)).removeUpdates(this); } catch (Exception e) { }
        gpsLigado = false;
    }
    @Override public void onLocationChanged(@NonNull Location l) {
        loc = l;
        vel = l.hasSpeed() ? l.getSpeed() : 0;
        if (l.hasBearing() && l.hasSpeed() && l.getSpeed() > 1.5f) rumoFix = l.getBearing();
        fixX = CarroMalha.mx(l.getLongitude()); fixY = CarroMalha.my(l.getLatitude());
        fixT = SystemClock.elapsedRealtime();
        atualizarTitulo();
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(@NonNull String p) { }
    @Override public void onProviderDisabled(@NonNull String p) { }

    /* ---------- superfície do carro ---------- */
    @Override public void onSurfaceAvailable(@NonNull SurfaceContainer s) { sup = s; }
    @Override public void onVisibleAreaChanged(@NonNull Rect r) { area = r; }
    @Override public void onStableAreaChanged(@NonNull Rect r) { if (area == null) area = r; }
    @Override public void onSurfaceDestroyed(@NonNull SurfaceContainer s) { sup = null; }
    public void onScale(float fx, float fy, float k) { if (k > 0) mpp = Math.max(0.05, Math.min(5000, mpp / k)); }

    /* ---------- laço de desenho (~30 quadros/s; parado, 4/s) ---------- */
    private void comecar() {
        if (ativo) return;
        ativo = true;
        if (linha == null) { linha = new HandlerThread("carro-desenho"); linha.start(); h = new Handler(linha.getLooper()); }
        h.post(quadro);
    }
    private void parar() { ativo = false; if (h != null) h.removeCallbacks(quadro); }
    private final Runnable quadro = new Runnable() {
        @Override public void run() {
            if (!ativo) return;
            long t0 = SystemClock.elapsedRealtime();
            try { desenhar(); } catch (Exception e) { /* um quadro ruim não derruba a tela */ }
            boolean andando = vel > 0.8;
            long espera = (andando ? 33 : 250) - (SystemClock.elapsedRealtime() - t0);
            h.postDelayed(this, Math.max(5, espera));
        }
    };

    /* posição estimada agora: último GPS + velocidade × tempo desde ele (até 2 s), e suavização para não pular */
    private void atualizarPosicao() {
        double alvoX = fixX, alvoY = fixY;
        double dt = Math.min(2.0, (SystemClock.elapsedRealtime() - fixT) / 1000.0);
        if (vel > 1.5) {
            double a = Math.toRadians(rumoFix);
            alvoX += Math.sin(a) * vel * dt; alvoY += Math.cos(a) * vel * dt;
        }
        if (!temD || Math.hypot(alvoX - dX, alvoY - dY) > 300) { dX = alvoX; dY = alvoY; dRumo = rumoFix; temD = true; return; }
        dX += (alvoX - dX) * 0.35; dY += (alvoY - dY) * 0.35;
        float dif = ((rumoFix - dRumo) % 360 + 540) % 360 - 180;
        dRumo = (dRumo + dif * 0.2f + 360) % 360;
    }

    private Canvas travar(Surface s) {
        try {
            if (Build.VERSION.SDK_INT >= 23) return s.lockHardwareCanvas();  /* placa de vídeo: bem mais rápido */
        } catch (Exception e) { }
        try { return s.lockCanvas(null); } catch (Exception e) { return null; }
    }

    private void desenhar() {
        SurfaceContainer s = sup;
        if (s == null || s.getSurface() == null || !s.getSurface().isValid()) return;
        Surface sf = s.getSurface();
        Canvas cv = travar(sf);
        if (cv == null) return;
        try {
            float dens = Math.max(1f, s.getDpi() / 160f);
            cv.drawColor(0xFF2A2620);
            Rect ar = area; Rect a = ar != null ? ar : new Rect(0, 0, s.getWidth(), s.getHeight());
            float cx = s.getWidth() / 2f, cy = s.getHeight() * 0.62f; /* seta no meio do mapa */
            pTexto.setTextSize(18 * dens);
            if (loc == null) { cv.drawText(temPermissao() ? "Procurando o GPS…" : "Abra o MalhaMaps no celular", cx, a.exactCenterY(), pTexto); return; }
            atualizarPosicao();
            final double m = mpp;
            /* raio que cabe na tela a partir da seta */
            double raioPx = Math.max(Math.hypot(Math.max(cx, s.getWidth() - cx), Math.max(cy, s.getHeight() - cy)), 100);
            Mapa mp = mapa;
            if (mp == null || Math.hypot(dX - mp.cx, dY - mp.cy) > raioPx * m * 0.7 || m > mp.mpp * 1.5 || m < mp.mpp / 1.5 || mp.versao != CarroDados.lidoEm || mp.rev != CarroDados.rev) montar(dX, dY, raioPx, m);
            if (mp != null && Math.hypot(dX - mp.cx, dY - mp.cy) < mp.raio) {
                cv.save();
                cv.translate(cx, cy);
                cv.rotate(-dRumo);
                cv.scale((float) (1 / m), (float) (-1 / m));
                cv.translate((float) (mp.cx - dX), (float) (mp.cy - dY));
                float w = (float) m * dens; /* 1 px da tela em metros */
                pTer.setStrokeWidth(2f * w); pTer.setPathEffect(new DashPathEffect(new float[]{7 * w, 5 * w}, 0));
                pVic.setStrokeWidth(2.6f * w); pAsf.setStrokeWidth(4f * w);
                pFundoRod.setStrokeWidth(8.5f * w); pBR.setStrokeWidth(6f * w); pMS.setStrokeWidth(4.6f * w);
                cv.drawPath(mp.terra, pTer);
                cv.drawPath(mp.vicinal, pVic);
                cv.drawPath(mp.asfalto, pAsf);
                cv.drawPath(mp.rodTodas, pFundoRod);
                pMS.setPathEffect(null); pBR.setPathEffect(null);
                cv.drawPath(mp.ms, pMS); cv.drawPath(mp.br, pBR);
                DashPathEffect tr = new DashPathEffect(new float[]{10 * w, 7 * w}, 0);
                pMS.setPathEffect(tr); pBR.setPathEffect(tr);
                cv.drawPath(mp.msTerra, pMS); cv.drawPath(mp.brTerra, pBR);
                /* mapa detalhado de estradas (PDF oficial), como no celular */
                for (int i = 0; i < mp.camBmp.size(); i++) {
                    cv.save(); cv.concat(mp.camMat.get(i)); cv.drawBitmap(mp.camBmp.get(i), 0, 0, pCam); cv.restore();
                }
                /* trechos */
                pLinha.setStrokeWidth((mp.camBmp.isEmpty() ? 7 : 4.5f) * w);
                pChuva.setStrokeWidth(3 * w); pChuva.setPathEffect(new DashPathEffect(new float[]{9 * w, 6 * w}, 0));
                for (int i = 0; i < mp.trechos.size(); i++) {
                    pLinha.setColor(mp.cores.get(i));
                    cv.drawPath(mp.trechos.get(i), pLinha);
                    if (mp.cascalho.get(i)) cv.drawPath(mp.trechos.get(i), pChuva);
                }
                cv.restore();
                placas(cv, mp, cx, cy, m, dens, s.getWidth(), s.getHeight());
                numeros(cv, mp, cx, cy, m, dens, s.getWidth(), s.getHeight());
            }
            /* pontos marcados */
            double sn = Math.sin(Math.toRadians(dRumo)), cs = Math.cos(Math.toRadians(dRumo));
            pTexto.setTextSize(15 * dens);
            for (CarroDados.Ponto p : CarroDados.pontos) {
                double ex = CarroMalha.mx(p.lon) - dX, ny = CarroMalha.my(p.lat) - dY;
                float x = (float) (cx + (ex * cs - ny * sn) / m), y = (float) (cy - (ex * sn + ny * cs) / m);
                if (x < -30 || x > s.getWidth() + 30 || y < -30 || y > s.getHeight() + 30) continue;
                cv.drawCircle(x, y, 11 * dens, pPonto);
                cv.drawText("!", x, y + 5 * dens, pTexto);
            }
            /* você: seta azul no centro, sempre apontando para cima (o mapa gira com o carro) */
            Path seta = new Path();
            seta.moveTo(cx, cy - 18 * dens); seta.lineTo(cx + 13 * dens, cy + 14 * dens); seta.lineTo(cx, cy + 7 * dens); seta.lineTo(cx - 13 * dens, cy + 14 * dens); seta.close();
            pBorda.setStrokeWidth(3 * dens);
            cv.drawPath(seta, pBorda); cv.drawPath(seta, pSeta);
            /* escala */
            int esc = escala(120 * dens * m); float w = (float) (esc / m);
            float x0 = a.left + 16 * dens, y0 = a.bottom - 16 * dens;
            cv.drawLine(x0, y0, x0 + w, y0, pBorda);
            pTexto.setTextSize(14 * dens); pTexto.setTextAlign(Paint.Align.LEFT);
            cv.drawText(esc >= 1000 ? (esc / 1000) + " km" : esc + " m", x0, y0 - 6 * dens, pTexto);
            pTexto.setTextAlign(Paint.Align.CENTER);
            if (!CarroMalha.pronta) { pTexto.setTextSize(13 * dens); cv.drawText("Abrindo o mapa de estradas…", cx, a.bottom - 18 * dens, pTexto); }
        } finally {
            try { sf.unlockCanvasAndPost(cv); } catch (Exception e) { }
        }
    }

    /* placas com o nome da rodovia (BR-158, MS-112) ao longo da estrada, sempre em pé e sem encavalar */
    /* número de cada trecho numa bolinha da cor do trecho (como no app do celular) */
    private void numeros(Canvas cv, Mapa mp, float cx, float cy, double m, float dens, int W, int H) {
        double sn = Math.sin(Math.toRadians(dRumo)), cs = Math.cos(Math.toRadians(dRumo));
        pPlacaTxt.setTextSize(13 * dens);
        float[] px = new float[40], py = new float[40]; int n = 0;
        float r = 12 * dens;
        for (Placa p : mp.numeros) {
            if (n >= px.length) break;
            double ex = p.x - dX, ny = p.y - dY;
            float x = (float) (cx + (ex * cs - ny * sn) / m), y = (float) (cy - (ex * sn + ny * cs) / m);
            if (x < r || x > W - r || y < r || y > H - r) continue;
            boolean perto = false;
            for (int k = 0; k < n; k++) if (Math.hypot(px[k] - x, py[k] - y) < 2.2f * r) { perto = true; break; }
            if (perto) continue;
            px[n] = x; py[n] = y; n++;
            pPlaca.setColor(p.cor); cv.drawCircle(x, y, r, pPlaca);
            pBorda.setStrokeWidth(2 * dens); cv.drawCircle(x, y, r, pBorda);
            pPlacaTxt.setColor(0xFFFFFFFF); cv.drawText(p.nome, x, y + 4.5f * dens, pPlacaTxt);
        }
    }

    private void placas(Canvas cv, Mapa mp, float cx, float cy, double m, float dens, int W, int H) {
        double sn = Math.sin(Math.toRadians(dRumo)), cs = Math.cos(Math.toRadians(dRumo));
        pPlacaTxt.setTextSize(13 * dens);
        float[] px = new float[12], py = new float[12]; int n = 0;
        float minD = 110 * dens;
        RectF r = new RectF();
        for (Placa p : mp.placas) {
            if (n >= px.length) break;
            double ex = p.x - dX, ny = p.y - dY;
            float x = (float) (cx + (ex * cs - ny * sn) / m), y = (float) (cy - (ex * sn + ny * cs) / m);
            if (x < 40 * dens || x > W - 40 * dens || y < 20 * dens || y > H - 20 * dens) continue;
            if (Math.hypot(x - cx, y - cy) < 40 * dens) continue; /* não tapa a seta */
            boolean perto = false;
            for (int k = 0; k < n; k++) if (Math.hypot(px[k] - x, py[k] - y) < minD) { perto = true; break; }
            if (perto) continue;
            px[n] = x; py[n] = y; n++;
            float tw = pPlacaTxt.measureText(p.nome) / 2 + 6 * dens, th = 10 * dens;
            r.set(x - tw, y - th, x + tw, y + th);
            pPlaca.setColor(p.federal ? 0xFF1E5AA8 : 0xFFF2C230);
            cv.drawRoundRect(r, 4 * dens, 4 * dens, pPlaca);
            pPlacaTxt.setColor(p.federal ? 0xFFFFFFFF : 0xFF1A1A1A);
            cv.drawText(p.nome, x, y + 4.5f * dens, pPlacaTxt);
        }
    }

    /* ---------- montagem do mapa em volta do carro (em segundo plano) ---------- */
    static class Placa { double x, y; String nome; boolean federal; int cor; }
    static class Mapa {
        double cx, cy, raio, mpp; long versao; int rev;
        List<android.graphics.Bitmap> camBmp = new ArrayList<>(); List<android.graphics.Matrix> camMat = new ArrayList<>();
        Path terra = new Path(), vicinal = new Path(), asfalto = new Path(), rodTodas = new Path(),
            br = new Path(), ms = new Path(), brTerra = new Path(), msTerra = new Path();
        List<Path> trechos = new ArrayList<>(); List<Integer> cores = new ArrayList<>(); List<Boolean> cascalho = new ArrayList<>();
        List<Placa> placas = new ArrayList<>(), numeros = new ArrayList<>();
    }

    private void montar(double x, double y, double raioPx, double m) {
        if (montando) return;
        montando = true;
        try {
            fundo.execute(() -> {
                try { mapa = construir(x, y, raioPx * m * 2.2, m); } catch (Throwable t) { /* tenta de novo no próximo quadro */ }
                finally { montando = false; }
            });
        } catch (Exception e) { montando = false; }
    }

    private Mapa construir(double x, double y, double raio, double m) {
        Mapa mp = new Mapa(); mp.cx = x; mp.cy = y; mp.raio = raio; mp.mpp = m;
        double x0 = x - raio, x1 = x + raio, y0 = y - raio, y1 = y + raio;
        if (CarroMalha.pronta && m <= 60) {
            /* de longe, só o que importa: menos risco na tela e mais rápido */
            boolean comTerra = m <= 9, comVicinal = m <= 22;
            CarroMalha.IntLista l = new CarroMalha.IntLista();
            CarroMalha.perto(x0, y0, x1, y1, l);
            java.util.BitSet visto = new java.util.BitSet(CarroMalha.EA.length);
            for (int j = 0; j < l.n; j++) {
                int i = l.v[j];
                if (visto.get(i)) continue; visto.set(i);
                int c = CarroMalha.EC[i];
                Path p;
                if (CarroMalha.asfalto(c)) p = mp.asfalto;
                else if (CarroMalha.terra(c)) { if (!comTerra) continue; p = mp.terra; }
                else { if (!comVicinal) continue; p = mp.vicinal; }
                int np = CarroMalha.pontos(i);
                p.moveTo((float) (CarroMalha.px(i, 0) - x), (float) (CarroMalha.py(i, 0) - y));
                for (int q = 1; q < np; q++) p.lineTo((float) (CarroMalha.px(i, q) - x), (float) (CarroMalha.py(i, q) - y));
            }
        }
        if (CarroMalha.pronta) {
            double passo = 320 * m; /* uma placa a cada ~320 px de estrada */
            for (CarroMalha.Rod r : CarroMalha.rods) {
                if (r.x1 < x0 || r.x0 > x1 || r.y1 < y0 || r.y0 > y1) continue;
                boolean fed = r.tipo == 'F';
                Path p = fed ? (r.semAsfalto ? mp.brTerra : mp.br) : (r.semAsfalto ? mp.msTerra : mp.ms);
                p.moveTo((float) (r.x[0] - x), (float) (r.y[0] - y));
                mp.rodTodas.moveTo((float) (r.x[0] - x), (float) (r.y[0] - y));
                double faltam = passo / 2;
                for (int k = 1; k < r.x.length; k++) {
                    p.lineTo((float) (r.x[k] - x), (float) (r.y[k] - y));
                    mp.rodTodas.lineTo((float) (r.x[k] - x), (float) (r.y[k] - y));
                    double L = Math.hypot(r.x[k] - r.x[k - 1], r.y[k] - r.y[k - 1]), d = 0;
                    while (faltam <= L - d) {
                        d += faltam; faltam = passo;
                        double u = d / L;
                        Placa pl = new Placa(); pl.x = r.x[k - 1] + (r.x[k] - r.x[k - 1]) * u; pl.y = r.y[k - 1] + (r.y[k] - r.y[k - 1]) * u;
                        pl.nome = r.nome; pl.federal = fed;
                        if (Math.abs(pl.x - x) < raio && Math.abs(pl.y - y) < raio) mp.placas.add(pl);
                    }
                    faltam -= (L - d);
                }
            }
            /* federais primeiro, e as mais perto do carro primeiro */
            mp.placas.sort((a, b) -> a.federal != b.federal ? (a.federal ? -1 : 1)
                : Double.compare(Math.hypot(a.x - x, a.y - y), Math.hypot(b.x - x, b.y - y)));
        }
        CarroDados.carregar(getCarContext());
        mp.versao = CarroDados.lidoEm; mp.rev = CarroDados.rev;
        /* mapas oficiais que aparecem na tela (só de perto, onde dá para ler) */
        if (m <= 12) for (CarroDados.Cam c : CarroDados.cams) {
            if (c.x1 < x0 || c.x0 > x1 || c.y1 < y0 || c.y0 > y1) continue;
            android.graphics.Bitmap b = bitmap(c);
            if (b == null) continue;
            double k = (double) c.w / b.getWidth(), KX = CarroMalha.KX, KY = CarroMalha.KY;
            android.graphics.Matrix mt = new android.graphics.Matrix();
            mt.setValues(new float[]{
                (float) (KX * c.B[1] * k), (float) (KX * c.B[2] * k), (float) (KX * c.B[0] - x),
                (float) (KY * c.A[1] * k), (float) (KY * c.A[2] * k), (float) (KY * c.A[0] - y),
                0, 0, 1});
            mp.camBmp.add(b); mp.camMat.add(mt);
            if (mp.camBmp.size() >= 3) break;
        }
        List<double[]> feitos = new ArrayList<>();
        for (CarroDados.Linha li : CarroDados.linhas) {
            int np = li.p.length / 2;
            double[] gx = new double[np], gy = new double[np]; boolean dentro = false;
            for (int i = 0; i < np; i++) {
                gx[i] = CarroMalha.mx(li.p[2 * i + 1]); gy[i] = CarroMalha.my(li.p[2 * i]);
                if (gx[i] > x0 && gx[i] < x1 && gy[i] > y0 && gy[i] < y1) dentro = true;
            }
            if (!dentro) continue;
            /* o mesmo trecho vem de mais de um mapa (fazenda vizinha): desenha uma vez só */
            if (repetido(gx, gy, feitos)) continue;
            double[] xy = new double[2 * np];
            for (int i = 0; i < np; i++) { xy[2 * i] = gx[i]; xy[2 * i + 1] = gy[i]; }
            feitos.add(xy);
            Path p = new Path();
            for (int i = 0; i < np; i++) { if (i == 0) p.moveTo((float) (gx[i] - x), (float) (gy[i] - y)); else p.lineTo((float) (gx[i] - x), (float) (gy[i] - y)); }
            mp.trechos.add(p); mp.cores.add(li.cor); mp.cascalho.add(li.cascalho);
            /* número do trecho no meio do comprimento */
            if (li.n > 0) {
                double tot = 0; for (int i = 1; i < np; i++) tot += Math.hypot(gx[i] - gx[i - 1], gy[i] - gy[i - 1]);
                double meta = tot / 2, acc = 0;
                for (int i = 1; i < np; i++) {
                    double L = Math.hypot(gx[i] - gx[i - 1], gy[i] - gy[i - 1]);
                    if (acc + L >= meta && L > 0) {
                        double u = (meta - acc) / L;
                        Placa pl = new Placa(); pl.x = gx[i - 1] + (gx[i] - gx[i - 1]) * u; pl.y = gy[i - 1] + (gy[i] - gy[i - 1]) * u;
                        pl.nome = String.valueOf(li.n); pl.cor = li.cor; mp.numeros.add(pl); break;
                    }
                    acc += L;
                }
            }
        }
        return mp;
    }

    /* imagens dos mapas oficiais já abertas (até 3 na memória; reduzidas para no máximo 2048 px) */
    private final java.util.LinkedHashMap<String, android.graphics.Bitmap> camCache = new java.util.LinkedHashMap<>(4, 0.75f, true);
    private android.graphics.Bitmap bitmap(CarroDados.Cam c) {
        android.graphics.Bitmap b = camCache.get(c.arq);
        if (b != null) return b;
        try {
            String f = new java.io.File(new java.io.File(getCarContext().getFilesDir(), CarroDados.PASTA_CAM), c.arq + ".jpg").getPath();
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options(); o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f, o);
            int amostra = 1; while (Math.max(o.outWidth, o.outHeight) / amostra > 2048) amostra *= 2;
            o = new android.graphics.BitmapFactory.Options(); o.inSampleSize = amostra; o.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            b = android.graphics.BitmapFactory.decodeFile(f, o);
        } catch (Throwable t) { b = null; }
        if (b == null) return null;
        camCache.put(c.arq, b);
        while (camCache.size() > 3) { String k = camCache.keySet().iterator().next(); camCache.remove(k); }
        return b;
    }

    /* trecho igual a um já desenhado: todos os pontos a menos de 20 m dele */
    private static boolean repetido(double[] gx, double[] gy, List<double[]> feitos) {
        for (double[] f : feitos) {
            boolean todos = true;
            for (int i = 0; i < gx.length && todos; i++) {
                double b = 1e18;
                for (int k = 2; k + 1 < f.length && b > 20; k += 2) b = Math.min(b, CarroMalha.distSeg(gx[i], gy[i], f[k - 2], f[k - 1], f[k], f[k + 1]));
                if (b > 20) todos = false;
            }
            if (todos) return true;
        }
        return false;
    }

    private static int escala(double alvo) {
        int[] k = {1, 2, 5}; int best = 1;
        for (int e = 1; e <= 100000000; e *= 10) for (int x : k) if (x * e <= alvo) best = x * e;
        return best;
    }
}
