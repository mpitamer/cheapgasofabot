package gasofa.bot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.api.methods.GetMe;

/**
 * Punto de entrada del JAR. Obtiene el token, conecta el cliente de Telegram con los servicios de
 * datos (precios de carburantes y puntos de recarga) y registra el consumidor de mensajes.
 *
 * @author Moisés Pita Merino
 */
public final class GasofaPpal {
    /** Nombre del archivo con el token, tanto en el directorio de trabajo como dentro del JAR. */
    private static final String ARCHIVO_TOKEN = ".telegram-token";

    private GasofaPpal() {}

    /**
     * Verifica la identidad del bot, arranca las descargas periódicas de datos e inicia el long
     * polling. El hilo principal queda en espera hasta que se pide detener el proceso (Ctrl+C o
     * señal del sistema); entonces deja de recibir mensajes, termina las respuestas en curso y
     * cierra las conexiones.
     * @param args argumentos de línea de comandos (se ignoran)
     * @throws Exception si falta el token, falla la conexión inicial o se interrumpe la espera
     */
    public static void main(String[] args) throws Exception {
        String token = leerToken();
        var cliente = new OkHttpTelegramClient(token);
        var log = System.getLogger(GasofaPpal.class.getName());
        var detener = new CountDownLatch(1);
        var cerrado = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            detener.countDown();
            try {
                cerrado.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "parada-ordenada"));
        try (var precios = ServicioDatos.carburantes(Path.of("descarga.json"));
             var cargadores = ServicioDatos.cargadores(Path.of("electrolineras.xml.gz"))) {
            String nombre = cliente.execute(new GetMe()).getUserName();
            precios.iniciar();
            cargadores.iniciar();
            // El orden de cierre importa: primero deja de recibir mensajes y después termina los pendientes.
            try (var bot = new CheapGasofaBot(cliente, precios::actual, cargadores::actual, nombre);
                 var aplicacion = new TelegramBotsLongPollingApplication()) {
                aplicacion.registerBot(token, bot);
                log.log(System.Logger.Level.INFO, "Bot iniciado");
                detener.await();
                log.log(System.Logger.Level.INFO, "Deteniendo el bot");
            }
        } finally {
            cerrado.countDown();
        }
    }

    /**
     * Busca el token en este orden y usa el primero que no esté vacío:
     * <ol>
     *   <li>la variable de entorno {@code TELEGRAM_BOT_TOKEN};</li>
     *   <li>el archivo {@value #ARCHIVO_TOKEN} del directorio desde el que se arranca;</li>
     *   <li>el recurso {@value #ARCHIVO_TOKEN} incluido en el JAR al compilar en local.</li>
     * </ol>
     * @return token sin espacios ni saltos de línea en los extremos
     * @throws IOException si el archivo existe pero no puede leerse
     * @throws IllegalStateException si ninguna fuente contiene un token
     */
    static String leerToken() throws IOException {
        String token = System.getenv("TELEGRAM_BOT_TOKEN");
        Path archivo = Path.of(ARCHIVO_TOKEN);
        if (vacio(token) && Files.isRegularFile(archivo)) {
            token = Files.readString(archivo);
        }
        if (vacio(token)) {
            try (var recurso = GasofaPpal.class.getResourceAsStream("/" + ARCHIVO_TOKEN)) {
                if (recurso != null) token = new String(recurso.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        if (vacio(token)) {
            throw new IllegalStateException("Configura " + ARCHIVO_TOKEN + " o TELEGRAM_BOT_TOKEN para iniciar el bot.");
        }
        return token.strip();
    }

    private static boolean vacio(String texto) {
        return texto == null || texto.isBlank();
    }
}
