package gasofa.bot;

import tools.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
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
        var bot = new CheapGasofaBot(cliente, () -> new ServicioPrecios.Estado(catalogo, "Últimos datos guardados"), "cheap_bot");
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        assertEquals(1, enviados.size());
        var menu = assertInstanceOf(SendMessage.class, enviados.getFirst());
        assertEquals("HTML", menu.getParseMode());
        assertTrue(menu.getText().contains(" € por litro</b>"));
        assertFalse(menu.getText().contains("/l"));
        assertTrue(menu.getText().contains("Últimos datos guardados"));
        assertTrue(menu.getText().contains("🥇 <b>1. Diagonal"));
        assertTrue(menu.getText().contains("(+0,10 €)"), "muestra cuánto más cuesta que la más barata");
        var teclado = ((InlineKeyboardMarkup) menu.getReplyMarkup()).getKeyboard();
        assertEquals(4, teclado.size());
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
        assertEquals(3, filas.size());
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
        var bot = new CheapGasofaBot(cliente, () -> new ServicioPrecios.Estado(catalogo, ""), "cheap_bot");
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
        var bot = new CheapGasofaBot(cliente, () -> new ServicioPrecios.Estado(catalogo, ""), "cheap_bot");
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
        assertTrue(delChat7.getFirst().getText().startsWith("⛽ Buscaré Gasolina 95"));
        assertTrue(delChat7.getLast().getText().contains("Gasolina 95 E5 · Opciones"));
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
        new CheapGasofaBot(cliente, () -> new ServicioPrecios.Estado(catalogo, ""), "cheap_bot")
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
        var bot = new CheapGasofaBot(cliente, () -> new ServicioPrecios.Estado(catalogo, ""), "cheap_bot", reloj);
        bot.consume(mensaje("\"location\":{\"latitude\":40,\"longitude\":-3}"));
        // 08:00 en Madrid (UTC+1) son las 07:00 UTC: cuatro horas antes del reloj fijado.
        assertTrue(enviados.getFirst().getText().contains("Precios de hace 4 horas"));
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
