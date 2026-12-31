package gasofa.bot;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.ApiResponse;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba el arranque: lectura del token y conexión inicial con Telegram, con un cliente simulado.
 *
 * @author Moisés Pita Merino
 */
class GasofaPpalTest {
    @Test void impideDosInstanciasDelMismoBot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directorio)
            throws Exception {
        try (var primera = GasofaPpal.reservarBot(directorio, "123:abc");
             var distinta = GasofaPpal.reservarBot(directorio, "456:xyz")) {
            assertNotNull(primera);
            assertNotNull(distinta);
            assertNull(GasofaPpal.reservarBot(directorio, "123:abc"));
            assertNull(GasofaPpal.reservarBot(directorio, "123:renovado"));
        }
        try (var reinicio = GasofaPpal.reservarBot(directorio, "123:abc")) {
            assertNotNull(reinicio);
        }
    }

    /** El Bloc de notas puede guardar el archivo con BOM: no debe llegar a Telegram dentro del token. */
    @Test void quitaLaMarcaBomYLosEspaciosDelToken() {
        assertEquals("123:abc", GasofaPpal.limpiarToken("﻿123:abc\r\n"));
        assertEquals("123:abc", GasofaPpal.limpiarToken("  123:abc "));
    }

    /**
     * Sin red al arrancar (equipo recién encendido), el bot reintenta en lugar de cerrarse; con un
     * token rechazado se detiene enseguida, y Ctrl+C interrumpe la espera.
     */
    @Test void reintentaLaConexionInicialSalvoSiElTokenEsIncorrecto() throws Exception {
        var intentos = new AtomicInteger();
        var sinRedDosVeces = cliente(() -> {
            if (intentos.incrementAndGet() <= 2) throw new TelegramApiException("Sin red");
            return User.builder().id(1L).firstName("Bot").isBot(true).userName("cheap_bot").build();
        });
        assertEquals("cheap_bot", GasofaPpal.conectar(sinRedDosVeces, new CountDownLatch(1), Duration.ofMillis(10)));
        assertEquals(3, intentos.get());

        var rechazado = cliente(() -> {
            intentos.incrementAndGet();
            throw error(401, "Unauthorized");
        });
        intentos.set(0);
        var e = assertThrows(TelegramApiRequestException.class,
                () -> GasofaPpal.conectar(rechazado, new CountDownLatch(1), Duration.ofMillis(10)));
        assertEquals(401, e.getErrorCode());
        assertEquals(1, intentos.get(), "un token incorrecto no se reintenta");

        var parado = new CountDownLatch(1);
        parado.countDown();
        assertNull(GasofaPpal.conectar(cliente(() -> {
            throw error(502, "Bad Gateway");
        }), parado, Duration.ofMinutes(1)), "Ctrl+C durante la espera");
    }

    private interface Respuesta {
        Object dar() throws TelegramApiException;
    }

    private static TelegramClient cliente(Respuesta respuesta) {
        return (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> respuesta.dar());
    }

    private static TelegramApiRequestException error(int codigo, String descripcion) {
        ApiResponse<Object> respuesta = new ObjectMapper().readValue(
                "{\"ok\":false,\"error_code\":" + codigo + ",\"description\":\"" + descripcion + "\"}",
                new TypeReference<ApiResponse<Object>>() {});
        return new TelegramApiRequestException(descripcion, respuesta);
    }
}
