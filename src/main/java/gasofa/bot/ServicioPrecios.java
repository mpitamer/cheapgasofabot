package gasofa.bot;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;

/**
 * Descarga periódicamente los precios del Ministerio y publica el catálogo vigente.
 *
 * <p><b>Rendimiento.</b> Las consultas nunca esperan a una descarga: leen la referencia del
 * catálogo vigente (un campo volátil) y lo recorren en memoria. La descarga y el análisis ocurren en
 * un hilo propio y el catálogo nuevo sustituye al anterior de una sola vez.
 *
 * <p><b>Frescura.</b> Se descarga cada {@value #MINUTOS_ENTRE_DESCARGAS} minutos. Si un intento
 * falla, se reintenta antes (1, 2, 4 y 8 minutos) hasta recuperar el ritmo normal.
 *
 * <p><b>Caídas del Ministerio.</b> Se conserva en memoria y en disco la última copia válida, de modo
 * que el bot sigue respondiendo (incluso tras reiniciarse) con los precios más recientes que
 * consiguió. Se rechazan las descargas que no superan la validación, las que traen menos de la
 * mitad de estaciones que la copia vigente (respuesta incompleta) y las publicadas antes que ella.
 *
 * @author Moisés Pita Merino
 */
final class ServicioPrecios implements AutoCloseable {
    private static final URI ORIGEN = URI.create("https://energia.serviciosmin.gob.es/"
            + "ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/");
    private static final System.Logger LOG = System.getLogger(ServicioPrecios.class.getName());
    /** Pausa entre el final de un intento de descarga y el comienzo del siguiente. */
    private static final long MINUTOS_ENTRE_DESCARGAS = 10;
    /** Tiempo máximo para descargar el catálogo completo; evita que una conexión colgada bloquee las actualizaciones. */
    private static final Duration LIMITE_DESCARGA = Duration.ofMinutes(3);

    /**
     * Instantánea que se entrega a cada consulta. Publica el catálogo y su aviso juntos para que la
     * respuesta sea coherente.
     * @param catalogo catálogo disponible, o null si aún no hay ninguno
     * @param aviso texto para el usuario sobre el estado de los datos; vacío si están al día
     */
    record Estado(Catalogo catalogo, String aviso) {}

    private final Path cache;
    private final URI origen;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final ScheduledExecutorService tarea = Executors.newSingleThreadScheduledExecutor(r -> {
        var hilo = new Thread(r, "descarga-precios");
        hilo.setDaemon(true);
        return hilo;
    });
    /** Intentos fallidos seguidos; solo lo usa el hilo de descarga. */
    private int fallosSeguidos;
    private volatile Estado estado = new Estado(null, "Estoy descargando los precios del Ministerio. Inténtalo en unos instantes.");

    /**
     * Usa el servicio oficial del Ministerio como origen.
     * @param cache ruta del JSON guardado; el temporal de cada descarga se crea en el mismo
     *              directorio para permitir el reemplazo atómico
     */
    ServicioPrecios(Path cache) {
        this(cache, ORIGEN);
    }

    /**
     * Permite indicar otro origen, por ejemplo un servidor local en las pruebas.
     */
    ServicioPrecios(Path cache, URI origen) {
        this.origen = origen;
        this.cache = cache.toAbsolutePath();
    }

    /**
     * Carga la caché si existe y lanza una primera descarga inmediata en segundo plano.
     */
    void iniciar() {
        cargarCopia();
        tarea.execute(this::ciclo);
    }

    /**
     * Ejecuta un intento y programa el siguiente: a los {@value #MINUTOS_ENTRE_DESCARGAS} minutos si
     * ha ido bien, o antes si ha fallado (1, 2, 4, 8 minutos…, sin superar el intervalo normal).
     */
    private void ciclo() {
        fallosSeguidos = refrescar() ? 0 : fallosSeguidos + 1;
        long minutos = fallosSeguidos == 0 ? MINUTOS_ENTRE_DESCARGAS
                : Math.min(MINUTOS_ENTRE_DESCARGAS, 1L << Math.min(fallosSeguidos - 1, 4));
        if (!tarea.isShutdown()) tarea.schedule(this::ciclo, minutos, TimeUnit.MINUTES);
    }

    /**
     * Publica la copia guardada en disco, si existe y es válida, con un aviso de que puede no estar
     * al día. Una copia dañada solo se registra: la siguiente descarga la sustituirá.
     */
    void cargarCopia() {
        if (Files.isRegularFile(cache)) {
            try {
                estado = new Estado(leer(cache), "Mostrando la última copia guardada mientras se consultan los precios.");
            } catch (IOException e) {
                LOG.log(System.Logger.Level.WARNING, "Copia local ilegible", e);
            }
        }
    }

    /**
     * Devuelve una instantánea del catálogo disponible y del estado de la última actualización.
     */
    Estado actual() {
        return estado;
    }

    /**
     * Abre el JSON en UTF-8 y cierra el lector incluso si la validación falla.
     */
    private static Catalogo leer(Path archivo) throws IOException {
        try (var lector = Files.newBufferedReader(archivo)) {
            return Catalogo.leer(lector);
        }
    }

    /**
     * Descarga en un archivo temporal, valida el contenido, publica el catálogo en memoria y
     * reemplaza la caché. Si la descarga o la validación fallan, se conservan la copia y el catálogo
     * anteriores; si solo falla el guardado, los precios nuevos se usan igualmente.
     */
    void actualizar() throws IOException, InterruptedException {
        var peticion = HttpRequest.newBuilder(origen).timeout(Duration.ofSeconds(40))
                .header("Accept", "application/json").GET().build();
        Path temporal = Files.createTempFile(cache.getParent(), "precios-", ".tmp");
        try {
            var respuesta = descargar(peticion, temporal);
            if (respuesta.statusCode() != 200) throw new IOException("HTTP " + respuesta.statusCode());
            Catalogo nuevo = leer(temporal);
            var vigente = estado.catalogo();
            if (vigente != null) {
                if (nuevo.tamano() < vigente.tamano() / 2) {
                    throw new IOException("Descarga incompleta: " + nuevo.tamano() + " estaciones frente a "
                            + vigente.tamano());
                }
                if (nuevo.publicado != null && vigente.publicado != null && nuevo.publicado.isBefore(vigente.publicado)) {
                    throw new IOException("El Ministerio ha devuelto datos anteriores a los vigentes");
                }
            }
            // Los datos ya están validados: se publican aunque luego falle el guardado en disco.
            estado = new Estado(nuevo, "");
            try {
                Files.move(temporal, cache, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                LOG.log(System.Logger.Level.WARNING, "No se pudo guardar la copia local del catálogo", e);
            }
        } finally {
            Files.deleteIfExists(temporal);
        }
    }

    /**
     * Descarga el cuerpo en {@code destino} con un límite de tiempo total. El límite de la petición
     * solo cubre la espera de las cabeceras; sin este, un servidor que deja de enviar datos a mitad
     * bloquearía para siempre el hilo de descarga y no habría más actualizaciones.
     */
    private HttpResponse<Path> descargar(HttpRequest peticion, Path destino) throws IOException, InterruptedException {
        var envio = http.sendAsync(peticion, HttpResponse.BodyHandlers.ofFile(destino));
        try {
            return envio.get(LIMITE_DESCARGA.toSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            envio.cancel(true);
            throw new IOException("La descarga ha superado " + LIMITE_DESCARGA.toMinutes() + " minutos", e);
        } catch (InterruptedException e) {
            envio.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        }
    }

    /**
     * Ejecuta un intento de actualización y aísla sus fallos para que siempre se programe el
     * siguiente. Si falla, mantiene el catálogo vigente y cambia el aviso que ven los usuarios.
     * @return true si se ha publicado un catálogo nuevo
     */
    boolean refrescar() {
        try {
            actualizar();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            var anterior = estado.catalogo();
            estado = new Estado(anterior, anterior == null
                    ? "No he podido descargar los precios del Ministerio y aún no hay una copia disponible. Vuelve a intentarlo en unos minutos."
                    : "El servicio del Ministerio no responde ahora mismo. Te muestro los últimos datos guardados.");
            LOG.log(System.Logger.Level.WARNING, "No se pudo actualizar el catálogo: {0}", e.getMessage());
        }
        return false;
    }

    /**
     * Interrumpe la tarea de actualización y cierra el cliente HTTP.
     */
    @Override
    public void close() {
        tarea.shutdownNow();
        http.close();
    }
}
