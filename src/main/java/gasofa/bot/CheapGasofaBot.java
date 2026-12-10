package gasofa.bot;

import java.io.Serializable;
import java.math.BigDecimal;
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
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

/**
 * Lógica conversacional del bot: comandos, textos de búsqueda, ubicaciones y pulsaciones de
 * botones. Conserva en memoria la preferencia de carburante de cada usuario y la búsqueda asociada
 * a cada listado, para poder repetirla con otro carburante.
 *
 * <p><b>Concurrencia.</b> Cada actualización se atiende en un hilo virtual, de modo que muchos
 * usuarios reciben respuesta a la vez sin esperar a los demás (casi todo el tiempo de una respuesta
 * es la espera a la API de Telegram). Las actualizaciones de un mismo chat se encadenan y se
 * procesan en orden, para que, por ejemplo, un {@code /gasolina95} seguido de una ubicación use el
 * carburante correcto. El catálogo es inmutable y el estado compartido está sincronizado.
 *
 * <p>Formato de los datos de los botones:
 * <ul>
 *   <li>{@code fuel:<clave>:<comando>}: repite la búsqueda {@code clave} con otro carburante.</li>
 *   <li>{@code ubic:<id>}: envía el punto del mapa de la estación {@code id}.</li>
 * </ul>
 *
 * @author Moisés Pita Merino
 */
final class CheapGasofaBot implements LongPollingUpdateConsumer, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(CheapGasofaBot.class.getName());
    private static final Locale ESPANOL = Locale.forLanguageTag("es-ES");
    /** Límite de búsquedas y preferencias recordadas, para acotar la memoria. */
    private static final int MAX_EN_MEMORIA = 10_000;
    /**
     * Actualizaciones atendidas a la vez como máximo. Evita lanzar miles de peticiones simultáneas a
     * Telegram en un pico de uso; las demás esperan turno unos milisegundos.
     */
    private static final int MAX_SIMULTANEAS = 64;
    /** Espera máxima que se acepta cuando Telegram pide frenar (error 429) antes de reintentar. */
    private static final int MAX_ESPERA_429_S = 30;
    /** Antigüedad a partir de la cual se avisa de que los datos del Ministerio no son recientes. */
    private static final Duration DATOS_ANTIGUOS = Duration.ofHours(2);
    private static final String PREFIJO_COMBUSTIBLE = "fuel:";
    private static final String PREFIJO_UBICACION = "ubic:";
    private static final String AYUDA = """
            ⛽ CheapGasofaBot · las gasolineras más baratas cerca de ti

            📍 Envía tu ubicación desde el clip 📎 de Telegram o escribe una localidad, municipio o código postal.
            🔎 Por ubicación busco primero a 2,5 km en línea recta. Si hay menos de tres opciones, amplío a 5, 10, 20 y 50 km.
            🏆 Muestro hasta tres estaciones ordenadas por precio. Pulsa «🗺️ Obtener ubicación» para recibir su punto en el mapa.

            🔄 Pulsa otro combustible en la primera fila de botones para actualizar el listado.
            🛢️ Empiezas con gasóleo A. Usa /diesel, /gasolina95 o /gasolina98 para elegir carburante.
            ⚡ También puedes buscar directamente, por ejemplo /gasolina95 28013.""";
    /** Medallas para las tres primeras posiciones del listado. */
    private static final String[] MEDALLAS = {"🥇", "🥈", "🥉"};
    /** Comandos de carburante, en el orden en que aparecen en el selector del listado. */
    private static final Map<String, Combustible> COMANDOS = new LinkedHashMap<>();
    static {
        COMANDOS.put("/diesel", Combustible.DIESEL);
        COMANDOS.put("/gasolina95", Combustible.GASOLINA95);
        COMANDOS.put("/gasolina98", Combustible.GASOLINA98);
    }

    /**
     * Identifica las preferencias de un usuario dentro de un chat, incluidos los chats de grupo.
     */
    private record Sesion(long chat, long usuario) {}

    /**
     * Guarda el origen de una consulta para repetirla con otro combustible. Las coordenadas son nulas
     * en las búsquedas de texto.
     */
    private record Busqueda(Sesion sesion, String lugar, Double latitud, Double longitud) {}

    /** Búsquedas recientes por clave aleatoria; se descartan las más antiguas al llenarse. */
    private final Map<String, Busqueda> busquedas = Collections.synchronizedMap(new Limitado<>(false));
    /** Carburante preferido por sesión; se descarta el menos usado recientemente (LRU). */
    private final Map<Sesion, Combustible> preferencias = Collections.synchronizedMap(new Limitado<>(true));
    /** Última tarea pendiente de cada chat, para encadenar sus actualizaciones en orden. */
    private final ConcurrentHashMap<Long, CompletableFuture<Void>> colas = new ConcurrentHashMap<>();
    private final ExecutorService hilos = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore turnos = new Semaphore(MAX_SIMULTANEAS);

    private final TelegramClient telegram;
    private final Supplier<ServicioPrecios.Estado> precios;
    private final String usuarioBot;
    private final Clock reloj;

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
     * @param precios proveedor que devuelve en cada llamada el catálogo vigente y su aviso
     * @param usuarioBot nombre de usuario del bot, para ignorar comandos dirigidos a otros bots en
     *                   los grupos (por ejemplo {@code /diesel@otro_bot})
     */
    CheapGasofaBot(TelegramClient telegram, Supplier<ServicioPrecios.Estado> precios, String usuarioBot) {
        this(telegram, precios, usuarioBot, Clock.systemUTC());
    }

    /** Permite fijar el reloj en las pruebas, para comprobar el aviso de datos antiguos. */
    CheapGasofaBot(TelegramClient telegram, Supplier<ServicioPrecios.Estado> precios, String usuarioBot, Clock reloj) {
        this.telegram = telegram;
        this.precios = precios;
        this.usuarioBot = usuarioBot;
        this.reloj = reloj;
    }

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
        long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!colas.isEmpty() && System.nanoTime() < limite) {
            try {
                CompletableFuture.allOf(colas.values().toArray(CompletableFuture[]::new))
                        .get(limite - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (ExecutionException | TimeoutException e) {
                break;
            }
        }
        hilos.shutdown();
        hilos.awaitTermination(5, TimeUnit.SECONDS);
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
                if (callback.getData() != null && callback.getData().startsWith(PREFIJO_COMBUSTIBLE)) {
                    cambiarCombustible(callback);
                } else {
                    enviarUbicacion(callback);
                }
            } else if (update.hasMessage()) {
                responder(update.getMessage());
            }
        } catch (TelegramApiException e) {
            LOG.log(System.Logger.Level.WARNING, "Error de Telegram al responder ({0})", e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "Error inesperado al procesar una actualización", e);
        }
    }

    /**
     * Interpreta comandos, texto y ubicaciones. Un comando de carburante cambia la preferencia y, si
     * lleva texto detrás ({@code /gasolina95 28013}), busca directamente. Guarda el contexto del
     * selector solo después de enviar correctamente el listado.
     */
    private void responder(Message mensaje) throws TelegramApiException {
        long chat = mensaje.getChatId();
        var sesion = new Sesion(chat, mensaje.getFrom() == null ? chat : mensaje.getFrom().getId());
        var tipo = preferencias.getOrDefault(sesion, Combustible.DIESEL);
        String consulta = mensaje.hasText() ? mensaje.getText().strip() : "";
        if (consulta.startsWith("/")) {
            var partes = consulta.split("\\s+", 2);
            var destino = partes[0].toLowerCase(Locale.ROOT).split("@", 2);
            if (destino.length == 2 && !destino[1].equalsIgnoreCase(usuarioBot)) return;
            String comando = destino[0];
            if (comando.equals("/start") || comando.equals("/help")) {
                enviar(chat, AYUDA);
                return;
            }
            tipo = COMANDOS.get(comando);
            if (tipo == null) {
                // En un grupo, un comando sin @bot puede ser de otro bot: solo se responde en privado.
                if (destino.length == 2 || mensaje.isUserMessage()) {
                    enviar(chat, "❓ Comando desconocido. Usa /help para ver las opciones.");
                }
                return;
            }
            guardarPreferencia(sesion, tipo);
            if (partes.length == 1) {
                enviar(chat, "⛽ Buscaré " + tipo.nombre + ". Envía tu ubicación 📍, localidad o código postal.");
                return;
            }
            consulta = partes[1];
        }
        if (!mensaje.hasLocation() && consulta.isBlank()) return;
        var estado = precios.get();
        var catalogo = estado.catalogo();
        if (catalogo == null) {
            enviar(chat, "⏳ " + estado.aviso());
            return;
        }
        var posicion = mensaje.getLocation();
        var busqueda = new Busqueda(sesion, consulta, posicion == null ? null : posicion.getLatitude(),
                posicion == null ? null : posicion.getLongitude());
        String clave = UUID.randomUUID().toString();
        var listado = listado(estado, clave, busqueda, tipo);
        ejecutar(SendMessage.builder().chatId(chat).parseMode("HTML").text(listado.texto()).replyMarkup(listado.teclado()).build());
        busquedas.put(clave, busqueda);
    }

    /**
     * Actualiza la elección de la sesión y expulsa la preferencia menos recientemente usada al superar
     * el límite.
     */
    private void guardarPreferencia(Sesion sesion, Combustible tipo) {
        preferencias.put(sesion, tipo);
    }

    /**
     * Reúne texto y teclado de una misma búsqueda para enviarlos o editarlos juntos.
     */
    private record Listado(String texto, InlineKeyboardMarkup teclado) {}

    /**
     * Construye el mensaje HTML de resultados y su teclado: una primera fila con los otros
     * carburantes y una fila «Obtener ubicación» por estación, numerada igual que en el texto. El
     * selector de combustible sigue disponible aunque no haya resultados.
     * @param estado catálogo y aviso que se usan para esta respuesta
     * @param clave identificador de la búsqueda, incluido en los botones de carburante
     */
    private Listado listado(ServicioPrecios.Estado estado, String clave, Busqueda busqueda, Combustible tipo) {
        var catalogo = estado.catalogo();
        var resultados = busqueda.latitud() == null ? catalogo.porLugar(busqueda.lugar(), tipo)
                : catalogo.cercanas(busqueda.latitud(), busqueda.longitud(), tipo);
        var texto = new StringBuilder("⛽ <b>").append(tipo.nombre).append(" · Opciones por precio</b>");
        if (!estado.aviso().isEmpty()) texto.append("\n⚠️ <i>").append(estado.aviso()).append("</i>");
        var filas = new ArrayList<InlineKeyboardRow>();
        BigDecimal masBarato = resultados.isEmpty() ? null : resultados.getFirst().estacion().precios().get(tipo);
        for (var resultado : resultados) {
            var g = resultado.estacion();
            int numero = filas.size() + 1;
            texto.append("\n\n").append(MEDALLAS[numero - 1]).append(" <b>").append(numero).append(". ")
                    .append(ficha(resultado, tipo, masBarato));
            filas.add(new InlineKeyboardRow(InlineKeyboardButton.builder()
                    .text("🗺️ " + numero + " · Obtener ubicación").callbackData(PREFIJO_UBICACION + g.id()).build()));
        }

        if (resultados.isEmpty()) {
            texto.append("\n\n🔍 No he encontrado precios de ").append(tipo.nombre)
                    .append(busqueda.latitud() == null ? " para ese lugar." : " en 50 km.");
        }
        texto.append("\n\n📊 <i>Datos del Ministerio · ")
                .append(catalogo.fecha.isBlank() ? "fecha desconocida" : html(catalogo.fecha)).append("</i>");
        // Si el Ministerio lleva tiempo sin responder, se dice claramente qué antigüedad tienen los datos.
        if (catalogo.publicado != null) {
            var antiguedad = Duration.between(catalogo.publicado, reloj.instant());
            if (antiguedad.compareTo(DATOS_ANTIGUOS) > 0) {
                texto.append("\n⚠️ <i>Precios de hace ").append(duracion(antiguedad))
                        .append(": los más recientes disponibles.</i>");
            }
        }
        var selector = new InlineKeyboardRow();
        COMANDOS.forEach((comando, alternativa) -> {
            if (alternativa != tipo) {
                selector.add(InlineKeyboardButton.builder().text("🔄 " + alternativa.nombre)
                        .callbackData(PREFIJO_COMBUSTIBLE + clave + ":" + comando).build());
            }
        });
        filas.addFirst(selector);
        return new Listado(texto.toString(), InlineKeyboardMarkup.builder().keyboard(filas).build());
    }

    /**
     * Comprueba que el botón pertenece al usuario y al chat originales, repite la búsqueda y edita el
     * mensaje. Solo entonces guarda la preferencia y confirma el cambio. Si la edición falla (por
     * ejemplo, por dos pulsaciones seguidas), responde igualmente al botón para que Telegram no lo
     * deje cargando.
     */
    private void cambiarCombustible(CallbackQuery callback) throws TelegramApiException {
        String[] partes = callback.getData().split(":", 3);
        var busqueda = partes.length == 3 ? busquedas.get(partes[1]) : null;
        var tipo = partes.length == 3 ? COMANDOS.get(partes[2]) : null;
        var respuesta = AnswerCallbackQuery.builder().callbackQueryId(callback.getId());
        if (busqueda == null || tipo == null || !(callback.getMessage() instanceof Message mensaje)
                || mensaje.getChatId() != busqueda.sesion().chat()) {
            ejecutar(respuesta.text("⌛ Esta búsqueda ha caducado. Envía de nuevo tu ubicación o localidad.").build());
            return;
        }
        if (callback.getFrom() == null || callback.getFrom().getId() != busqueda.sesion().usuario()) {
            ejecutar(respuesta.text("🙋 Envía tu propia búsqueda para elegir combustible.").build());
            return;
        }
        var estado = precios.get();
        if (estado.catalogo() == null) {
            ejecutar(respuesta.text("⏳ Catálogo no disponible. Inténtalo más tarde.").build());
            return;
        }
        var listado = listado(estado, partes[1], busqueda, tipo);
        try {
            ejecutar(EditMessageText.builder().chatId(mensaje.getChatId()).messageId(mensaje.getMessageId())
                    .parseMode("HTML").text(listado.texto()).replyMarkup(listado.teclado()).build());
        } catch (TelegramApiException e) {
            ejecutar(respuesta.text("⚠️ No he podido actualizar el listado. Inténtalo de nuevo.").build());
            throw e;
        }
        guardarPreferencia(busqueda.sesion(), tipo);
        ejecutar(respuesta.text("✅ Combustible cambiado a " + tipo.nombre).build());
    }

    /**
     * Resuelve la estación por su identificador en el catálogo vigente. Si continúa disponible, envía
     * su posición y dirección al chat del botón; si no, avisa de que hay que repetir la búsqueda.
     */
    private void enviarUbicacion(CallbackQuery consulta) throws TelegramApiException {
        var catalogo = precios.get().catalogo();
        String datos = consulta.getData();
        var estacion = datos != null && datos.startsWith(PREFIJO_UBICACION) && catalogo != null
                ? catalogo.estacion(datos.substring(PREFIJO_UBICACION.length())) : null;
        var respuesta = AnswerCallbackQuery.builder().callbackQueryId(consulta.getId());
        if (estacion == null || !(consulta.getMessage() instanceof Message mensaje)) {
            ejecutar(respuesta.text("❌ Ubicación no disponible. Repite la búsqueda.").build());
            return;
        }
        ejecutar(respuesta.build());
        String direccion = String.join(" ", estacion.direccion(), estacion.cp(), estacion.localidad()).strip();
        ejecutar(SendVenue.builder().chatId(mensaje.getChatId())
                .latitude(estacion.latitud()).longitude(estacion.longitud()).title(nombreVisible(estacion))
                .address(direccion.isEmpty() ? "Dirección no disponible" : direccion).build());
    }

    /**
     * Compone el resumen de una estación: precio (y diferencia con la más barata), distancia solo
     * cuando la búsqueda tiene coordenadas de origen, dirección, localidad y horario. Empieza dentro
     * de la etiqueta {@code <b>} que abre el número de posición.
     * @param masBarato precio de la primera estación del listado, para mostrar cuánto más cuesta esta
     */
    private static String ficha(Catalogo.Resultado resultado, Combustible tipo, BigDecimal masBarato) {
        var g = resultado.estacion();
        var precio = g.precios().get(tipo);
        var texto = new StringBuilder(html(nombreVisible(g))).append("</b>\n💶 <b>")
                .append(decimal(precio)).append(" € por litro</b>");
        var diferencia = precio.subtract(masBarato);
        if (diferencia.signum() > 0) texto.append(" <i>(+").append(decimal(diferencia)).append(" €)</i>");
        if (Double.isFinite(resultado.distanciaKm())) {
            texto.append(String.format(ESPANOL, "\n📏 %.2f km en línea recta", resultado.distanciaKm()));
        }
        if (!g.direccion().isBlank()) texto.append("\n📍 ").append(html(g.direccion()));
        String localidad = String.join(" ", g.cp(), g.localidad()).strip();
        if (!g.provincia().isBlank()) localidad += localidad.isEmpty() ? g.provincia() : " (" + g.provincia() + ")";
        if (!localidad.isBlank()) texto.append("\n🏙️ ").append(html(localidad));
        if (!g.horario().isBlank()) texto.append("\n🕒 <i>Horario · ").append(html(g.horario())).append("</i>");
        return texto.toString();
    }

    /**
     * Proporciona un título legible tanto para el listado como para el mapa cuando falta el rótulo
     * oficial.
     */
    private static String nombreVisible(Gasolinera g) {
        return g.nombre().isBlank() ? "Nombre no disponible" : g.nombre();
    }

    /**
     * Conserva la precisión decimal de la fuente y usa coma decimal en la respuesta al usuario.
     */
    private static String decimal(BigDecimal valor) {
        return valor.toPlainString().replace('.', ',');
    }

    /**
     * Escapa los caracteres reservados del modo HTML de Telegram para que los datos del Ministerio no
     * se interpreten como etiquetas.
     */
    private static String html(String valor) {
        return valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * Envía respuestas de texto sin teclado ni formato, como la ayuda y los avisos de disponibilidad.
     */
    private void enviar(long chat, String texto) throws TelegramApiException {
        ejecutar(SendMessage.builder().chatId(chat).text(texto).build());
    }

    /** Expresa una antigüedad en horas o días, redondeando hacia abajo. */
    private static String duracion(Duration antiguedad) {
        long horas = antiguedad.toHours();
        if (horas < 48) return horas + " horas";
        return (horas / 24) + " días";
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
