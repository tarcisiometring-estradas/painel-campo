package br.sucuriu.estradas;

import android.content.Intent;
import androidx.annotation.NonNull;
import androidx.car.app.CarAppService;
import androidx.car.app.Screen;
import androidx.car.app.Session;
import androidx.car.app.validation.HostValidator;

/* MalhaMaps na central do carro (Android Auto): mapa dos trechos com a posição, aviso de perigo e botões grandes para marcar. */
public class CarroServico extends CarAppService {
    @NonNull @Override public HostValidator createHostValidator() {
        /* fase de teste interno: aceita o Android Auto do celular (Google) e o emulador de testes */
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR;
    }
    @NonNull @Override public Session onCreateSession() {
        return new Session() {
            @NonNull @Override public Screen onCreateScreen(@NonNull Intent intent) { return new CarroTela(getCarContext()); }
        };
    }
}
