package br.sucuriu.estradas;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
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

/* Tela do carro: mapa dos trechos (cores do app: verde pronto, amarelo em andamento, vermelho nada feito,
   tracejado azul-marinho = rota para chuva/cascalho), a sua seta no centro apontando para onde vai (mapa gira com o carro),
   aviso de perigo à frente e botões grandes para marcar Buraco / Erosão / Ponto na posição do carro. */
public class CarroTela extends Screen implements SurfaceCallback, LocationListener {
    private SurfaceContainer sup;
    private Rect area;
    private Location loc;
    private float rumo = 0f;
    private double mpp = 2.5; /* metros por pixel */
    private String tituloAtual = "";
    private boolean gpsLigado = false;
    private final Paint pLinha = new Paint(Paint.ANTI_ALIAS_FLAG), pChuva = new Paint(Paint.ANTI_ALIAS_FLAG),
        pPonto = new Paint(Paint.ANTI_ALIAS_FLAG), pTexto = new Paint(Paint.ANTI_ALIAS_FLAG), pSeta = new Paint(Paint.ANTI_ALIAS_FLAG),
        pBorda = new Paint(Paint.ANTI_ALIAS_FLAG);

    CarroTela(@NonNull CarContext c) {
        super(c);
        pLinha.setStyle(Paint.Style.STROKE); pLinha.setStrokeCap(Paint.Cap.ROUND); pLinha.setStrokeJoin(Paint.Join.ROUND);
        pChuva.setStyle(Paint.Style.STROKE); pChuva.setColor(0xFF3D66AD); pChuva.setStrokeCap(Paint.Cap.BUTT);
        pPonto.setStyle(Paint.Style.FILL); pPonto.setColor(0xFFD32F2F);
        pTexto.setColor(0xFFFFFFFF); pTexto.setTextAlign(Paint.Align.CENTER); pTexto.setFakeBoldText(true);
        pSeta.setStyle(Paint.Style.FILL); pSeta.setColor(0xFF1A73E8);
        pBorda.setStyle(Paint.Style.STROKE); pBorda.setColor(0xFFFFFFFF);
        c.getCarService(AppManager.class).setSurfaceCallback(this);
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onStart(@NonNull LifecycleOwner o) { ligarGps(); }
            @Override public void onStop(@NonNull LifecycleOwner o) { desligarGps(); }
        });
    }

    /* ---------- tela (modelo do Android Auto) ---------- */
    @NonNull @Override public Template onGetTemplate() {
        ActionStrip barra = new ActionStrip.Builder()
            .addAction(acao("Buraco", () -> marcar("Buraco")))
            .addAction(acao("Erosão", () -> marcar("Erosão")))
            .addAction(acao("Ponto", () -> marcar("Ponto")))
            .build();
        ActionStrip mapa = new ActionStrip.Builder()
            .addAction(icone(R.drawable.ic_mais, () -> { mpp = Math.max(0.4, mpp / 1.6); desenhar(); }))
            .addAction(icone(R.drawable.ic_menos, () -> { mpp = Math.min(60, mpp * 1.6); desenhar(); }))
            .build();
        NavigationTemplate.Builder b = new NavigationTemplate.Builder().setActionStrip(barra).setMapActionStrip(mapa)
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
        if (loc == null) { CarToast.makeText(getCarContext(), "Esperando o sinal do GPS…", CarToast.LENGTH_SHORT).show(); return; }
        CarroDados.marcar(getCarContext(), loc.getLatitude(), loc.getLongitude(), tipo);
        CarToast.makeText(getCarContext(), tipo + " marcado. Abra o MalhaMaps no celular para pôr foto.", CarToast.LENGTH_LONG).show();
        desenhar();
    }

    /* aviso no topo: perigo à frente (até 400 m, na direção em que anda) ou o trecho em que está */
    private String titulo() {
        if (!temPermissao()) return "Abra o MalhaMaps no celular e libere a localização";
        if (loc == null) return "MalhaMaps · procurando o GPS…";
        CarroDados.carregar(getCarContext());
        float[] r = new float[2]; String perigo = null; float dp = 401;
        for (CarroDados.Ponto p : CarroDados.pontos) {
            Location.distanceBetween(loc.getLatitude(), loc.getLongitude(), p.lat, p.lon, r);
            float dif = Math.abs(((r[1] - rumo) % 360 + 540) % 360 - 180);
            if (r[0] < dp && r[0] > 15 && dif < 60) { dp = r[0]; perigo = p.tipo; }
        }
        if (perigo != null) return "⚠ " + perigo + " a " + (Math.round(dp / 10) * 10) + " m";
        CarroDados.Linha at = null; double best = 60;
        for (CarroDados.Linha l : CarroDados.linhas) {
            double d = distLinha(l, loc.getLatitude(), loc.getLongitude());
            if (d < best) { best = d; at = l; }
        }
        if (at != null) return "No T" + at.n + (at.nome.isEmpty() ? "" : " · " + at.nome);
        return "MalhaMaps";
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

    /* ---------- GPS ---------- */
    private boolean temPermissao() {
        return ContextCompat.checkSelfPermission(getCarContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private void ligarGps() {
        if (gpsLigado || !temPermissao()) return;
        try {
            LocationManager lm = (LocationManager) getCarContext().getSystemService(Context.LOCATION_SERVICE);
            Location u = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (u != null) loc = u;
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 1, this, Looper.getMainLooper());
            gpsLigado = true;
        } catch (SecurityException e) { /* sem permissão */ }
    }
    private void desligarGps() {
        try { ((LocationManager) getCarContext().getSystemService(Context.LOCATION_SERVICE)).removeUpdates(this); } catch (Exception e) { }
        gpsLigado = false;
    }
    @Override public void onLocationChanged(@NonNull Location l) {
        loc = l;
        if (l.hasBearing() && l.hasSpeed() && l.getSpeed() > 1.5f) rumo = l.getBearing();
        desenhar();
        String t = titulo();
        if (!t.equals(tituloAtual)) invalidate();
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(@NonNull String p) { }
    @Override public void onProviderDisabled(@NonNull String p) { }

    /* ---------- desenho do mapa ---------- */
    @Override public void onSurfaceAvailable(@NonNull SurfaceContainer s) { sup = s; desenhar(); }
    @Override public void onVisibleAreaChanged(@NonNull Rect r) { area = r; desenhar(); }
    @Override public void onStableAreaChanged(@NonNull Rect r) { if (area == null) area = r; desenhar(); }
    @Override public void onSurfaceDestroyed(@NonNull SurfaceContainer s) { sup = null; }
    public void onScale(float fx, float fy, float k) { if (k > 0) { mpp = Math.max(0.4, Math.min(60, mpp / k)); desenhar(); } }

    private void desenhar() {
        SurfaceContainer s = sup;
        if (s == null || s.getSurface() == null || !s.getSurface().isValid()) return;
        Canvas cv;
        try { cv = s.getSurface().lockCanvas(null); } catch (Exception e) { return; }
        if (cv == null) return;
        try {
            float dens = Math.max(1f, s.getDpi() / 160f);
            cv.drawColor(0xFF2A2620);
            Rect a = area != null ? area : new Rect(0, 0, s.getWidth(), s.getHeight());
            float cx = a.exactCenterX(), cy = a.top + a.height() * 0.62f;
            pTexto.setTextSize(18 * dens);
            if (loc == null) { cv.drawText(temPermissao() ? "Procurando o GPS…" : "Abra o MalhaMaps no celular", cx, a.exactCenterY(), pTexto); return; }
            CarroDados.carregar(getCarContext());
            final double lat0 = loc.getLatitude(), lon0 = loc.getLongitude();
            final double kx = Math.cos(Math.toRadians(lat0)) * 111320.0 / mpp, ky = 110540.0 / mpp;
            double raio = Math.hypot(a.width(), a.height()) * mpp; /* só o que cabe na tela */
            cv.save();
            cv.rotate(-rumo, cx, cy);
            pLinha.setStrokeWidth(7 * dens);
            pChuva.setStrokeWidth(3 * dens);
            pChuva.setPathEffect(new DashPathEffect(new float[]{9 * dens, 6 * dens}, 0));
            for (CarroDados.Linha l : CarroDados.linhas) {
                if (Math.abs(l.p[0] - lat0) * 110540 > raio * 3 && Math.abs(l.p[l.p.length - 2] - lat0) * 110540 > raio * 3) continue;
                Path path = new Path();
                for (int i = 0; i + 1 < l.p.length; i += 2) {
                    float x = (float) (cx + (l.p[i + 1] - lon0) * kx), y = (float) (cy - (l.p[i] - lat0) * ky);
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                pLinha.setColor(l.cor);
                cv.drawPath(path, pLinha);
                if (l.cascalho) cv.drawPath(path, pChuva);
            }
            for (CarroDados.Ponto p : CarroDados.pontos) {
                float x = (float) (cx + (p.lon - lon0) * kx), y = (float) (cy - (p.lat - lat0) * ky);
                cv.drawCircle(x, y, 11 * dens, pPonto);
                cv.save(); cv.rotate(rumo, x, y); pTexto.setTextSize(15 * dens); cv.drawText("!", x, y + 5 * dens, pTexto); cv.restore();
            }
            cv.restore();
            /* você: seta azul no centro, sempre apontando para cima (o mapa gira com o carro) */
            Path seta = new Path();
            seta.moveTo(cx, cy - 18 * dens); seta.lineTo(cx + 13 * dens, cy + 14 * dens); seta.lineTo(cx, cy + 7 * dens); seta.lineTo(cx - 13 * dens, cy + 14 * dens); seta.close();
            pBorda.setStrokeWidth(3 * dens);
            cv.drawPath(seta, pBorda); cv.drawPath(seta, pSeta);
            /* escala */
            int m = escala(120 * dens * mpp); float w = (float) (m / mpp);
            pBorda.setStrokeWidth(3 * dens);
            float x0 = a.left + 16 * dens, y0 = a.bottom - 16 * dens;
            cv.drawLine(x0, y0, x0 + w, y0, pBorda);
            pTexto.setTextSize(14 * dens); pTexto.setTextAlign(Paint.Align.LEFT);
            cv.drawText(m >= 1000 ? (m / 1000) + " km" : m + " m", x0, y0 - 6 * dens, pTexto);
            pTexto.setTextAlign(Paint.Align.CENTER);
        } finally {
            try { s.getSurface().unlockCanvasAndPost(cv); } catch (Exception e) { }
        }
    }
    private static int escala(double alvo) {
        int[] k = {1, 2, 5}; int best = 10;
        for (int e = 1; e <= 100000; e *= 10) for (int x : k) if (x * e <= alvo) best = x * e;
        return best;
    }
}
