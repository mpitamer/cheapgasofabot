package gasofa.bot;

import java.io.Serializable;
import gasofa.bot.Listados.Busqueda;
import gasofa.bot.Listados.Listado;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendVenue;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

/**
 * Lógica conversacional del bot: comandos, textos de búsqueda, ubicaciones y pulsaciones de
 * botones. Ofrece dos tipos de búsqueda ({@link Modo}): las gasolineras más baratas para un
 * carburante y los puntos de recarga eléctrica más cercanos (todos o solo de carga rápida). Conserva
 * en memoria el modo preferido de cada usuario y la búsqueda asociada a cada listado, para poder
 * repetirla con otro modo desde los botones sin volver a enviar la ubicación.
 *
 * <p><b>Concurrencia.</b> Cada actualización se atiende en un hilo virtual, de modo que muchos
 * usuarios reciben respuesta a la vez sin esperar a los demás (casi todo el tiempo de una respuesta
 * es la espera a la API de Telegram). Las actualizaciones de un mismo chat se encadenan y se
 * procesan en orden, para que, por ejemplo, un {@code /cargarapida} seguido de una ubicación use el
 * modo correcto. Los catálogos son inmutables y el estado compartido está sincronizado.
 *
 * <p>Formato de los datos de los botones (máximo 64 bytes según Telegram):
 * <ul>
 *   <li>{@code modo:<clave>:<comando>}: repite la búsqueda {@code clave} con otro modo
 *       ({@code /diesel}, {@code /cargarapida}…). Se acepta también el prefijo antiguo {@code fuel:}.</li>
 *   <li>{@code ubic:<id>}: envía el punto del mapa de la gasolinera {@code id}.</li>
 *   <li>{@code carg:<id>}: envía el punto del mapa del punto de recarga {@code id}.</li>
 *   <li>{@code lugar:<clave>:<índice>} y {@code pagina:<clave>:<inicio>}: eligen un lugar o cambian de página.</li>
 *   <li>{@code ver:<clave>:<página>}: navega por los resultados del listado actual.</li>
 *   <li>{@code ayuda:<tema>}: abre un apartado de la guía.</li>
 * </ul>
 *
 * @author Moisés Pita Merino
 */
final class CheapGasofaBot implements LongPollingUpdateConsumer, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(CheapGasofaBot.class.getName());
    /** Límite de búsquedas y preferencias recordadas, para acotar la memoria. */
    private static final int MAX_EN_MEMORIA = 10_000;
    /**
     * Actualizaciones atendidas a la vez como máximo. Evita lanzar miles de peticiones simultáneas a
     * Telegram en un pico de uso; las demás esperan turno unos milisegundos.
     */
    private static final int MAX_SIMULTANEAS = 64;
    /** Espera máxima que se acepta cuando Telegram pide frenar (error 429) antes de reintentar. */
    private static final int MAX_ESPERA_429_S = 30;
    /**
     * Longitud máxima de una búsqueda por texto. Sobra para cualquier municipio y evita que un texto
     * enorme, al repetirlo en la respuesta, supere los 4096 caracteres que admite Telegram.
     */
    private static final int MAX_CONSULTA = 100;

    /**
     * Identifica las preferencias de un usuario dentro de un chat, incluidos los chats de grupo.
     */
    private record Sesion(long chat, long usuario) {}

    /** Menú pendiente de elección. Conserva el orden que el usuario vio al abrirlo. */
    private record Eleccion(Sesion sesion, Modo modo, String consulta, List<Toponimos.Opcion> opciones) {}
    private final Map<String, Eleccion> elecciones = Collections.synchronizedMap(new Limitado<>(false));

    /** Estado del último mensaje enviado o editado correctamente, con página de base cero. */
    private record Vista(Sesion sesion, Busqueda busqueda, Modo modo, int pagina) {}
    private final Map<String, Vista> busquedas = Collections.synchronizedMap(new Limitado<>(false));
    /** Modo preferido por sesión; se descarta el menos usado recientemente (LRU). */
    private final Map<Sesion, Modo> preferencias = Collections.synchronizedMap(new Limitado<>(true));
    /** Última tarea pendiente de cada chat, para encadenar sus actualizaciones en orden. */
    private final ConcurrentHashMap<Long, CompletableFuture<Void>> colas = new ConcurrentHashMap<>();
    private final ExecutorService hilos = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore turnos = new Semaphore(MAX_SIMULTANEAS);

    private final TelegramClient telegram;
    private final Supplier<ServicioDatos.Estado<Catalogo>> precios;
    private final Supplier<ServicioDatos.Estado<Cargadores>> cargadores;
    private final String usuarioBot;
    private final Listados listados;
    private final Voz voz;

    /**
     * Mapa en orden de inserción (o de acceso) que descarta la entrada más antigua al superar
     * {@link #MAX_EN_MEMORIA}. Por sí solo no es seguro entre hilos: se usa sincronizado.
     */
    private static final class Limitado<K, V> extends LinkedHashMap<K, V> {
        Limitado(boolean ordenDeAcceso) {
            super(16, 0.75f, ordenDeAcceso);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> masAntigua) {
            return size() > MAX_EN_MEMORIA;
        }
    }

    /**
     * @param telegram cliente con el que se envían y editan los mensajes
     * @param precios proveedor que devuelve en cada llamada el catálogo de precios vigente y su aviso
     * @param cargadores proveedor que devuelve en cada llamada los puntos de recarga vigentes y su aviso
     * @param usuarioBot nombre de usuario del bot, para ignorar comandos dirigidos a otros bots en
     *                   los grupos (por ejemplo {@code /diesel@otro_bot})
     */
    CheapGasofaBot(TelegramClient telegram, Supplier<ServicioDatos.Estado<Catalogo>> precios,
                   Supplier<ServicioDatos.Estado<Cargadores>> cargadores, String usuarioBot) {
        this(telegram, precios, cargadores, usuarioBot, Clock.systemUTC());
    }

    /** Permite fijar el reloj en las pruebas, para comprobar los avisos de datos antiguos. */
    CheapGasofaBot(TelegramClient telegram, Supplier<ServicioDatos.Estado<Catalogo>> precios,
                   Supplier<ServicioDatos.Estado<Cargadores>> cargadores, String usuarioBot, Clock reloj) {
        this(telegram, precios, cargadores, usuarioBot, reloj,
                Voz.configurar(System.getenv("TINYASR_PORT")));
    }

    /** El bot se encarga de cerrar el cliente de voz que recibe. */
    CheapGasofaBot(TelegramClient telegram, Supplier<ServicioDatos.Estado<Catalogo>> precios,
                   Supplier<ServicioDatos.Estado<Cargadores>> cargadores, String usuarioBot, Clock reloj, Voz voz) {
        this.voz = voz;
        this.telegram = telegram;
        this.precios = precios;
        this.cargadores = cargadores;
        this.usuarioBot = usuarioBot;
        this.listados = new Listados(precios, cargadores, reloj);
    }

    // ---------------------------------------------------------------- Recepción y concurrencia

    /**
     * Recibe cada lote de actualizaciones del long polling y lo reparte sin bloquear la recepción
     * del siguiente. Las de un mismo chat se encadenan; las de chats distintos se atienden en
     * paralelo, con un máximo de {@value #MAX_SIMULTANEAS} a la vez.
     */
    @Override
    public void consume(List<Update> actualizaciones) {
        for (var update : actualizaciones) {
            long chat = chatDe(update);
            var tarea = colas.compute(chat, (clave, anterior) ->
                    (anterior == null ? CompletableFuture.completedFuture(null) : anterior.handle((r, e) -> null))
                            .thenRunAsync(() -> atenderConTurno(update), hilos));
            // Cuando la cola de un chat queda vacía se retira, para no acumular chats inactivos.
            tarea.whenComplete((r, e) -> colas.remove(chat, tarea));
        }
    }

    /** Chat al que pertenece una actualización; 0 si no tiene (se atienden todas en la misma cola). */
    private static long chatDe(Update update) {
        if (update.hasMessage()) return update.getMessage().getChatId();
        if (update.hasCallbackQuery()) {
            var callback = update.getCallbackQuery();
            if (callback.getMessage() != null) return callback.getMessage().getChatId();
            if (callback.getFrom() != null) return callback.getFrom().getId();
        }
        return 0;
    }

    /** Limita el trabajo simultáneo entre chats y devuelve el turno incluso si falla la petición. */
    private void atenderConTurno(Update update) {
        try {
            turnos.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            consume(update);
        } finally {
            turnos.release();
        }
    }

    /**
     * Espera (como mucho diez segundos) a que se vacíen las colas de todos los chats y después
     * cierra los hilos. El orden importa: las tareas encadenadas de un chat se lanzan al terminar la
     * anterior, y se perderían si los hilos se cerraran antes.
     */
    @Override
    public void close() throws InterruptedException {
        try {
            esperarColas();
            hilos.shutdown();
            hilos.awaitTermination(5, TimeUnit.SECONDS);
        } finally {
            hilos.shutdownNow();
            voz.close();
        }
    }

    /** Da hasta diez segundos al conjunto de chats, independientemente de cuántos haya. */
    private void esperarColas() throws InterruptedException {
        long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!colas.isEmpty() && System.nanoTime() < limite) {
            try {
                CompletableFuture.allOf(colas.values().toArray(CompletableFuture[]::new))
                        .get(limite - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (ExecutionException | TimeoutException e) {
                break;
            }
        }
    }

    /**
     * Atiende una actualización en el hilo que llama (las pruebas lo usan directamente). Distingue
     * las pulsaciones de botones de los mensajes y registra los fallos sin volcar su contenido
     * (podría incluir datos del usuario). Ningún error se propaga, para no afectar a otras
     * actualizaciones.
     */
    void consume(Update update) {
        try {
            if (update.hasCallbackQuery()) {
                var callback = update.getCallbackQuery();
                String datos = callback.getData() == null ? "" : callback.getData();
                if (datos.startsWith("ayuda:")) mostrarAyuda(callback);
                else if (datos.startsWith("lugar:") || datos.startsWith("pagina:")) elegirLugar(callback);
                else if (datos.startsWith("ver:") || datos.startsWith(Listados.PREFIJO_MODO)
                        || datos.startsWith(Listados.PREFIJO_MODO_ANTIGUO)) actualizarListado(callback);
                else if (datos.startsWith(Listados.PREFIJO_CARGADOR)) enviarCargador(callback);
                else enviarGasolinera(callback);
            } else if (update.hasMessage()) {
                responder(update.getMessage());
            }
        } catch (TelegramApiException e) {
            LOG.log(System.Logger.Level.WARNING, "Error de Telegram al responder ({0})", e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "Error inesperado al procesar una actualización", e);
        }
    }

    // ---------------------------------------------------------------- Mensajes

    /**
     * Interpreta comandos, texto y ubicaciones. Un comando de modo cambia la preferencia y, si lleva
     * texto detrás ({@code /gasolina95 28013}, {@code /cargarapida Zaragoza}), busca directamente.
     * Guarda el contexto del selector solo después de enviar correctamente el listado.
     */
    private void responder(Message mensaje) throws TelegramApiException {
        long chat = mensaje.getChatId();
        var sesion = new Sesion(chat, mensaje.getFrom() == null ? chat : mensaje.getFrom().getId());
        Modo modo = preferencias.getOrDefault(sesion, Combustible.DIESEL);
        String consulta = mensaje.hasText() ? mensaje.getText().strip() : "";
        if (mensaje.hasVoice()) {
            if (!mensaje.isUserMessage()) return;
            var resultado = voz.consultar(telegram, mensaje);
            if (resultado.aviso() != null) {
                enviarHtml(chat, Formato.avisoVoz(resultado.aviso()));
                return;
            }
            consulta = resultado.consulta();
        } else if (mensaje.hasText() && !consulta.startsWith("/") && consulta.length() <= MAX_CONSULTA) {
            // Admite también «diésel en Torrejón» escrito. Conserva los topónimos y códigos literales.
            String interpretada = Consulta.interpretar(consulta);
            if (interpretada.startsWith("/")) consulta = interpretada;
        }
        if (consulta.startsWith("/")) {
            var partes = consulta.split("\\s+", 2);
            var destino = partes[0].toLowerCase(Locale.ROOT).split("@", 2);
            if (destino.length == 2 && !destino[1].equalsIgnoreCase(usuarioBot)) return;
            String comando = destino[0];
            if (comando.equals("/start") || comando.equals("/help")) {
                ejecutar(SendMessage.builder().chatId(chat).parseMode("HTML").text(Ayuda.INICIO.texto)
                        .replyMarkup(Ayuda.INICIO.teclado()).build());
                return;
            }
            modo = Listados.modo(comando);
            if (modo == null) {
                // En un grupo, un comando sin @bot puede ser de otro bot: solo se responde en privado.
                if (destino.length == 2 || mensaje.isUserMessage()) {
                    enviarHtml(chat, "❓ <b>Comando desconocido</b>\nAbre /help para ver las opciones.");
                }
                return;
            }
            preferencias.put(sesion, modo);
            if (partes.length == 1) {
                enviarHtml(chat, Formato.invitacion(modo));
                return;
            }
            consulta = partes[1];
        }
        buscar(mensaje, sesion, modo, consulta);
    }

    /** Resuelve la ubicación o el texto y presenta los resultados o la elección de municipio. */
    private void buscar(Message mensaje, Sesion sesion, Modo modo, String consulta) throws TelegramApiException {
        long chat = sesion.chat();
        if (!mensaje.hasLocation() && consulta.isBlank()) return;
        if (consulta.length() > MAX_CONSULTA) {
            enviarHtml(chat, Formato.aviso("✂️", "Texto demasiado largo",
                    "Escribe solo el lugar o el código postal, o comparte tu ubicación."));
            return;
        }
        String aviso = noDisponible(modo);
        if (aviso != null) {
            enviarHtml(chat, Formato.aviso("⏳", modo instanceof Combustible
                    ? "Precios aún no disponibles" : "Cargadores aún no disponibles", aviso));
            return;
        }
        var posicion = mensaje.getLocation();
        String clave = UUID.randomUUID().toString();
        var opciones = posicion == null ? Toponimos.buscar(consulta, precios.get().datos(), cargadores.get().datos())
                : List.<Toponimos.Opcion>of();
        if (posicion == null && opciones.isEmpty() && !consulta.matches("[0-9]{5}")) {
            enviarHtml(chat, Formato.aviso("🔍", "No encuentro ese lugar",
                    "Prueba con el municipio o el código postal, o comparte tu ubicación.")
                    + "\n<blockquote>" + Formato.html(consulta) + "</blockquote>");
            return;
        }
        if (opciones.size() > 1) {
            var eleccion = new Eleccion(sesion, modo, consulta, opciones);
            var menu = Listados.lugares(consulta, opciones, clave, 0);
            ejecutar(SendMessage.builder().chatId(chat).parseMode("HTML").text(menu.texto()).replyMarkup(menu.teclado()).build());
            elecciones.put(clave, eleccion);
            return;
        }
        var coordenadas = posicion == null ? null : new Geo.Coordenadas(posicion.getLatitude(), posicion.getLongitude());
        var busqueda = new Busqueda(consulta, coordenadas, opciones.isEmpty() ? null : opciones.getFirst());
        var vista = new Vista(sesion, busqueda, modo, 0);
        var listado = listado(vista, clave);
        String cabecera = mensaje.hasVoice() ? "🎙️ <i>He entendido «" + Formato.html(consulta) + "»</i>\n" : "";
        ejecutar(SendMessage.builder().chatId(chat).parseMode("HTML").text(cabecera + listado.texto()).replyMarkup(listado.teclado()).build());
        busquedas.put(clave, vista);
    }

    /** Aviso para el usuario si los datos que necesita el modo aún no están disponibles; null si lo están. */
    private String noDisponible(Modo modo) {
        var estado = modo instanceof Combustible ? precios.get() : cargadores.get();
        return estado.datos() == null ? estado.aviso() : null;
    }

    /** Calcula la vista sin modificar el estado de la sesión hasta que Telegram la acepte. */
    private Listado listado(Vista vista, String clave) {
        return listados.crear(vista.busqueda(), vista.modo(), vista.pagina(), clave);
    }

    // ---------------------------------------------------------------- Botones

    /** Edita la guía en el mismo mensaje y permite recuperar un menú antiguo con /help. */
    private void mostrarAyuda(CallbackQuery callback) throws TelegramApiException {
        var respuesta = AnswerCallbackQuery.builder().callbackQueryId(callback.getId());
        var tema = Arrays.stream(Ayuda.values())
                .filter(a -> callback.getData().equals("ayuda:" + a.name())).findFirst();
        if (tema.isEmpty() || !(callback.getMessage() instanceof Message mensaje)) {
            ejecutar(respuesta.text("📖 Abre la guía con /help.").build());
            return;
        }
        ejecutar(respuesta.build());
        var ayuda = tema.get();
        ejecutar(EditMessageText.builder().chatId(mensaje.getChatId()).messageId(mensaje.getMessageId())
                .parseMode("HTML").text(ayuda.texto).replyMarkup(ayuda.teclado()).build());
    }

    /** Valida el chat y el autor antes de paginar los nombres o confirmar una elección. */
    private void elegirLugar(CallbackQuery callback) throws TelegramApiException {
        var partes = callback.getData().split(":", 3);
        var respuesta = AnswerCallbackQuery.builder().callbackQueryId(callback.getId());
        var eleccion = partes.length == 3 ? elecciones.get(partes[1]) : null;
        boolean navegar = partes[0].equals("pagina");
        int i = partes.length == 3 && partes[2].matches("[0-9]{1,6}") ? Integer.parseInt(partes[2]) : -1;
        if (eleccion == null || i < 0 || i >= eleccion.opciones().size() || (navegar && i % Listados.LUGARES_POR_PAGINA != 0)
                || !(callback.getMessage() instanceof Message mensaje) || mensaje.getChatId() != eleccion.sesion().chat()) {
            ejecutar(respuesta.text("⌛ Repite la búsqueda para elegir un lugar.").build());
            return;
        }
        if (callback.getFrom() == null || callback.getFrom().getId() != eleccion.sesion().usuario()) {
            ejecutar(respuesta.text("🙋 Envía tu propia búsqueda para elegir un lugar.").build());
            return;
        }
        String clave = partes[1];
        var opcion = eleccion.opciones().get(i);
        var busqueda = new Busqueda(opcion.nombre(), null, opcion);
        String aviso = noDisponible(eleccion.modo());
        if (!navegar && aviso != null) {
            ejecutar(respuesta.text("⏳ " + aviso).build());
            return;
        }
        var vista = new Vista(eleccion.sesion(), busqueda, eleccion.modo(), 0);
        var menu = navegar ? Listados.lugares(eleccion.consulta(), eleccion.opciones(), clave, i) : listado(vista, clave);
        try {
            ejecutar(EditMessageText.builder().chatId(mensaje.getChatId()).messageId(mensaje.getMessageId())
                    .parseMode("HTML").text(menu.texto()).replyMarkup(menu.teclado()).build());
        } catch (TelegramApiException e) {
            ejecutar(respuesta.text("⚠️ No he podido actualizar el mensaje. Inténtalo de nuevo.").build());
            throw e;
        }
        if (!navegar) {
            busquedas.put(clave, vista);
            elecciones.remove(clave);
        }
        ejecutar(respuesta.build());
    }

    /**
     * Comprueba que el botón pertenece al usuario y al chat originales, repite la búsqueda con el
     * nuevo modo y edita el mensaje. Solo entonces guarda la preferencia y confirma el cambio. Si la
     * edición falla (por ejemplo, por dos pulsaciones seguidas), responde igualmente al botón para
     * que Telegram no lo deje cargando.
     */
    private void actualizarListado(CallbackQuery callback) throws TelegramApiException {
        String[] partes = callback.getData().split(":", 3);
        var actual = partes.length == 3 ? busquedas.get(partes[1]) : null;
        boolean navegar = partes[0].equals("ver");
        var respuesta = AnswerCallbackQuery.builder().callbackQueryId(callback.getId());
        if (actual == null || !(callback.getMessage() instanceof Message mensaje)
                || mensaje.getChatId() != actual.sesion().chat()) {
            ejecutar(respuesta.text("⌛ Esta búsqueda ha caducado. Envía de nuevo tu ubicación o localidad.").build());
            return;
        }
        var busqueda = actual.busqueda();
        if (callback.getFrom() == null || callback.getFrom().getId() != actual.sesion().usuario()) {
            ejecutar(respuesta.text("🙋 Envía tu propia búsqueda para cambiar el listado.").build());
            return;
        }
        var modo = navegar ? actual.modo() : Listados.modo(partes[2]);
        int pagina = navegar && partes[2].matches("[0-9]{1,6}") ? Integer.parseInt(partes[2]) : -1;
        boolean volverAlInicio = pagina == 0 && actual.pagina() > 0;
        if (modo == null || navegar && (pagina < 0 || !volverAlInicio && Math.abs(actual.pagina() - pagina) != 1)) {
            ejecutar(respuesta.text("🔄 Usa los botones del listado actual.").build());
            return;
        }
        String aviso = noDisponible(modo);
        if (aviso != null) {
            ejecutar(respuesta.text("⏳ " + aviso).build());
            return;
        }
        var vista = new Vista(actual.sesion(), busqueda, modo, navegar ? pagina : 0);
        var listado = listado(vista, partes[1]);
        try {
            ejecutar(EditMessageText.builder().chatId(mensaje.getChatId()).messageId(mensaje.getMessageId())
                    .parseMode("HTML").text(listado.texto()).replyMarkup(listado.teclado()).build());
        } catch (TelegramApiException e) {
            ejecutar(respuesta.text("⚠️ No he podido actualizar el listado. Inténtalo de nuevo.").build());
            throw e;
        }
        busquedas.put(partes[1], vista);
        if (navegar) {
            ejecutar(respuesta.build());
            return;
        }
        preferencias.put(actual.sesion(), modo);
        ejecutar(respuesta.text(switch (modo) {
            case Combustible c -> "⛽ Combustible cambiado a " + c.nombre;
            case Recarga r when r == Recarga.RAPIDA -> "⚡ Solo carga rápida · 50 kW o más";
            case Recarga r -> "🔌 Todos los cargadores";
        }).build());
    }

    /**
     * Resuelve la gasolinera por su identificador en el catálogo vigente y envía su posición al chat
     * del botón; si ya no existe, avisa de que hay que repetir la búsqueda.
     */
    private void enviarGasolinera(CallbackQuery consulta) throws TelegramApiException {
        var catalogo = precios.get().datos();
        String datos = consulta.getData();
        var estacion = datos != null && datos.startsWith(Listados.PREFIJO_UBICACION) && catalogo != null
                ? catalogo.estacion(datos.substring(Listados.PREFIJO_UBICACION.length())) : null;
        if (estacion == null) {
            noLocalizado(consulta);
            return;
        }
        String direccion = String.join(" ", estacion.direccion(), estacion.cp(), estacion.localidad()).strip();
        enviarLugar(consulta, estacion.latitud(), estacion.longitud(), Formato.nombreVisible(estacion), direccion);
    }

    /** Igual que {@link #enviarGasolinera} para un punto de recarga. */
    private void enviarCargador(CallbackQuery consulta) throws TelegramApiException {
        var datos = cargadores.get().datos();
        var punto = datos == null ? null : datos.punto(consulta.getData().substring(Listados.PREFIJO_CARGADOR.length()));
        if (punto == null) {
            noLocalizado(consulta);
            return;
        }
        String direccion = String.join(" ", punto.direccion(), punto.cp(), punto.municipio()).strip();
        enviarLugar(consulta, punto.latitud(), punto.longitud(), Formato.nombreVisible(punto), direccion);
    }

    /**
     * Responde al botón y envía el punto del mapa con su nombre y dirección. Si la respuesta al botón
     * falla (por ejemplo, porque Telegram la considera caducada tras una espera), el mapa se envía
     * igualmente: es lo que el usuario ha pedido.
     */
    private void enviarLugar(CallbackQuery consulta, double lat, double lon, String titulo, String direccion)
            throws TelegramApiException {
        if (!(consulta.getMessage() instanceof Message mensaje)) {
            noLocalizado(consulta);
            return;
        }
        try {
            ejecutar(AnswerCallbackQuery.builder().callbackQueryId(consulta.getId()).build());
        } catch (TelegramApiException e) {
            LOG.log(System.Logger.Level.DEBUG, "No se pudo responder al botón del mapa ({0})", e.getClass().getSimpleName());
        }
        ejecutar(SendVenue.builder().chatId(mensaje.getChatId()).latitude(lat).longitude(lon).title(titulo)
                .address(direccion.isEmpty() ? "Dirección no disponible" : direccion).build());
    }

    /** Avisa en el propio botón cuando el mapa ya no está disponible. */
    private void noLocalizado(CallbackQuery consulta) throws TelegramApiException {
        ejecutar(AnswerCallbackQuery.builder().callbackQueryId(consulta.getId())
                .text("❌ Ubicación no disponible. Repite la búsqueda.").build());
    }

    // ---------------------------------------------------------------- Envío

    /** Mensajes sin teclado. Los datos externos se escapan al componer el HTML. */
    private void enviarHtml(long chat, String texto) throws TelegramApiException {
        ejecutar(SendMessage.builder().chatId(chat).parseMode("HTML").text(texto).build());
    }

    /**
     * Envía una petición a Telegram. Si Telegram responde que se ha superado su límite de mensajes
     * (error 429) e indica cuánto esperar, espera y reintenta hasta dos veces más. Así un pico de
     * uso retrasa algunas respuestas en vez de perderlas.
     */
    private <T extends Serializable, M extends BotApiMethod<T>> T ejecutar(M metodo) throws TelegramApiException {
        for (int intento = 1; ; intento++) {
            try {
                return telegram.execute(metodo);
            } catch (TelegramApiRequestException e) {
                Integer espera = e.getParameters() == null ? null : e.getParameters().getRetryAfter();
                if (!Integer.valueOf(429).equals(e.getErrorCode()) || espera == null
                        || espera > MAX_ESPERA_429_S || intento >= 3) {
                    throw e;
                }
                try {
                    Thread.sleep(Duration.ofSeconds(espera));
                } catch (InterruptedException interrupcion) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }
}
