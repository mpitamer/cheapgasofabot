package gasofa.bot;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

/**
 * Descarga periódicamente un conjunto de datos oficial y publica la última versión válida. Lo usan
 * los precios de carburantes ({@link #carburantes}) y los puntos de recarga ({@link #cargadores});
 * para añadir otra fuente basta con crear otra fábrica con su {@link Config}.
 *
 * <p><b>Rendimiento.</b> Las consultas nunca esperan a una descarga: leen la referencia de los datos
 * vigentes (un campo volátil) y los recorren en memoria. La descarga y el análisis ocurren en un
 * hilo propio y los datos nuevos sustituyen a los anteriores de una sola vez.
 *
 * <p><b>Compresión.</b> Las descargas piden el contenido comprimido con gzip. Si la fuente lo
 * admite (el Punto de Acceso Nacional reduce así los puntos de recarga de unos 85 MB a menos de
 * 3 MB) se guarda comprimido tal cual llega; si no, sin comprimir. {@link #abrir} distingue un caso
 * del otro por su contenido, de modo que los lectores no tienen que saberlo.
 *
 * <p><b>Frescura.</b> Se descarga con el intervalo de la configuración. Si un intento falla, se
 * reintenta antes (1, 2, 4, 8 y 16 minutos, sin superar el intervalo normal). Ningún error, ni
 * siquiera uno grave de la máquina virtual, detiene los reintentos.
 *
 * <p><b>Registro.</b> Un fallo se registra la primera vez y, si persiste, una vez por hora con el
 * número de intentos; la recuperación también se registra. Así una fuente que falla durante horas
 * no llena la consola con un aviso cada pocos minutos.
 *
 * <p><b>Caídas de la fuente.</b> Se conserva en memoria y en disco la última copia válida, de modo
 * que el bot sigue respondiendo (incluso tras reiniciarse) con los datos más recientes que
 * consiguió. A los usuarios solo se les avisa si esa copia no tiene fecha; si la tiene, el bot
 * indica su antigüedad cuando deja de ser reciente, sin alarmar por un fallo de unos minutos. Se
 * rechazan las descargas que no superan la validación, las que traen menos de la mitad
 * de elementos que la copia vigente (respuesta incompleta), las publicadas antes que ella, las que
 * no indican la fecha si ella la tenía (no se podría saber si son anteriores) y las que tienen una
 * fecha futura (harían rechazar después todas las correctas).
 *
 * @param <T> datos ya interpretados que se publican
 * @author Moisés Pita Merino
 */
final class ServicioDatos<T extends ServicioDatos.Datos> implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ServicioDatos.class.getName());
    /** Adelanto que se admite en la fecha de publicación, por si el reloj de este equipo va atrasado. */
    private static final Duration TOLERANCIA_FUTURO = Duration.ofDays(1);
    private static final URI ORIGEN_CARBURANTES = URI.create("https://energia.serviciosmin.gob.es/"
            + "ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/");
    private static final URI ORIGEN_CARGADORES = URI.create("https://nap.dgt.es/datex2/v3/miterd/"
            + "EnergyInfrastructureTablePublication/electrolineras.xml");

    /**
     * Lo que debe ofrecer un conjunto de datos para que el servicio pueda validarlo antes de
     * sustituir al vigente.
     */
    interface Datos {
        /** Número de elementos válidos; sirve para detectar descargas incompletas. */
        int tamano();

        /** Momento de publicación según la fuente; null si no se conoce. */
        Instant publicado();
    }

    /** Convierte el archivo descargado en datos validados. */
    @FunctionalInterface
    interface Lector<T> {
        /** @throws IOException si el archivo no es válido o no contiene elementos utilizables */
        T leer(Path archivo) throws IOException;
    }

    /**
     * Textos que ven los usuarios según el estado de los datos.
     * @param cargando antes de la primera descarga
     * @param copiaGuardada al arrancar con la copia de disco, mientras se descarga la nueva
     * @param sinDatos si la descarga falla y no hay ninguna copia
     * @param caido si la descarga falla y se sirve la última copia válida
     */
    record Textos(String cargando, String copiaGuardada, String sinDatos, String caido) {}

    /**
     * Configuración de una fuente de datos.
     * @param nombre nombre corto para los registros y el hilo de descarga
     * @param origen URL del conjunto de datos
     * @param formato tipo de contenido que se pide en la cabecera {@code Accept}; el servicio de
     *                precios devuelve JSON o XML según ella
     * @param cache archivo donde se guarda la última copia válida
     * @param intervalo pausa entre el final de una descarga correcta y la siguiente
     * @param limiteDescarga tiempo máximo para descargar el archivo completo
     * @param lector intérprete del archivo
     * @param textos avisos para los usuarios
     */
    record Config<T>(String nombre, URI origen, String formato, Path cache, Duration intervalo, Duration limiteDescarga,
                     Lector<T> lector, Textos textos) {}

    /**
     * Instantánea que se entrega a cada consulta. Publica los datos y su aviso juntos para que la
     * respuesta sea coherente.
     * @param datos datos disponibles, o null si aún no hay ninguno
     * @param aviso texto para el usuario sobre el estado de los datos; vacío si están al día
     */
    record Estado<T>(T datos, String aviso) {}

    private final Config<T> config;
    private final Path cache;
    private final Clock reloj;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final ScheduledExecutorService tarea;
    /** Pausa mínima entre dos registros del mismo fallo persistente. */
    private static final Duration REPETIR_REGISTRO = Duration.ofHours(1);

    /** Intentos fallidos seguidos; lo usan el hilo de descarga y las pruebas, nunca a la vez. */
    private int fallosSeguidos;
    /** Momento del primer fallo de la racha actual y del último registro. */
    private Instant primerFallo;
    private Instant ultimoRegistro;
    private volatile Estado<T> estado;

    /** Permite simular el paso del tiempo al comprobar la vigencia de los datos. */
    ServicioDatos(Config<T> config, Clock reloj) {
        this.config = config;
        this.reloj = reloj;
        this.cache = config.cache().toAbsolutePath();
        this.estado = new Estado<>(null, config.textos().cargando());
        this.tarea = Executors.newSingleThreadScheduledExecutor(r -> {
            var hilo = new Thread(r, "descarga-" + config.nombre());
            hilo.setDaemon(true);
            return hilo;
        });
    }

    /**
     * Precios de carburantes del Ministerio (JSON de unos 12 MB, renovado cada pocos minutos). Se
     * consulta cada 10 minutos.
     */
    static ServicioDatos<Catalogo> carburantes(Path cache) {
        return carburantes(cache, ORIGEN_CARBURANTES, Clock.systemUTC());
    }

    /** Igual que {@link #carburantes(Path)} con otro origen y reloj, por ejemplo un servidor local en las pruebas. */
    static ServicioDatos<Catalogo> carburantes(Path cache, URI origen, Clock reloj) {
        return new ServicioDatos<>(new Config<>("precios", origen, "application/json", cache, Duration.ofMinutes(10),
                Duration.ofMinutes(3), archivo -> {
                    try (var lector = new InputStreamReader(abrir(archivo), StandardCharsets.UTF_8)) {
                        return Catalogo.leer(lector);
                    }
                }, new Textos(
                        "Estoy descargando los precios del Ministerio. Inténtalo en unos instantes.",
                        "Mostrando la última copia guardada mientras se consultan los precios.",
                        "No he podido descargar los precios del Ministerio y aún no hay una copia disponible. Vuelve a intentarlo en unos minutos.",
                        "El servicio del Ministerio no responde ahora mismo. Te muestro los últimos datos guardados.")), reloj);
    }

    /**
     * Puntos de recarga del Punto de Acceso Nacional (XML DATEX II de unos 85 MB, menos de 3 MB
     * comprimido, publicado una vez al día). Se consulta cada 6 horas para recoger cuanto antes la
     * publicación diaria sin descargar de más. El límite de descarga es amplio por si la fuente deja
     * de comprimir.
     */
    static ServicioDatos<Cargadores> cargadores(Path cache) {
        return cargadores(cache, ORIGEN_CARGADORES, Clock.systemUTC());
    }

    /** Igual que {@link #cargadores(Path)} con otro origen y reloj, por ejemplo un servidor local en las pruebas. */
    static ServicioDatos<Cargadores> cargadores(Path cache, URI origen, Clock reloj) {
        return new ServicioDatos<>(new Config<>("cargadores", origen, "application/xml", cache, Duration.ofHours(6),
                Duration.ofMinutes(10), archivo -> {
                    try (var entrada = abrir(archivo)) {
                        return Cargadores.leer(entrada);
                    }
                }, new Textos(
                        "Estoy descargando los puntos de recarga oficiales. Inténtalo en unos instantes.",
                        "Mostrando la última copia guardada de los puntos de recarga mientras se descarga la nueva.",
                        "No he podido descargar los puntos de recarga y aún no hay una copia disponible. Vuelve a intentarlo en unos minutos.",
                        "El servicio oficial de puntos de recarga no responde ahora mismo. Te muestro los últimos datos guardados.")), reloj);
    }

    /**
     * Carga la caché si existe y lanza una primera descarga inmediata en segundo plano.
     */
    void iniciar() {
        cargarCopia();
        tarea.execute(this::ciclo);
    }

    /**
     * Ejecuta un intento y programa el siguiente: tras el intervalo normal si ha ido bien, o antes si
     * ha fallado (1, 2, 4, 8, 16 minutos…, sin superar el intervalo normal).
     */
    private void ciclo() {
        try {
            refrescar();
        } catch (Throwable e) {
            // Un error grave (por ejemplo, falta de memoria) no debe cancelar las actualizaciones.
            anotarFallo(e);
        } finally {
            programarSiguiente();
        }
    }

    /** Tras un fallo espacia los reintentos sin superar el intervalo normal de actualización. */
    private void programarSiguiente() {
        long minutosNormal = config.intervalo().toMinutes();
        long minutos = fallosSeguidos == 0 ? minutosNormal
                : Math.min(minutosNormal, 1L << Math.min(fallosSeguidos - 1, 4));
        try {
            if (!tarea.isShutdown()) tarea.schedule(this::ciclo, minutos, TimeUnit.MINUTES);
        } catch (RejectedExecutionException e) {
            // El servicio se está cerrando: no hay más descargas que programar.
        }
    }

    /**
     * Publica la copia guardada en disco, si existe y es válida, con un aviso de que puede no estar
     * al día. Una copia dañada solo se registra: la siguiente descarga la sustituirá.
     */
    void cargarCopia() {
        if (Files.isRegularFile(cache)) {
            try {
                T copia = config.lector().leer(cache);
                rechazarFechaFutura(copia);
                estado = new Estado<>(copia, copia.publicado() == null ? config.textos().copiaGuardada() : "");
            } catch (IOException | RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Copia local de {0} ilegible: {1}", config.nombre(), e.getMessage());
            }
        }
    }

    /**
     * Devuelve una instantánea de los datos disponibles y del estado de la última actualización.
     */
    Estado<T> actual() {
        return estado;
    }

    /**
     * Descarga en un archivo temporal, valida el contenido, publica los datos en memoria y
     * reemplaza la caché. Si la descarga o la validación fallan, se conservan la copia y los datos
     * anteriores; si solo falla el guardado, los datos nuevos se usan igualmente.
     */
    void actualizar() throws IOException, InterruptedException {
        var peticion = HttpRequest.newBuilder(config.origen()).timeout(Duration.ofSeconds(40))
                .header("Accept", config.formato()).header("Accept-Encoding", "gzip").GET().build();
        Path temporal = Files.createTempFile(cache.getParent(), config.nombre() + "-", ".tmp");
        try {
            var respuesta = descargar(peticion, temporal);
            if (respuesta.statusCode() != 200) throw new IOException("HTTP " + respuesta.statusCode());
            T nuevo = config.lector().leer(temporal);
            rechazarFechaFutura(nuevo);
            var vigente = estado.datos();
            if (vigente != null) {
                if (2L * nuevo.tamano() < vigente.tamano()) {
                    throw new IOException("Descarga incompleta: " + nuevo.tamano() + " elementos frente a "
                            + vigente.tamano());
                }
                if (vigente.publicado() != null) {
                    if (nuevo.publicado() == null) {
                        throw new IOException("La fuente no indica una fecha de publicación válida");
                    }
                    if (nuevo.publicado().isBefore(vigente.publicado())) {
                        throw new IOException("La fuente ha devuelto datos anteriores a los vigentes");
                    }
                }
            }
            // Los datos ya están validados: se publican aunque luego falle el guardado en disco.
            estado = new Estado<>(nuevo, "");
            try {
                Files.move(temporal, cache, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                LOG.log(System.Logger.Level.WARNING, "No se pudo guardar la copia local de {0}: {1}",
                        config.nombre(), e.getMessage());
            }
        } finally {
            try {
                Files.deleteIfExists(temporal);
            } catch (IOException e) {
                // En Windows, una descarga cancelada puede tener aún el archivo abierto. No debe ocultar
                // el motivo del fallo: se borrará en el próximo arranque.
                temporal.toFile().deleteOnExit();
            }
        }
    }

    /** Una fecha futura es un error de la fuente: aceptarla haría rechazar las publicaciones correctas. */
    private void rechazarFechaFutura(T datos) throws IOException {
        if (datos.publicado() != null && datos.publicado().isAfter(reloj.instant().plus(TOLERANCIA_FUTURO))) {
            throw new IOException("Fecha de publicación futura: " + datos.publicado());
        }
    }

    /**
     * Abre un archivo guardado por el servicio, descomprimiéndolo si está en gzip. Lo reconoce por
     * sus dos primeros bytes (0x1f 0x8b), así que sirve tanto para copias comprimidas como para las
     * que la fuente envió sin comprimir.
     * @return flujo con el contenido original; el llamador debe cerrarlo
     */
    static InputStream abrir(Path archivo) throws IOException {
        var entrada = new BufferedInputStream(Files.newInputStream(archivo), 1 << 16);
        try {
            entrada.mark(2);
            boolean gzip = entrada.read() == 0x1f && entrada.read() == 0x8b;
            entrada.reset();
            return gzip ? new GZIPInputStream(entrada, 1 << 16) : entrada;
        } catch (IOException e) {
            entrada.close();
            throw e;
        }
    }

    /**
     * Descarga el cuerpo en {@code destino} con un límite de tiempo total. El límite de la petición
     * solo cubre la espera de las cabeceras; sin este, un servidor que deja de enviar datos a mitad
     * bloquearía para siempre el hilo de descarga y no habría más actualizaciones.
     */
    private HttpResponse<Path> descargar(HttpRequest peticion, Path destino) throws IOException, InterruptedException {
        var envio = http.sendAsync(peticion, HttpResponse.BodyHandlers.ofFile(destino));
        var limite = config.limiteDescarga();
        try {
            return envio.get(limite.toSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            envio.cancel(true);
            throw new IOException("La descarga ha superado " + limite.toMinutes() + " minutos", e);
        } catch (InterruptedException e) {
            envio.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        }
    }

    /**
     * Ejecuta un intento de actualización y aísla sus fallos para que siempre se programe el
     * siguiente. Si falla, mantiene los datos vigentes y cambia el aviso que ven los usuarios.
     * @return true si se han publicado datos nuevos
     */
    boolean refrescar() {
        try {
            actualizar();
            if (fallosSeguidos > 0) {
                LOG.log(System.Logger.Level.INFO, "{0} actualizado de nuevo tras {1} intentos fallidos",
                        config.nombre(), fallosSeguidos);
            }
            fallosSeguidos = 0;
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            anotarFallo(e);
        }
        return false;
    }

    /**
     * Mantiene los datos vigentes, ajusta el aviso para los usuarios y registra el fallo sin repetirlo
     * más de una vez por hora.
     */
    private void anotarFallo(Throwable e) {
        var anterior = estado.datos();
        String aviso = anterior == null ? config.textos().sinDatos()
                : anterior.publicado() == null ? config.textos().caido() : "";
        estado = new Estado<>(anterior, aviso);
        var ahora = reloj.instant();
        if (fallosSeguidos++ == 0) {
            primerFallo = ahora;
            ultimoRegistro = ahora;
            LOG.log(System.Logger.Level.WARNING, "No se pudo actualizar {0}: {1}. Se sigue usando la última copia "
                    + "válida y se reintentará.", config.nombre(), motivo(e));
        } else if (!ahora.isBefore(ultimoRegistro.plus(REPETIR_REGISTRO))) {
            ultimoRegistro = ahora;
            LOG.log(System.Logger.Level.WARNING, "{0} sigue sin actualizarse desde hace {1} ({2} intentos): {3}",
                    config.nombre(), Formato.duracion(Duration.between(primerFallo, ahora)), fallosSeguidos, motivo(e));
        }
    }

    /** Usa el nombre de la excepción si el proveedor no indica un motivo. */
    private static String motivo(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
