package gasofa.bot;

import tools.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.User;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendVenue;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba el diálogo y los botones interceptando las llamadas al cliente de Telegram, sin
 * credenciales ni tráfico externo.
 *
 * @author Moisés Pita Merino
 */
class CheapGasofaBotTest {
    @Test void ayudaBreveConVozTemasYVueltaAlInicio() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> { enviados.add(args[0]); return null; });
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(null, "Descargando"),
                () -> SIN_CARGADORES, "cheap_bot")) {
            for (String comando : java.util.List.of("/start", "/help")) {
                bot.consume(mensaje("\"text\":\"" + comando + "\""));
                var inicio = assertInstanceOf(SendMessage.class, enviados.getLast());
                assertTrue(inicio.getText().contains("Busca por voz"));
                assertTrue(inicio.getText().contains("privado"));
                assertTrue(inicio.getText().length() < 400);
                var filas = ((InlineKeyboardMarkup) inicio.getReplyMarkup()).getKeyboard();
                assertEquals("HTML", inicio.getParseMode());
                assertTrue(inicio.getText().contains("<blockquote>"));
                assertEquals(java.util.List.of(1, 2, 1), filas.stream().map(f -> f.size()).toList());
                assertEquals("primary", filas.getFirst().getFirst().getStyle());
                assertEquals("danger", filas.get(1).getFirst().getStyle());
                assertEquals("success", filas.get(1).getLast().getStyle());
                assertNull(filas.getLast().getFirst().getStyle());
                var temas = new java.util.HashSet<String>();
                for (var fila : filas) {
                    for (var boton : fila) {
                        bot.consume(pulsacion(boton.getCallbackData()));
                        var tema = assertInstanceOf(EditMessageText.class, enviados.getLast());
                        assertEquals("HTML", tema.getParseMode());
                        assertTrue(tema.getText().length() < 500);
                        temas.add(tema.getText());
                        var volver = tema.getReplyMarkup().getKeyboard().getFirst().getFirst();
                        assertEquals("primary", volver.getStyle());
                        bot.consume(pulsacion(volver.getCallbackData()));
                        assertEquals(inicio.getText(), ((EditMessageText) enviados.getLast()).getText());
                    }
                }
                assertEquals(4, temas.size());
            }
            for (String modo : java.util.List.of("/diesel", "/gasolina95", "/gasolina98", "/cargadores", "/cargarapida")) {
                bot.consume(mensaje("\"text\":\"" + modo + "\""));
                var invitacion = (SendMessage) enviados.getLast();
                assertEquals("HTML", invitacion.getParseMode());
                assertTrue(invitacion.getText().contains("</b>\n<i>"));
                assertTrue(invitacion.getText().contains("nota de voz"));
                assertTrue(invitacion.getText().contains("ubicación"));
            }
        }
    }

    @Test void puertoInvalidoImpideLaDescargaPeroPermiteBuscarPorTexto() throws Exception {
        var catalogo = CatalogoTest.catalogo();
        for (String puerto : java.util.List.of("abc", "0", "-1", "65536")) {
            var enviados = new ArrayList<Object>();
            var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                    new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                        enviados.add(args[0]);
                        return null;
                    });
            try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                    () -> SIN_CARGADORES, "cheap_bot", java.time.Clock.systemUTC(), Voz.configurar(puerto))) {
                bot.consume(mensaje("\"voice\":{\"file_id\":\"abc\",\"file_unique_id\":\"xyz\",\"duration\":3}"));
                assertEquals(1, enviados.size());
                assertEquals(Formato.avisoVoz(Voz.Aviso.ERROR), assertInstanceOf(SendMessage.class, enviados.getFirst()).getText());
                bot.consume(mensaje("\"text\":\"/diesel 05001\""));
                assertTrue(assertInstanceOf(SendMessage.class, enviados.getLast()).getText().contains("1. Lejos"));
            }
        }
    }

    @Test void interpretaConsultasHabladas() {
        assertEquals("/gasolina98 madrid", Consulta.interpretar("Gasolina noventa y ocho en Madrid."));
        assertEquals("/diesel sevilla", Consulta.interpretar("¿Dónde hay diésel barato en Sevilla?"));
        assertEquals("/cargarapida zaragoza", Consulta.interpretar("Carga rápida en Zaragoza."));
        assertEquals("/cargadores 28013", Consulta.interpretar("Cargadores en 28 013"));
        assertEquals("la coruna", Consulta.interpretar("La Coruña."));
        assertEquals("", Consulta.interpretar("..."));
    }

    @Test void interpretaHablaContinuaYErroresDeTranscripcion() {
        assertEquals("/diesel barcelona", Consulta.interpretar("¿Dónde está la gasolinera más barata de diésel en Barcelona?"));
        assertEquals("/gasolina98 alcala de nares",
                Consulta.interpretar("Búscame la gasolinera más barata de gasolina 98 en Alcalá de Nares."));
        assertEquals("/gasolina95 malaga", Consulta.interpretar("Gasolina Simplomo 95 en Málaga."));
        assertEquals("/gasolina95 malaga", Consulta.interpretar("Gasolina sin plomo noventa y cinco en Málaga."));
        assertEquals("/gasolina95 san jose", Consulta.interpretar("Gasolina95en San José"));
        assertEquals("/diesel la coruna", Consulta.interpretar("Gasóleo en La Coruña."));
        assertEquals("/cargadores vivo", Consulta.interpretar("Cargadores en vivo."));
        assertEquals("/cargarapida zaragoza", Consulta.interpretar("Cargarápida en Zaragoza"));
        assertEquals("san pedro de vivo", Consulta.interpretar("San Pedro de Vivo"));
    }

    private static Catalogo municipios(String... nombres) throws Exception {
        var filas = new java.util.StringJoiner(",");
        for (String nombre : nombres) filas.add("""
            {"Rótulo":"Estación %s","Municipio":"%s","Provincia":"MADRID","Latitud":"40","Longitud (WGS84)":"-3",
             "Precio Gasoleo A":"1,40","Precio Gasolina 95 E5":"1,50"}
            """.formatted(nombre, nombre));
        return Catalogo.leer(new java.io.StringReader("{\"ListaEESSPrecio\":[" + filas + "]}"));
    }

    @Test void reconoceBuitragoDelLozoyaSinPausas() throws Exception {
        var catalogo = municipios("Buitrago del Lozoya", "Lozoya", "Alcalá de Henares", "Vigo");
        for (String voz : java.util.List.of("Buitrago del Lozoya.", "Muy trago del Lozoya.",
                "Vuitrago del lozoya.", "Buitrago del Lozolla.", "Vuitrago del Lozolla.",
                "Bu y trago del Lozolla.", "Bui trago de Lozoya")) {
            var opciones = Toponimos.buscar(Consulta.interpretar(voz), catalogo, null);
            assertEquals(1, opciones.size(), voz);
            assertEquals("Buitrago del Lozoya", opciones.getFirst().nombre(), voz);
            assertEquals(opciones, Toponimos.buscar(Consulta.interpretar("Diésel en " + voz).split(" ", 2)[1], catalogo, null));
        }
        assertEquals("Alcalá de Henares", Toponimos.buscar("Alcalá de Nares", catalogo, null).getFirst().nombre());
        assertEquals("Vigo", Toponimos.buscar("vivo", catalogo, null).getFirst().nombre());
        assertTrue(Toponimos.buscar("05001", catalogo, null).isEmpty());
        assertEquals("lozoya", Consulta.interpretar("Lozoya"));
        assertEquals("buitrago", Consulta.interpretar("Buitrago"));
        assertEquals("garganta de los montes", Consulta.interpretar("Garganta de los Montes"));
    }

    @Test void separaLocalidadesHomonimasYConservaLaSeleccionAlCambiarDeModo() throws Exception {
        var catalogo = Catalogo.leer(new java.io.StringReader("""
                {"ListaEESSPrecio":[
                 {"Rótulo":"Norte","Latitud":"41","Longitud (WGS84)":"-3","Municipio":"Uno",
                  "Localidad":"El Pinar","Provincia":"Madrid","Precio Gasoleo A":"1,50"},
                 {"Rótulo":"Sur","Latitud":"39","Longitud (WGS84)":"-3","Municipio":"Dos",
                  "Localidad":"El Pinar","Provincia":"Madrid","Precio Gasoleo A":"1,00"},
                 {"Rótulo":"Este","Latitud":"40","Longitud (WGS84)":"-1","Municipio":"El Pinar",
                  "Provincia":"Teruel","Precio Gasoleo A":"1,10"}]}
                """));
        var puntos = CargadoresTest.leer(CargadoresTest.xml("2026-12-11T13:00:00+01:00",
                new CargadoresTest.Sitio("NO", "Punto Norte", "Op", "28000", "Uno", 41, -3, "",
                        "iec62196T2COMBO,mode4DC,cableMode3,50000"),
                new CargadoresTest.Sitio("SU", "Punto Sur", "Op", "28001", "Dos", 39, -3, "",
                        "iec62196T2COMBO,mode4DC,cableMode3,50000")));
        assertEquals(1, Toponimos.buscar("Uno", catalogo, puntos).size());
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> { enviados.add(args[0]); return null; });
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> new ServicioDatos.Estado<>(puntos, ""), "cheap_bot")) {
            bot.consume(mensaje("\"text\":\"/cargarapida El Pinar\""));
            var menu = (SendMessage) enviados.getFirst();
            var filas = ((InlineKeyboardMarkup) menu.getReplyMarkup()).getKeyboard();
            assertEquals(3, filas.size());
            var boton = filas.stream().map(f -> f.getFirst()).filter(b -> b.getText().contains("Uno")).findFirst().orElseThrow();
            enviados.clear();
            bot.consume(pulsacion(boton.getCallbackData()));
            var listado = (EditMessageText) enviados.getFirst();
            assertTrue(listado.getText().contains("1. Punto Norte"), listado.getText());
            assertTrue(listado.getText().contains("Carga rápida"));
            enviados.clear();
            bot.consume(pulsacion(listado.getReplyMarkup().getKeyboard().getLast().getFirst().getCallbackData()));
            var texto = ((EditMessageText) enviados.getFirst()).getText();
            assertTrue(texto.contains("1. Norte"), texto);
            assertFalse(texto.contains("Sur"));
            assertFalse(texto.contains("Este"));
        }
    }

    @Test void paginaTodasLasOpcionesSinPerderElMunicipioExacto() throws Exception {
        var catalogo = municipios("Villa", "Villa Alba", "Villa Baja", "Villa Clara", "Villa Dorada",
                "Villa Este", "Villa Fría", "Villa Grande", "Villa Hermosa", "Villa Verde");
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> { enviados.add(args[0]); return null; });
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> SIN_CARGADORES, "cheap_bot")) {
            bot.consume(mensaje("\"text\":\"Villa\""));
            var menu = (SendMessage) enviados.getFirst();
            var filas = ((InlineKeyboardMarkup) menu.getReplyMarkup()).getKeyboard();
            assertEquals("Villa (Madrid)", filas.getFirst().getFirst().getText());
            enviados.clear();
            bot.consume(pulsacion(filas.getLast().getFirst().getCallbackData()));
            var segunda = ((EditMessageText) enviados.getFirst()).getReplyMarkup().getKeyboard();
            assertEquals(3, segunda.size());
            assertTrue(segunda.getLast().getFirst().getText().contains("Anterior"));
            enviados.clear();
            bot.consume(pulsacion(segunda.get(1).getFirst().getCallbackData()));
            assertTrue(((EditMessageText) enviados.getFirst()).getText().contains("1. Estación Villa Verde"));
        }
    }

    @Test void procesaVozPrivadaConServicioHttp() throws Exception {
        var servidor = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var estado = new java.util.concurrent.atomic.AtomicInteger(200);
        var frase = new java.util.concurrent.atomic.AtomicReference<>("Búscame la gasolinera más barata de gasolina 95 en San José.");
        servidor.createContext("/v1/transcribe", intercambio -> {
            try (intercambio) {
                assertEquals("audio/ogg", intercambio.getRequestHeaders().getFirst("Content-Type"));
                assertArrayEquals(new byte[]{1, 2}, intercambio.getRequestBody().readAllBytes());
                var json = ("{\"text\":\"" + frase.get() + "\"}").getBytes(StandardCharsets.UTF_8);
                intercambio.sendResponseHeaders(estado.get(), json.length);
                intercambio.getResponseBody().write(json);
            }
        });
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    if (args[0] instanceof org.telegram.telegrambots.meta.api.methods.GetFile)
                        return new org.telegram.telegrambots.meta.api.objects.File();
                    if (metodo.getName().equals("downloadFileAsStream"))
                        return new java.io.ByteArrayInputStream(new byte[]{1, 2});
                    enviados.add(args[0]);
                    return null;
                });
        var catalogo = new java.util.concurrent.atomic.AtomicReference<>(CatalogoTest.catalogo());
        String voz = "\"voice\":{\"file_id\":\"abc\",\"file_unique_id\":\"xyz\",\"duration\":3}";
        servidor.start();
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo.get(), ""),
                () -> SIN_CARGADORES, "cheap_bot", java.time.Clock.systemUTC(), new Voz(servidor.getAddress().getPort()))) {
            bot.consume(mensaje("group", voz));
            assertTrue(enviados.isEmpty());
            bot.consume(mensaje("private", voz));
            assertTrue(((SendMessage) enviados.getFirst()).getText().contains("1. Solo 95"));
            assertTrue(((SendMessage) enviados.getFirst()).getText().contains("san jose"));
            catalogo.set(municipios("Torrejón de Velasco", "Torrejón de la Calzada", "Torrejón de Ardoz", "Torrejoncillo"));
            frase.set("Gasolina noventa y cinco en Torre jón.");
            for (String entrada : java.util.List.of(voz, "\"text\":\"/gasolina95 torrejón\"",
                    "\"text\":\"Gasolina 95 en Torrejón\"", "\"text\":\"Torrejón\"")) {
                bot.consume(mensaje("private", entrada));
                var menu = (SendMessage) enviados.getLast();
                var filas = ((InlineKeyboardMarkup) menu.getReplyMarkup()).getKeyboard();
                assertEquals(3, filas.size());
                var boton = filas.getLast().getFirst();
                assertEquals("Torrejón de Velasco (Madrid)", boton.getText());
                assertTrue(boton.getCallbackData().length() <= 64);
                var ajeno = pulsacion(boton.getCallbackData());
                ajeno.getCallbackQuery().getFrom().setId(44L);
                bot.consume(ajeno);
                assertTrue(((AnswerCallbackQuery) enviados.getLast()).getText().contains("propia"));
                enviados.clear();
                bot.consume(pulsacion(boton.getCallbackData()));
                var listado = (EditMessageText) enviados.getFirst();
                assertTrue(listado.getText().contains("Gasolina 95"));
                assertTrue(listado.getText().contains("Estación Torrejón de Velasco"));
                assertFalse(listado.getText().contains("Calzada"));
                bot.consume(pulsacion(boton.getCallbackData()));
                assertTrue(((AnswerCallbackQuery) enviados.getLast()).getText().contains("Repite"));
            }
            bot.consume(mensaje("private", voz.replace(":3}", ":31}")));
            var limite = (SendMessage) enviados.getLast();
            assertEquals("HTML", limite.getParseMode());
            assertTrue(limite.getText().contains("30 segundos y 2 MiB"));
            frase.set("");
            bot.consume(mensaje("private", voz));
            assertTrue(((SendMessage) enviados.getLast()).getText().contains("<b>No he entendido la nota</b>"));
            estado.set(503);
            bot.consume(mensaje("private", voz));
            assertTrue(((SendMessage) enviados.getLast()).getText().contains("<b>Hay varias notas en espera</b>"));
            estado.set(500);
            bot.consume(mensaje("private", voz));
            assertTrue(((SendMessage) enviados.getLast()).getText().contains("escribe"));
        } finally {
            servidor.stop(0);
        }
    }

    /** Estado de cargadores aún sin datos, para las pruebas que solo usan gasolineras. */
    static final ServicioDatos.Estado<Cargadores> SIN_CARGADORES = new ServicioDatos.Estado<>(null, "Descargando cargadores");

    @Test void ampliaRadioSinRepetirYPermiteVolverYObtenerElMapa() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> { enviados.add(args[0]); return null; });
        var catalogo = CatalogoTest.catalogo();
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> SIN_CARGADORES, "cheap_bot")) {
            bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
            var primera = (SendMessage) enviados.getFirst();
            var mas = ((InlineKeyboardMarkup) primera.getReplyMarkup()).getKeyboard().get(4).getFirst();
            assertFalse(primera.getText().contains("Fuera del radio"));
            assertTrue(primera.getText().contains("3. Centro"), "a igual precio, primero la más cercana");
            var ajeno = pulsacion(mas.getCallbackData());
            ajeno.getCallbackQuery().getFrom().setId(44L);
            bot.consume(ajeno);
            assertTrue(((AnswerCallbackQuery) enviados.getLast()).getText().contains("propia"));
            enviados.clear();
            bot.consume(pulsacion(mas.getCallbackData()));
            var segunda = assertInstanceOf(EditMessageText.class, enviados.getFirst());
            assertTrue(segunda.getText().contains("4. Fuera del radio"));
            assertTrue(segunda.getText().contains("5. Norte"));
            assertFalse(segunda.getText().contains("Diagonal"));
            assertFalse(segunda.getText().contains("🥇"));
            var filas = segunda.getReplyMarkup().getKeyboard();
            assertTrue(filas.get(1).getFirst().getText().contains("4 ·"));
            assertEquals(1, filas.get(3).size());
            assertTrue(filas.get(3).getFirst().getText().contains("Anterior"));
            bot.consume(pulsacion(filas.get(1).getFirst().getCallbackData()));
            assertEquals("Fuera del radio", ((SendVenue) enviados.getLast()).getTitle());
            enviados.clear();
            bot.consume(pulsacion(filas.get(3).getFirst().getCallbackData()));
            assertEquals(primera.getText(), ((EditMessageText) enviados.getFirst()).getText());
        }
    }

    @Test void agotaLaZonaAntesDeOfrecerAlrededores() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> { enviados.add(args[0]); return null; });
        var filas = new java.util.StringJoiner(",");
        for (int i = 1; i <= 8; i++) filas.add("""
            {"IDEESS":"%d","Rótulo":"Surtidor %d","Municipio":"%s","C.P.":"%s",
             "Latitud":"40","Longitud (WGS84)":"-3","Precio Gasoleo A":"1,%d0"}
            """.formatted(i, i, i == 8 ? "Otro" : "Centro", i == 8 ? "28002" : "28001", i));
        var catalogo = Catalogo.leer(new java.io.StringReader("{\"ListaEESSPrecio\":[" + filas + "]}"));
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> SIN_CARGADORES, "cheap_bot")) {
            for (String origen : java.util.List.of("Centro", "28001")) {
                enviados.clear();
                bot.consume(mensaje("\"text\":\"" + origen + "\""));
                var primera = (SendMessage) enviados.getFirst();
                var mas = ((InlineKeyboardMarkup) primera.getReplyMarkup()).getKeyboard().get(4).getFirst();
                enviados.clear();
                bot.consume(pulsacion(mas.getCallbackData()));
                var segunda = (EditMessageText) enviados.getFirst();
                assertTrue(segunda.getText().contains("4. Surtidor 4"));
                var navegacion = segunda.getReplyMarkup().getKeyboard().get(4);
                assertEquals(java.util.List.of("⬅️ Anterior", "Ver más ➡️"),
                        navegacion.stream().map(b -> b.getText()).toList());
                enviados.clear();
                bot.consume(pulsacion(navegacion.getLast().getCallbackData()));
                var tercera = (EditMessageText) enviados.getFirst();
                assertTrue(tercera.getText().contains("7. Surtidor 7"));
                assertFalse(tercera.getText().contains("Surtidor 8"));
                var botones = tercera.getReplyMarkup().getKeyboard().get(2);
                assertEquals(3, botones.size());
                assertTrue(botones.stream().allMatch(b -> "primary".equals(b.getStyle())));
                assertEquals("⏮️", botones.get(1).getText());
                var ampliar = botones.getLast();
                assertTrue(ampliar.getText().contains("Ver alrededores"));
                enviados.clear();
                bot.consume(pulsacion(ampliar.getCallbackData()));
                var fuera = (EditMessageText) enviados.getFirst();
                assertTrue(fuera.getText().contains("8. Surtidor 8"));
                assertTrue(fuera.getText().contains("centro estimado"));
                assertFalse(fuera.getText().contains("Surtidor 7"));
                var ultima = fuera.getReplyMarkup().getKeyboard().get(2);
                assertEquals(2, ultima.size());
                assertEquals("⏮️", ultima.getLast().getText());
                enviados.clear();
                bot.consume(pulsacion(ultima.getLast().getCallbackData()));
                var inicio = assertInstanceOf(EditMessageText.class, enviados.getFirst());
                assertEquals(primera.getText(), inicio.getText());
                assertEquals(1, inicio.getReplyMarkup().getKeyboard().get(4).size());
                assertEquals(mas.getCallbackData(), inicio.getReplyMarkup().getKeyboard().get(4).getFirst().getCallbackData());
            }
        }
    }
    /**
     * Simula la búsqueda, dos cambios de combustible y la selección del mapa. Comprueba el orden y el
     * contenido de las operaciones enviadas.
     */
    @Test void procesaComandosUbicacionYTextoSinConectarATelegram() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    enviados.add(args[0]);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, "Últimos datos guardados"), () -> SIN_CARGADORES, "cheap_bot");
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        assertEquals(1, enviados.size());
        var menu = assertInstanceOf(SendMessage.class, enviados.getFirst());
        assertEquals("HTML", menu.getParseMode());
        assertTrue(menu.getText().contains(" € por litro</b>"));
        assertFalse(menu.getText().contains("/l"));
        assertTrue(menu.getText().contains("Últimos datos guardados"));
        assertTrue(menu.getText().contains("🥇 <b>1. Diagonal"));
        assertEquals(3, menu.getText().lines().filter(l -> l.startsWith("<blockquote>")).count());
        assertEquals(3, menu.getText().lines().filter(l -> l.endsWith("</blockquote>")).count());
        assertTrue(menu.getText().contains("€ por litro</b> · a <b>"));
        assertTrue(menu.getText().contains("(+0,10 €)"), "muestra cuánto más cuesta que la más barata");
        var teclado = ((InlineKeyboardMarkup) menu.getReplyMarkup()).getKeyboard();
        assertEquals(6, teclado.size(), "carburantes, tres estaciones, navegación y cargadores");
        assertTrue(teclado.getFirst().stream().allMatch(b -> "danger".equals(b.getStyle())));
        assertTrue(teclado.getLast().stream().allMatch(b -> "success".equals(b.getStyle())));
        assertTrue(teclado.subList(1, 4).stream().allMatch(f -> f.getFirst().getStyle() == null));
        assertEquals("primary", teclado.get(4).getFirst().getStyle());
        assertTrue(teclado.get(4).getFirst().getText().contains("Ver más"));
        var cambio = new CallbackQuery();
        cambio.setId("combustible");
        cambio.setFrom(User.builder().id(3L).firstName("Ana").isBot(false).build());
        cambio.setMessage(mensaje("\"text\":\"listado\"").getMessage());
        cambio.setData(teclado.getFirst().getFirst().getCallbackData());
        var pulsacion = new Update();
        pulsacion.setCallbackQuery(cambio);
        enviados.clear();
        bot.consume(pulsacion);
        var actualizado = assertInstanceOf(EditMessageText.class, enviados.getFirst());
        assertEquals("HTML", actualizado.getParseMode());
        assertTrue(actualizado.getText().contains("Gasolina 95 E5"));
        assertTrue(actualizado.getText().contains("2. Norte"));
        assertTrue(assertInstanceOf(AnswerCallbackQuery.class, enviados.getLast()).getText().contains("cambiado"));
        cambio.setData(actualizado.getReplyMarkup().getKeyboard().getFirst().getLast().getCallbackData());
        enviados.clear();
        bot.consume(pulsacion);
        assertTrue(assertInstanceOf(EditMessageText.class, enviados.getFirst()).getText().contains("Gasolina 98 E5"));
        enviados.clear();
        bot.consume(new Update());
        bot.consume(mensaje("\"text\":\"/diesel@otro_bot\""));
        assertTrue(enviados.isEmpty());
        bot.consume(mensaje("\"text\":\"/gasolina95@cheap_bot san jose\""));
        assertEquals(1, enviados.size());
        assertTrue(((SendMessage) enviados.getFirst()).getText().contains("1. Solo 95"));
        enviados.clear();
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        assertEquals(1, enviados.size());
        var listado = (SendMessage) enviados.getFirst();
        assertTrue(listado.getText().contains("2. Norte"));
        var filas = ((InlineKeyboardMarkup) listado.getReplyMarkup()).getKeyboard();
        assertEquals(4, filas.size());
        var consulta = new CallbackQuery();
        consulta.setId("seleccion");
        consulta.setData(filas.get(2).getFirst().getCallbackData());
        consulta.setMessage(mensaje("\"text\":\"listado\"").getMessage());
        var seleccion = new Update();
        seleccion.setCallbackQuery(consulta);
        enviados.clear();
        bot.consume(seleccion);
        assertEquals(2, enviados.size());
        assertInstanceOf(AnswerCallbackQuery.class, enviados.getFirst());
        var lugar = assertInstanceOf(SendVenue.class, enviados.getLast());
        assertEquals("Norte", lugar.getTitle());
        assertEquals(40.02, lugar.getLatitude());
        consulta.setData("ubic:inexistente");
        enviados.clear();
        bot.consume(seleccion);
        assertEquals(1, enviados.size());
        assertTrue(assertInstanceOf(AnswerCallbackQuery.class, enviados.getFirst()).getText().contains("Repite"));
        enviados.clear();
        bot.consume(mensaje("\"text\":\"05002\""));
        assertTrue(((SendMessage) enviados.getFirst()).getText().contains("No he encontrado"));
    }

    /**
     * En un grupo ignora comandos desconocidos sin mención (pueden ser de otro bot) y, si la edición
     * del listado falla, responde igualmente al botón para que no quede cargando.
     */
    @Test void ignoraComandosAjenosEnGruposYRespondeAlBotonSiFallaLaEdicion() throws Exception {
        var enviados = new ArrayList<Object>();
        var fallarEdicion = new boolean[]{false};
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    if (fallarEdicion[0] && args[0] instanceof EditMessageText) {
                        throw new TelegramApiException("message is not modified");
                    }
                    enviados.add(args[0]);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""), () -> SIN_CARGADORES, "cheap_bot");
        bot.consume(mensaje("group", "\"text\":\"/otro\""));
        assertTrue(enviados.isEmpty());
        bot.consume(mensaje("group", "\"text\":\"/otro@cheap_bot\""));
        assertTrue(((SendMessage) enviados.getFirst()).getText().contains("desconocido"));

        enviados.clear();
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        var teclado = ((InlineKeyboardMarkup) ((SendMessage) enviados.getFirst()).getReplyMarkup()).getKeyboard();
        var cambio = new CallbackQuery();
        cambio.setId("combustible");
        cambio.setFrom(User.builder().id(3L).firstName("Ana").isBot(false).build());
        cambio.setMessage(mensaje("\"text\":\"listado\"").getMessage());
        cambio.setData(teclado.getFirst().getFirst().getCallbackData());
        var pulsacion = new Update();
        pulsacion.setCallbackQuery(cambio);
        enviados.clear();
        fallarEdicion[0] = true;
        bot.consume(pulsacion);
        assertEquals(1, enviados.size());
        assertTrue(assertInstanceOf(AnswerCallbackQuery.class, enviados.getFirst()).getText().contains("No he podido"));
    }

    /**
     * Con Telegram respondiendo en 200 ms, veinte chats distintos se atienden en paralelo (en serie
     * tardarían 4 s), mientras que los mensajes de un mismo chat conservan su orden.
     */
    @Test void atiendeChatsEnParaleloYCadaChatEnOrden() throws Exception {
        var enviados = new java.util.concurrent.ConcurrentLinkedQueue<SendMessage>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    Thread.sleep(200);
                    if (args[0] instanceof SendMessage s) enviados.add(s);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""), () -> SIN_CARGADORES, "cheap_bot");
        var lote = new ArrayList<Update>();
        for (int chat = 100; chat < 120; chat++) {
            lote.add(mensaje("private", chat, "\"location\":{\"latitude\":40,\"longitude\":-3}"));
        }
        // En el chat 7, el cambio de carburante debe aplicarse antes de la búsqueda que le sigue.
        lote.add(mensaje("private", 7, "\"text\":\"/gasolina95\""));
        lote.add(mensaje("private", 7, "\"location\":{\"latitude\":40,\"longitude\":-3}"));
        long inicio = System.nanoTime();
        bot.consume(lote);
        bot.close();
        long ms = (System.nanoTime() - inicio) / 1_000_000;
        assertEquals(22, enviados.size());
        assertTrue(ms < 2_000, "tardó " + ms + " ms");
        var delChat7 = enviados.stream().filter(s -> s.getChatId().equals("7")).toList();
        assertTrue(delChat7.getFirst().getText().startsWith("⛽ <b>Gasolina 95 E5</b>"));
        assertTrue(delChat7.getLast().getText().contains("Gasolina 95 E5</b>\n<i>Por precio"));
    }

    /**
     * Si Telegram responde 429 (demasiadas peticiones) con un tiempo de espera, se espera y se
     * reintenta en lugar de perder la respuesta.
     */
    @Test void reintentaCuandoTelegramPideEsperar() throws Exception {
        var intentos = new java.util.concurrent.atomic.AtomicInteger();
        var respuesta429 = new ObjectMapper().readValue("""
                {"ok":false,"error_code":429,"description":"Too Many Requests","parameters":{"retry_after":1}}""",
                new tools.jackson.core.type.TypeReference<org.telegram.telegrambots.meta.api.objects.ApiResponse<Object>>() {});
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    if (intentos.incrementAndGet() == 1) {
                        throw new org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException("429", respuesta429);
                    }
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""), () -> SIN_CARGADORES, "cheap_bot")
                .consume(mensaje("\"text\":\"/help\""));
        assertEquals(2, intentos.get());
    }

    /**
     * Cuando el Ministerio lleva horas sin responder, el listado indica la antigüedad de los precios.
     */
    @Test void avisaDeLaAntiguedadDeLosDatos() throws Exception {
        var catalogo = Catalogo.leer(new java.io.StringReader("""
                {"Fecha":"10/12/2026 08:00:00","ListaEESSPrecio":[
                  {"Rótulo":"Única","Latitud":"40","Longitud (WGS84)":"-3","Precio Gasoleo A":"1,5"}]}"""));
        var enviados = new ArrayList<SendMessage>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    enviados.add((SendMessage) args[0]);
                    return null;
                });
        var reloj = java.time.Clock.fixed(java.time.Instant.parse("2026-12-10T11:00:00Z"), java.time.ZoneOffset.UTC);
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""), () -> SIN_CARGADORES, "cheap_bot", reloj);
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        // 08:00 en Madrid (UTC+1) son las 07:00 UTC: cuatro horas antes del reloj fijado.
        assertTrue(enviados.getFirst().getText().contains("Precios de hace 4 horas"));
    }

    /**
     * Recorre la parte de coches eléctricos: listado de los tres cargadores más cercanos, filtro de
     * carga rápida (con aviso de radio ampliado), paso entre gasolineras y cargadores con los botones,
     * búsqueda por lugar (con respaldo en las gasolineras si el lugar no tiene cargadores) y mapa.
     */
    @Test void muestraLosCargadoresMasCercanosYPermiteFiltrarCargaRapida() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    enviados.add(args[0]);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var cargadores = CargadoresTest.cargadores();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> new ServicioDatos.Estado<>(cargadores, ""), "cheap_bot");

        bot.consume(mensaje("\"text\":\"/cargadores\""));
        assertTrue(((SendMessage) enviados.getFirst()).getText().contains("<b>Cargadores eléctricos</b>\n<i>Los 3 puntos más cercanos</i>"));
        enviados.clear();
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        var listado = assertInstanceOf(SendMessage.class, enviados.getFirst());
        String texto = listado.getText();
        assertTrue(texto.startsWith("🔌 <b>Cargadores eléctricos"));
        assertTrue(texto.contains("🥇 <b>1. Garaje Lento") && texto.contains("🥉 <b>3. Electrolinera Sur"));
        assertTrue(texto.contains("Búsqueda ampliada hasta 30,02 km"), "el tercero está lejos: se avisa");
        assertTrue(texto.contains("Consulta precios y disponibilidad"));
        var teclado = ((InlineKeyboardMarkup) listado.getReplyMarkup()).getKeyboard();
        assertEquals(6, teclado.size(), "filtro, tres mapas, navegación y gasolineras");
        assertEquals("success", teclado.getFirst().getFirst().getStyle());
        assertTrue(teclado.getLast().stream().allMatch(b -> "danger".equals(b.getStyle())));
        assertTrue(teclado.subList(1, 4).stream().allMatch(f -> f.getFirst().getStyle() == null));
        assertEquals("primary", teclado.get(4).getFirst().getStyle());
        assertEquals("⚡ Solo carga rápida", teclado.getFirst().getFirst().getText());
        assertEquals(3, teclado.getLast().size());
        for (var fila : teclado) {
            for (var boton : fila) assertTrue(boton.getCallbackData().getBytes(StandardCharsets.UTF_8).length <= 64);
        }

        enviados.clear();
        bot.consume(pulsacion(teclado.get(4).getFirst().getCallbackData()));
        var segunda = assertInstanceOf(EditMessageText.class, enviados.getFirst());
        assertTrue(segunda.getText().contains("4. Hub Autovía"));
        assertTrue(segunda.getText().contains("5. Plaza Ávila"));
        assertFalse(segunda.getText().contains("Garaje Lento"));
        assertEquals("carg:B2", segunda.getReplyMarkup().getKeyboard().get(1).getFirst().getCallbackData());
        var ultima = segunda.getReplyMarkup().getKeyboard().get(3);
        assertEquals(1, ultima.size());
        assertEquals("⬅️ Anterior", ultima.getFirst().getText());
        enviados.clear();
        bot.consume(pulsacion(ultima.getLast().getCallbackData()));
        assertEquals(texto, ((EditMessageText) enviados.getFirst()).getText());
        var pulsacion = pulsacion(segunda.getReplyMarkup().getKeyboard().getFirst().getFirst().getCallbackData());
        enviados.clear();
        bot.consume(pulsacion);
        var rapida = assertInstanceOf(EditMessageText.class, enviados.getFirst());
        assertTrue(rapida.getText().startsWith("⚡ <b>Carga rápida"));
        assertTrue(rapida.getText().contains("1. Electrolinera Sur") && rapida.getText().contains("2. Hub Autovía"));
        assertFalse(rapida.getText().contains("Garaje Lento"));
        assertEquals(4, rapida.getReplyMarkup().getKeyboard().size(), "dos mapas sin navegación");
        assertEquals("🔌 Todos los cargadores", rapida.getReplyMarkup().getKeyboard().getFirst().getFirst().getText());
        assertTrue(assertInstanceOf(AnswerCallbackQuery.class, enviados.getLast()).getText().contains("carga rápida"));

        // La preferencia se recuerda: la siguiente ubicación vuelve a buscar carga rápida.
        enviados.clear();
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        assertTrue(((SendMessage) enviados.getFirst()).getText().startsWith("⚡ <b>Carga rápida"));

        // Desde el listado de cargadores se vuelve a las gasolineras con la misma búsqueda.
        pulsacion.getCallbackQuery().setData(rapida.getReplyMarkup().getKeyboard().getLast().getFirst().getCallbackData());
        enviados.clear();
        bot.consume(pulsacion);
        var gasolineras = assertInstanceOf(EditMessageText.class, enviados.getFirst());
        assertTrue(gasolineras.getText().startsWith("⛽ <b>Gasóleo A"));
        var filaElectrica = gasolineras.getReplyMarkup().getKeyboard().getLast();
        assertEquals(java.util.List.of("🔌 Cargadores eléctricos", "⚡ Carga rápida"),
                filaElectrica.stream().map(b -> b.getText()).toList());

        // Por texto: Getafe solo tiene cargadores; San José, solo gasolineras.
        enviados.clear();
        bot.consume(mensaje("\"text\":\"/cargadores Getafe\""));
        var porLugar = ((SendMessage) enviados.getFirst()).getText();
        assertTrue(porLugar.contains("<i>Alrededor de Getafe (Madrid)</i>") && porLugar.contains("1. Electrolinera Sur"));
        enviados.clear();
        bot.consume(mensaje("\"text\":\"san jose\""));
        assertTrue(((SendMessage) enviados.getFirst()).getText().contains("1. Garaje Lento"));
        enviados.clear();
        bot.consume(mensaje("\"text\":\"Lugar inventado\""));
        assertTrue(((SendMessage) enviados.getFirst()).getText().contains("No encuentro ese lugar"));

        enviados.clear();
        bot.consume(pulsacion("carg:B2"));
        var lugar = assertInstanceOf(SendVenue.class, enviados.getLast());
        assertEquals("Hub Autovía", lugar.getTitle());
        assertEquals(40.54, lugar.getLatitude());
    }

    /**
     * Un pueblo sin cargadores se sitúa con sus gasolineras aunque haya otro de nombre parecido que
     * sí tiene: «Abejar» (Soria) no puede llevar a «Béjar» (Salamanca). Se mantiene al cambiar de
     * modo, y una errata se corrige avisando del lugar elegido.
     */
    @Test void unNombreExactoGanaAUnoParecidoDeLaOtraFuente() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    enviados.add(args[0]);
                    return null;
                });
        var catalogo = Catalogo.leer(new java.io.StringReader("""
                {"Fecha":"","ListaEESSPrecio":[{"Rótulo":"Estación","Latitud":"41,80","Longitud (WGS84)":"-2,78",
                  "Municipio":"Abejar","Provincia":"SORIA","C.P.":"42146","Precio Gasoleo A":"1,5"}]}"""));
        var bejar = new CargadoresTest.Sitio("BE", "Cargador de Béjar", "Op", "37700", "Béjar", 40.39, -5.76, "",
                "iec62196T2COMBO,mode4DC,cableMode3,50000");
        var vinuesa = new CargadoresTest.Sitio("VI", "Cargador de Vinuesa", "Op", "42150", "Vinuesa", 41.91, -2.76, "",
                "iec62196T2COMBO,mode4DC,cableMode3,50000");
        for (var sitios : java.util.List.of(new CargadoresTest.Sitio[]{bejar, vinuesa}, new CargadoresTest.Sitio[]{vinuesa, bejar})) {
            var cargadores = CargadoresTest.leer(CargadoresTest.xml("2026-12-11T13:00:00+01:00", sitios));
            var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                    () -> new ServicioDatos.Estado<>(cargadores, ""), "cheap_bot");
            for (String consulta : java.util.List.of("Abejar", "42146")) {
                enviados.clear();
                bot.consume(mensaje("\"text\":\"/cargadores " + consulta + "\""));
                var listado = (SendMessage) enviados.getFirst();
                assertTrue(listado.getText().contains("Abejar (Soria)</i>"), listado.getText());
                assertTrue(listado.getText().contains("1. Cargador de Vinuesa"));
                var teclado = ((InlineKeyboardMarkup) listado.getReplyMarkup()).getKeyboard();
                enviados.clear();
                bot.consume(pulsacion(teclado.getFirst().getFirst().getCallbackData()));
                assertTrue(((EditMessageText) enviados.getFirst()).getText().contains("1. Cargador de Vinuesa"));
            }
            enviados.clear();
            bot.consume(mensaje("\"text\":\"/cargadores vinuessa\""));
            assertTrue(((SendMessage) enviados.getFirst()).getText()
                    .contains("<i>No encuentro «vinuessa». Te muestro los alrededores de Vinuesa (Madrid)</i>"));
        }
    }

    /** Un texto desmesurado se rechaza con claridad: copiado en la respuesta superaría el límite de Telegram. */
    @Test void rechazaUnaBusquedaDemasiadoLarga() throws Exception {
        var enviados = new ArrayList<SendMessage>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    enviados.add((SendMessage) args[0]);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var cargadores = CargadoresTest.cargadores();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> new ServicioDatos.Estado<>(cargadores, ""), "cheap_bot");
        bot.consume(mensaje("\"text\":\"/cargadores " + "-".repeat(3800) + "Madrid\""));
        assertEquals(1, enviados.size());
        assertTrue(enviados.getFirst().getText().contains("demasiado largo"));
        assertTrue(enviados.getFirst().getText().length() < 200);
    }

    /** Si Telegram no acepta la respuesta al botón del mapa, el mapa se envía igualmente. */
    @Test void enviaElMapaAunqueFalleLaRespuestaAlBoton() throws Exception {
        var enviados = new ArrayList<Object>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    if (args[0] instanceof AnswerCallbackQuery) throw new TelegramApiException("query is too old");
                    enviados.add(args[0]);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var cargadores = CargadoresTest.cargadores();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> new ServicioDatos.Estado<>(cargadores, ""), "cheap_bot");
        bot.consume(pulsacion("carg:B2"));
        assertEquals("Hub Autovía", assertInstanceOf(SendVenue.class, enviados.getLast()).getTitle());
    }

    /** Si los cargadores aún no se han descargado, se avisa sin afectar a las gasolineras. */
    @Test void avisaSiLosCargadoresAunNoEstanDisponibles() throws Exception {
        var enviados = new ArrayList<SendMessage>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> {
                    enviados.add((SendMessage) args[0]);
                    return null;
                });
        var catalogo = CatalogoTest.catalogo();
        var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""), () -> SIN_CARGADORES, "cheap_bot");
        bot.consume(mensaje("\"text\":\"/cargarapida 28001\""));
        assertEquals("HTML", enviados.getFirst().getParseMode());
        assertEquals("⏳ <b>Cargadores aún no disponibles</b>\n<i>Descargando cargadores</i>", enviados.getFirst().getText());
        bot.consume(mensaje("\"text\":\"/diesel 05001\""));
        assertTrue(enviados.getLast().getText().contains("1. Lejos"));
    }

    @Test void escapaElTextoExternoEnLosAvisosHtml() throws Exception {
        var enviados = new ArrayList<SendMessage>();
        var cliente = (TelegramClient) Proxy.newProxyInstance(TelegramClient.class.getClassLoader(),
                new Class<?>[]{TelegramClient.class}, (proxy, metodo, args) -> { enviados.add((SendMessage) args[0]); return null; });
        var catalogo = CatalogoTest.catalogo();
        try (var bot = new CheapGasofaBot(cliente, () -> new ServicioDatos.Estado<>(catalogo, ""),
                () -> new ServicioDatos.Estado<>(null, "Datos <pendientes> & revisión"), "cheap_bot")) {
            bot.consume(mensaje("\"text\":\"Lugar <inventado> & desconocido\""));
            assertEquals("HTML", enviados.getFirst().getParseMode());
            assertTrue(enviados.getFirst().getText().contains("<blockquote>Lugar &lt;inventado&gt; &amp; desconocido</blockquote>"));
            bot.consume(mensaje("\"text\":\"/cargadores Madrid\""));
            assertTrue(enviados.getLast().getText().contains("<i>Datos &lt;pendientes&gt; &amp; revisión</i>"));
        }
    }

    /** Pulsación de un botón del usuario 3 sobre un mensaje del chat 3. */
    private Update pulsacion(String datos) throws Exception {
        var callback = new CallbackQuery();
        callback.setId("boton");
        callback.setFrom(User.builder().id(3L).firstName("Ana").isBot(false).build());
        callback.setMessage(mensaje("\"text\":\"listado\"").getMessage());
        callback.setData(datos);
        var update = new Update();
        update.setCallbackQuery(callback);
        return update;
    }

    /**
     * Deserializa un mensaje mínimo de chat privado con la misma estructura que recibe el consumidor
     * desde Telegram.
     */
    private Update mensaje(String contenido) throws Exception {
        return mensaje("private", contenido);
    }

    /**
     * Igual que {@link #mensaje(String)}, indicando el tipo de chat (private, group, supergroup).
     */
    private Update mensaje(String tipoChat, String contenido) throws Exception {
        return mensaje(tipoChat, 3, contenido);
    }

    /**
     * Igual que {@link #mensaje(String, String)}, indicando también el identificador del chat (y del
     * usuario, que coincide en los chats privados).
     */
    private Update mensaje(String tipoChat, long chat, String contenido) throws Exception {
        String json = """
                {"update_id":1,"message":{"message_id":2,"date":1795170000,"chat":{"id":%d,"type":"%s"},
                 "from":{"id":%d,"is_bot":false,"first_name":"Ana"},%s}}
                """.formatted(chat, tipoChat, chat, contenido);
        return new ObjectMapper().readValue(json, Update.class);
    }
}
