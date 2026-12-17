package gasofa.bot;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
    /** Antigüedad a partir de la cual se avisa de que los precios no son recientes (se renuevan cada pocos minutos). */
    private static final Duration PRECIOS_ANTIGUOS = Duration.ofHours(2);
    /** Antigüedad a partir de la cual se avisa de que los puntos de recarga no son recientes (se publican a diario). */
    private static final Duration CARGADORES_ANTIGUOS = Duration.ofDays(3);
    /** Distancia a partir de la cual el listado de cargadores avisa de que ha ampliado la búsqueda. */
    private static final double RADIO_CERCANO_KM = 5;

    /**
     * Longitud máxima de una búsqueda por texto. Sobra para cualquier municipio y evita que un texto
     * enorme, al repetirlo en la respuesta, supere los 4096 caracteres que admite Telegram.
     */
    private static final int MAX_CONSULTA = 100;

    private static final String PREFIJO_MODO = "modo:";
    private static final String PREFIJO_MODO_ANTIGUO = "fuel:";
    private static final String PREFIJO_UBICACION = "ubic:";
    private static final String PREFIJO_CARGADOR = "carg:";
    private static final String AYUDA = """
            ⛽🔌 CheapGasofaBot · gasolineras baratas y cargadores eléctricos cerca de ti

            📍 Envía tu ubicación desde el clip 📎 de Telegram o escribe una localidad, municipio o código postal.

            ⛽ Gasolineras
            🔎 Por ubicación busco primero a 2,5 km en línea recta. Si hay menos de tres opciones, amplío a 5, 10, 20 y 50 km.
            🏆 Muestro hasta tres estaciones ordenadas por precio.
            🛢️ Empiezas con gasóleo A. Usa /diesel, /gasolina95 o /gasolina98 para elegir carburante.

            🔌 Coches eléctricos
            ⚡ /cargadores muestra los 3 puntos de recarga más cercanos y /cargarapida solo los de 50 kW o más. Amplío la búsqueda lo necesario para encontrar siempre 3.
            🔋 Verás la potencia, los conectores, el operador, el horario y cómo pagar. Los datos oficiales aún no incluyen precios.
            ●●● El margen resume cuánto puedes confiar en cargar al llegar: suman los puntos de carga (más puntos, menos riesgo de encontrarlos ocupados o averiados), el pago con tarjeta, abrir 24 h y que el operador haya actualizado el registro en los dos últimos años. En carga rápida solo cuentan los puntos de 50 kW o más.

            🔄 Los botones de cada listado cambian de carburante o de tipo de carga sin repetir la búsqueda. Pulsa «🗺️ Obtener ubicación» para ver el punto en el mapa.
            💡 También puedes buscar directamente: /gasolina95 28013 o /cargarapida Zaragoza.""";

    /** Comandos de modo, en el orden en que aparecen en los selectores de los listados. */
    private static final Map<String, Modo> COMANDOS = new LinkedHashMap<>();
    /** Comando de cada modo, para construir los botones. */
    private static final Map<Modo, String> COMANDO_DE = new HashMap<>();
    static {
        COMANDOS.put("/diesel", Combustible.DIESEL);
        COMANDOS.put("/gasolina95", Combustible.GASOLINA95);
        COMANDOS.put("/gasolina98", Combustible.GASOLINA98);
        COMANDOS.put("/cargadores", Recarga.TODAS);
        COMANDOS.put("/cargarapida", Recarga.RAPIDA);
        COMANDOS.forEach((comando, modo) -> COMANDO_DE.put(modo, comando));
    }

    /**
     * Identifica las preferencias de un usuario dentro de un chat, incluidos los chats de grupo.
     */
    private record Sesion(long chat, long usuario) {}

    /**
     * Guarda el origen de una consulta para repetirla con otro modo. Las coordenadas son nulas en
     * las búsquedas de texto.
     */
    private record Busqueda(Sesion sesion, String lugar, Double latitud, Double longitud) {}

    /**
     * Reúne texto y teclado de una misma búsqueda para enviarlos o editarlos juntos.
     */
    private record Listado(String texto, InlineKeyboardMarkup teclado) {}

    /** Búsquedas recientes por clave aleatoria; se descartan las más antiguas al llenarse. */
    private final Map<String, Busqueda> busquedas = Collections.synchronizedMap(new Limitado<>(false));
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
        this.telegram = telegram;
        this.precios = precios;
        this.cargadores = cargadores;
        this.usuarioBot = usuarioBot;
        this.reloj = reloj;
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
                String datos = callback.getData() == null ? "" : callback.getData();
                if (datos.startsWith(PREFIJO_MODO) || datos.startsWith(PREFIJO_MODO_ANTIGUO)) cambiarModo(callback);
                else if (datos.startsWith(PREFIJO_CARGADOR)) enviarCargador(callback);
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
        if (consulta.startsWith("/")) {
            var partes = consulta.split("\\s+", 2);
            var destino = partes[0].toLowerCase(Locale.ROOT).split("@", 2);
            if (destino.length == 2 && !destino[1].equalsIgnoreCase(usuarioBot)) return;
            String comando = destino[0];
            if (comando.equals("/start") || comando.equals("/help")) {
                enviar(chat, AYUDA);
                return;
            }
            modo = COMANDOS.get(comando);
            if (modo == null) {
                // En un grupo, un comando sin @bot puede ser de otro bot: solo se responde en privado.
                if (destino.length == 2 || mensaje.isUserMessage()) {
                    enviar(chat, "❓ Comando desconocido. Usa /help para ver las opciones.");
                }
                return;
            }
            preferencias.put(sesion, modo);
            if (partes.length == 1) {
                enviar(chat, invitacion(modo));
                return;
            }
            consulta = partes[1];
        }
        if (!mensaje.hasLocation() && consulta.isBlank()) return;
        if (consulta.length() > MAX_CONSULTA) {
            enviar(chat, "✂️ Ese texto es demasiado largo. Escribe solo una localidad, municipio o código postal, o comparte tu ubicación 📍.");
            return;
        }
        String aviso = noDisponible(modo);
        if (aviso != null) {
            enviar(chat, "⏳ " + aviso);
            return;
        }
        var posicion = mensaje.getLocation();
        var busqueda = new Busqueda(sesion, consulta, posicion == null ? null : posicion.getLatitude(),
                posicion == null ? null : posicion.getLongitude());
        String clave = UUID.randomUUID().toString();
        var listado = listado(busqueda, modo, clave);
        ejecutar(SendMessage.builder().chatId(chat).parseMode("HTML").text(listado.texto()).replyMarkup(listado.teclado()).build());
        busquedas.put(clave, busqueda);
    }

    /** Mensaje tras elegir un modo sin indicar lugar. */
    private static String invitacion(Modo modo) {
        return switch (modo) {
            case Combustible c -> "⛽ Buscaré " + c.nombre + ". Envía tu ubicación 📍, localidad o código postal.";
            case Recarga r when r == Recarga.RAPIDA ->
                    "⚡ Buscaré los 3 puntos de carga rápida (50 kW o más) más cercanos. Envía tu ubicación 📍, municipio o código postal.";
            case Recarga r -> "🔌 Buscaré los 3 cargadores eléctricos más cercanos. Envía tu ubicación 📍, municipio o código postal.";
        };
    }

    /** Aviso para el usuario si los datos que necesita el modo aún no están disponibles; null si lo están. */
    private String noDisponible(Modo modo) {
        var estado = modo instanceof Combustible ? precios.get() : cargadores.get();
        return estado.datos() == null ? estado.aviso() : null;
    }

    // ---------------------------------------------------------------- Listados

    /** Construye el listado del modo pedido. Requiere que sus datos estén disponibles. */
    private Listado listado(Busqueda busqueda, Modo modo, String clave) {
        return switch (modo) {
            case Combustible tipo -> listadoGasolineras(busqueda, tipo, clave);
            case Recarga tipo -> listadoCargadores(busqueda, tipo, clave);
        };
    }

    /**
     * Listado de las gasolineras más baratas: una primera fila con los otros carburantes, una fila
     * «Obtener ubicación» por estación (numerada igual que en el texto) y una última fila para pasar
     * a los cargadores eléctricos. Los selectores siguen disponibles aunque no haya resultados.
     */
    private Listado listadoGasolineras(Busqueda busqueda, Combustible tipo, String clave) {
        var estado = precios.get();
        var catalogo = estado.datos();
        var resultados = busqueda.latitud() == null ? catalogo.porLugar(busqueda.lugar(), tipo)
                : catalogo.cercanas(busqueda.latitud(), busqueda.longitud(), tipo);
        var texto = new StringBuilder("⛽ <b>").append(tipo.nombre).append(" · Opciones por precio</b>");
        if (!estado.aviso().isEmpty()) texto.append("\n⚠️ <i>").append(estado.aviso()).append("</i>");
        var filas = new ArrayList<InlineKeyboardRow>();
        BigDecimal masBarato = resultados.isEmpty() ? null : resultados.getFirst().estacion().precios().get(tipo);
        for (var resultado : resultados) {
            int numero = filas.size() + 1;
            texto.append("\n\n").append(Formato.MEDALLAS[numero - 1]).append(" <b>").append(numero).append(". ")
                    .append(Formato.fichaGasolinera(resultado, tipo, masBarato));
            filas.add(new InlineKeyboardRow(botonMapa(numero, PREFIJO_UBICACION + resultado.estacion().id())));
        }
        if (resultados.isEmpty()) {
            texto.append("\n\n🔍 No he encontrado precios de ").append(tipo.nombre)
                    .append(busqueda.latitud() == null ? " para ese lugar." : " en 50 km.");
        }
        texto.append("\n\n📊 <i>Datos del Ministerio · ")
                .append(catalogo.fecha.isBlank() ? "fecha desconocida" : Formato.html(catalogo.fecha)).append("</i>");
        avisoAntiguedad(texto, catalogo.publicado(), PRECIOS_ANTIGUOS, "Precios");

        var otrosCarburantes = new InlineKeyboardRow();
        var electricos = new InlineKeyboardRow();
        COMANDOS.forEach((comando, alternativa) -> {
            switch (alternativa) {
                case Combustible c when c != tipo -> otrosCarburantes.add(botonModo("🔄 " + c.nombre, clave, comando));
                case Recarga r -> electricos.add(botonModo(r == Recarga.TODAS ? "🔌 Cargadores eléctricos" : "⚡ Carga rápida", clave, comando));
                default -> { }
            }
        });
        filas.addFirst(otrosCarburantes);
        filas.add(electricos);
        return new Listado(texto.toString(), InlineKeyboardMarkup.builder().keyboard(filas).build());
    }

    /**
     * Listado de los puntos de recarga más cercanos: siempre los tres más próximos que cumplan el
     * modo, a la distancia que haga falta, avisando si se ha ampliado la búsqueda. La primera fila
     * alterna entre todos los cargadores y solo carga rápida; la última vuelve a las gasolineras.
     *
     * <p>En las búsquedas por texto, el lugar se sitúa con sus gasolineras o, si no tiene
     * ninguna, con sus propios puntos de recarga (véase {@link Lugar#resolver}).
     * El listado indica el lugar y su provincia, y avisa si ha supuesto una errata.
     */
    private Listado listadoCargadores(Busqueda busqueda, Recarga modo, String clave) {
        var estado = cargadores.get();
        var datos = estado.datos();
        boolean porTexto = busqueda.latitud() == null;
        var lugar = porTexto ? Lugar.resolver(busqueda.lugar(), datos, precios.get().datos()) : null;
        var origen = !porTexto ? new Geo.Coordenadas(busqueda.latitud(), busqueda.longitud())
                : lugar == null ? null : lugar.centro();
        var resultados = origen == null ? List.<Cargadores.Resultado>of()
                : datos.cercanos(origen.latitud(), origen.longitud(), modo);

        var texto = new StringBuilder(modo == Recarga.RAPIDA
                ? "⚡ <b>Carga rápida (50 kW o más) · Los más cercanos</b>"
                : "🔌 <b>Cargadores eléctricos · Los más cercanos</b>");
        if (!estado.aviso().isEmpty()) texto.append("\n⚠️ <i>").append(estado.aviso()).append("</i>");
        if (lugar != null) {
            texto.append("\n<i>").append(lugar.corrige(busqueda.lugar())
                            ? "No encuentro «" + Formato.html(busqueda.lugar()) + "». Te muestro los alrededores de "
                            : "Alrededor de ")
                    .append(Formato.html(lugar.descripcion())).append("</i>");
        }
        if (!resultados.isEmpty() && resultados.getLast().distanciaKm() > RADIO_CERCANO_KM) {
            texto.append("\n<i>Hay pocos puntos cerca: he ampliado la búsqueda hasta ")
                    .append(Formato.km(resultados.getLast().distanciaKm())).append(" para mostrarte ")
                    .append(resultados.size() == 1 ? "esta opción" : resultados.size() + " opciones").append(".</i>");
        }
        var filas = new ArrayList<InlineKeyboardRow>();
        for (var resultado : resultados) {
            int numero = filas.size() + 1;
            texto.append("\n\n").append(Formato.MEDALLAS[numero - 1]).append(" <b>").append(numero).append(". ")
                    .append(Formato.fichaCargador(resultado, modo));
            filas.add(new InlineKeyboardRow(botonMapa(numero, PREFIJO_CARGADOR + resultado.punto().id())));
        }
        if (origen == null) {
            texto.append("\n\n🔍 No encuentro ese lugar. Prueba con el municipio o el código postal, o comparte tu ubicación.");
        } else if (resultados.isEmpty()) {
            texto.append("\n\n🔍 No hay puntos de ese tipo en los datos oficiales.");
        }
        texto.append("\n\n📊 <i>Puntos de recarga oficiales (MITERD) · ")
                .append(datos.fecha().isBlank() ? "fecha desconocida" : datos.fecha()).append("</i>");
        avisoAntiguedad(texto, datos.publicado(), CARGADORES_ANTIGUOS, "Datos");
        texto.append("\n<i>Los datos oficiales aún no incluyen precios ni disponibilidad: consúltalos en la app del operador.</i>");

        var alternar = new InlineKeyboardRow(modo == Recarga.RAPIDA
                ? botonModo("🔌 Todos los cargadores", clave, COMANDO_DE.get(Recarga.TODAS))
                : botonModo("⚡ Solo carga rápida", clave, COMANDO_DE.get(Recarga.RAPIDA)));
        var gasolineras = new InlineKeyboardRow();
        COMANDOS.forEach((comando, alternativa) -> {
            if (alternativa instanceof Combustible c) gasolineras.add(botonModo("⛽ " + c.nombre, clave, comando));
        });
        filas.addFirst(alternar);
        filas.add(gasolineras);
        return new Listado(texto.toString(), InlineKeyboardMarkup.builder().keyboard(filas).build());
    }

    /** Si los datos superan la antigüedad indicada, añade un aviso con su edad real. */
    private void avisoAntiguedad(StringBuilder texto, Instant publicado, Duration umbral, String que) {
        if (publicado == null) return;
        var antiguedad = Duration.between(publicado, reloj.instant());
        if (antiguedad.compareTo(umbral) > 0) {
            texto.append("\n⚠️ <i>").append(que).append(" de hace ").append(Formato.duracion(antiguedad))
                    .append(": los más recientes disponibles.</i>");
        }
    }

    private static InlineKeyboardButton botonModo(String texto, String clave, String comando) {
        return InlineKeyboardButton.builder().text(texto).callbackData(PREFIJO_MODO + clave + ":" + comando).build();
    }

    private static InlineKeyboardButton botonMapa(int numero, String datos) {
        return InlineKeyboardButton.builder().text("🗺️ " + numero + " · Obtener ubicación").callbackData(datos).build();
    }

    // ---------------------------------------------------------------- Botones

    /**
     * Comprueba que el botón pertenece al usuario y al chat originales, repite la búsqueda con el
     * nuevo modo y edita el mensaje. Solo entonces guarda la preferencia y confirma el cambio. Si la
     * edición falla (por ejemplo, por dos pulsaciones seguidas), responde igualmente al botón para
     * que Telegram no lo deje cargando.
     */
    private void cambiarModo(CallbackQuery callback) throws TelegramApiException {
        String[] partes = callback.getData().split(":", 3);
        var busqueda = partes.length == 3 ? busquedas.get(partes[1]) : null;
        var modo = partes.length == 3 ? COMANDOS.get(partes[2]) : null;
        var respuesta = AnswerCallbackQuery.builder().callbackQueryId(callback.getId());
        if (busqueda == null || modo == null || !(callback.getMessage() instanceof Message mensaje)
                || mensaje.getChatId() != busqueda.sesion().chat()) {
            ejecutar(respuesta.text("⌛ Esta búsqueda ha caducado. Envía de nuevo tu ubicación o localidad.").build());
            return;
        }
        if (callback.getFrom() == null || callback.getFrom().getId() != busqueda.sesion().usuario()) {
            ejecutar(respuesta.text("🙋 Envía tu propia búsqueda para cambiar el listado.").build());
            return;
        }
        String aviso = noDisponible(modo);
        if (aviso != null) {
            ejecutar(respuesta.text("⏳ " + aviso).build());
            return;
        }
        var listado = listado(busqueda, modo, partes[1]);
        try {
            ejecutar(EditMessageText.builder().chatId(mensaje.getChatId()).messageId(mensaje.getMessageId())
                    .parseMode("HTML").text(listado.texto()).replyMarkup(listado.teclado()).build());
        } catch (TelegramApiException e) {
            ejecutar(respuesta.text("⚠️ No he podido actualizar el listado. Inténtalo de nuevo.").build());
            throw e;
        }
        preferencias.put(busqueda.sesion(), modo);
        ejecutar(respuesta.text(switch (modo) {
            case Combustible c -> "✅ Combustible cambiado a " + c.nombre;
            case Recarga r when r == Recarga.RAPIDA -> "⚡ Mostrando solo carga rápida";
            case Recarga r -> "🔌 Mostrando todos los cargadores";
        }).build());
    }

    /**
     * Resuelve la gasolinera por su identificador en el catálogo vigente y envía su posición al chat
     * del botón; si ya no existe, avisa de que hay que repetir la búsqueda.
     */
    private void enviarGasolinera(CallbackQuery consulta) throws TelegramApiException {
        var catalogo = precios.get().datos();
        String datos = consulta.getData();
        var estacion = datos != null && datos.startsWith(PREFIJO_UBICACION) && catalogo != null
                ? catalogo.estacion(datos.substring(PREFIJO_UBICACION.length())) : null;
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
        var punto = datos == null ? null : datos.punto(consulta.getData().substring(PREFIJO_CARGADOR.length()));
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

    private void noLocalizado(CallbackQuery consulta) throws TelegramApiException {
        ejecutar(AnswerCallbackQuery.builder().callbackQueryId(consulta.getId())
                .text("❌ Ubicación no disponible. Repite la búsqueda.").build());
    }

    // ---------------------------------------------------------------- Envío

    /**
     * Envía respuestas de texto sin teclado ni formato, como la ayuda y los avisos de disponibilidad.
     */
    private void enviar(long chat, String texto) throws TelegramApiException {
        ejecutar(SendMessage.builder().chatId(chat).text(texto).build());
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
