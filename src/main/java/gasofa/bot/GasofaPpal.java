package gasofa.bot;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.api.methods.GetMe;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

/**
 * Punto de entrada del JAR. Obtiene el token, conecta el cliente de Telegram con los servicios de
 * datos (precios de carburantes y puntos de recarga) y registra el consumidor de mensajes.
 *
 * @author Moisés Pita Merino
 */
public final class GasofaPpal {
    /** Nombre del archivo con el token, tanto en el directorio de trabajo como dentro del JAR. */
    private static final String ARCHIVO_TOKEN = ".telegram-token";
    /** Espera máxima entre dos intentos de conectar con Telegram al arrancar. */
    private static final Duration ESPERA_MAXIMA_CONEXION = Duration.ofMinutes(5);
    private static final System.Logger LOG = System.getLogger(GasofaPpal.class.getName());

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
        try (var instancia = reservarBot(Path.of(System.getProperty("user.home"), ".cheapgasofabot"), token)) {
            if (instancia == null) {
                LOG.log(System.Logger.Level.WARNING,
                        "Este bot ya está abierto. Sigue usando la primera ventana o ciérrala antes de reiniciar.");
                return;
            }
            iniciar(token);
        }
    }

    /** El sistema libera el bloqueo al cerrar el canal, incluso si termina el proceso de golpe. */
    static FileChannel reservarBot(Path directorio, String token) throws IOException {
        // El identificador público precede a los dos puntos. Nunca escribir el secreto en disco.
        int separador = token.indexOf(':');
        String id = separador > 0 ? token.substring(0, separador) : "";
        if (!id.matches("[0-9]{1,20}")) throw new IllegalStateException("Formato de token de Telegram incorrecto.");
        Files.createDirectories(directorio);
        var canal = FileChannel.open(directorio.resolve(id + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            if (canal.tryLock() != null) return canal;
        } catch (OverlappingFileLockException e) {
            // Otra instancia dentro de la misma máquina virtual.
        } catch (IOException | RuntimeException e) {
            canal.close();
            throw e;
        }
        canal.close();
        return null;
    }

    /** Conecta los servicios y mantiene el bot activo hasta que se solicite el cierre. */
    private static void iniciar(String token) throws Exception {
        var cliente = new OkHttpTelegramClient(token);
        var detener = new CountDownLatch(1);
        var cerrado = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            detener.countDown();
            try {
                // Margen para dejar de recibir mensajes (hasta 10 s), terminar las respuestas en
                // curso (hasta 15 s) y cerrar las descargas.
                cerrado.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "parada-ordenada"));
        try (var precios = ServicioDatos.carburantes(Path.of("descarga.json"));
             var cargadores = ServicioDatos.cargadores(Path.of("electrolineras.xml.gz"))) {
            String nombre = conectar(cliente, detener, Duration.ofSeconds(5));
            if (nombre == null) return;
            precios.iniciar();
            cargadores.iniciar();
            // El orden de cierre importa: primero deja de recibir mensajes y después termina los pendientes.
            try (var bot = new CheapGasofaBot(cliente, precios::actual, cargadores::actual, nombre);
                 var aplicacion = new TelegramBotsLongPollingApplication()) {
                aplicacion.registerBot(token, bot);
                LOG.log(System.Logger.Level.INFO, "Bot iniciado");
                detener.await();
                LOG.log(System.Logger.Level.INFO, "Deteniendo el bot");
            }
        } finally {
            cerrado.countDown();
        }
    }

    /**
     * Comprueba el token con Telegram y obtiene el nombre del bot. Si no hay conexión (por ejemplo,
     * al encender el equipo con el bot en el inicio automático, antes de que haya red), reintenta con
     * esperas crecientes hasta {@link #ESPERA_MAXIMA_CONEXION} en lugar de cerrarse. Un token
     * rechazado por Telegram no se reintenta: no se arreglaría esperando.
     * @param detener se activa al pedir la parada (Ctrl+C) durante la espera
     * @param primeraEspera pausa tras el primer fallo; se duplica en cada intento
     * @return nombre de usuario del bot, o null si se pidió la parada antes de conectar
     * @throws TelegramApiException si Telegram rechaza el token
     */
    static String conectar(TelegramClient cliente, CountDownLatch detener, Duration primeraEspera)
            throws TelegramApiException, InterruptedException {
        var espera = primeraEspera;
        while (true) {
            try {
                return cliente.execute(new GetMe()).getUserName();
            } catch (TelegramApiRequestException e) {
                Integer codigo = e.getErrorCode();
                if (codigo != null && codigo >= 400 && codigo < 500 && codigo != 429) {
                    throw e; // 401 o 404: token incorrecto o revocado.
                }
                LOG.log(System.Logger.Level.WARNING, "Telegram no responde ({0}). Reintento en {1} s.", codigo, espera.toSeconds());
            } catch (TelegramApiException e) {
                LOG.log(System.Logger.Level.WARNING, "Sin conexión con Telegram ({0}). Reintento en {1} s.",
                        e.getClass().getSimpleName(), espera.toSeconds());
            }
            if (detener.await(espera.toMillis(), TimeUnit.MILLISECONDS)) return null;
            espera = espera.multipliedBy(2);
            if (espera.compareTo(ESPERA_MAXIMA_CONEXION) > 0) espera = ESPERA_MAXIMA_CONEXION;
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
        return limpiarToken(token);
    }

    /**
     * Quita espacios, saltos de línea y la marca de orden de bytes (BOM) que algunos editores, como
     * el Bloc de notas, añaden al principio de un archivo UTF-8. {@code strip()} no la quita, y con
     * ella Telegram rechazaría el token.
     */
    static String limpiarToken(String token) {
        return token.replace("\uFEFF", "").strip();
    }

    /** Trata como ausente un valor compuesto solo por espacios. */
    private static boolean vacio(String texto) {
        return texto == null || texto.isBlank();
    }
}
