package gasofa.bot;

import java.util.List;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

/** Ayuda de Telegram. Cada tema sustituye al anterior en el mismo mensaje. */
enum Ayuda {
    INICIO("‹ Volver a la guía", """
            <b>⛽ CheapGasofaBot</b>
            <i>Gasolineras baratas y cargadores cercanos</i>

            🎙️ <b>Busca por voz</b>
            En el chat privado, envía una nota de hasta <b>30 segundos</b>.
            <blockquote><i>«Gasolina 95 en Madrid»</i></blockquote>

            ✍️ <b>Por texto</b> · Escribe un lugar o código postal.
            📍 <b>Cerca de ti</b> · Pulsa 📎 y comparte tu ubicación.

            <i>Elige una guía o vuelve cuando quieras con /help</i>"""),
    VOZ("🎙️ Cómo buscar por voz", """
            <b>🎙️ Voz y texto</b>

            En el chat privado, mantén pulsado el <b>micrófono</b> y habla con naturalidad. Hasta 30 segundos y 2 MiB por nota.

            <b>Prueba a decir o escribir</b>
            <blockquote>⛽ <i>Diésel en Sevilla</i>
            ⚡ <i>Carga rápida en Zaragoza</i>
            📍 <i>Buitrago del Lozoya</i></blockquote>

            Si solo dices el lugar, mantengo tu último modo. Si hay dudas, elige con los botones o escribe el código postal."""),
    GASOLINERAS("⛽ Gasolineras", """
            <b>⛽ Compara precios por litro</b>

            <b>Elige carburante</b>
            /diesel · Gasóleo A <i>(inicial)</i>
            /gasolina95 · Gasolina 95
            /gasolina98 · Gasolina 98
            <i>Ejemplo</i> · <code>/gasolina95 28013</code>

            📍 <b>Con tu ubicación</b> busco a 2,5 km en línea recta. Si faltan opciones, amplío a 5, 10, 20 y 50 km.

            🏆 <b>Hasta tres por página</b>, por precio. La diferencia en euros se calcula respecto a la más barata de esa página."""),
    CARGADORES("🔌 Cargadores", """
            <b>🔌 Cargadores por distancia</b>

            /cargadores · Todos los puntos
            /cargarapida · Solo los de <b>50 kW o más</b>
            <i>Ejemplo</i> · <code>/cargarapida Zaragoza</code>

            ⚡ Consulta potencia, conectores, operador, horario y pago.

            <b>●●● Margen alto</b>
            El margen valora el número de puntos, el pago con tarjeta, la apertura 24 h y la fecha del registro.

            <i>Sin precios ni disponibilidad en tiempo real.</i>"""),
    RESULTADOS("🗺️ Cómo leer los resultados", """
            <b>🗺️ Explora los resultados</b>

            📍 <b>Obtener ubicación</b> · Recibe el mapa de la opción numerada.
            🔄 <b>Cambia de modo</b> · Conserva el lugar y vuelve a la primera página.

            <b>Más opciones</b>
            ➡️ <b>Ver más</b> · Hasta tres nuevas.
            ⬅️ <b>Anterior</b> · Retrocede una página.
            ⏮️ <b>Inicio</b> · Aparece desde la tercera página.

            <b>Ver alrededores</b> busca más gasolineras hasta 50 km del centro estimado de la zona.""");

    final String texto;
    private final String etiqueta;

    /** Asocia el título del botón con el contenido HTML de la sección. */
    Ayuda(String etiqueta, String texto) {
        this.etiqueta = etiqueta;
        this.texto = texto;
    }

    /** Identifica la sección por su nombre estable, independientemente de la etiqueta. */
    private InlineKeyboardButton boton() {
        var boton = InlineKeyboardButton.builder().text(etiqueta).callbackData("ayuda:" + name());
        switch (this) {
            case GASOLINERAS -> boton.style(Formato.BOTON_COMBUSTIBLE);
            case CARGADORES -> boton.style(Formato.BOTON_RECARGA);
            case VOZ, INICIO -> boton.style(Formato.BOTON_NAVEGACION);
            case RESULTADOS -> { /* Fondo del tema, como los botones de mapa. */ }
        }
        return boton.build();
    }

    /** Muestra los temas en la portada y un único botón de vuelta dentro de cada tema. */
    InlineKeyboardMarkup teclado() {
        var filas = this == INICIO
                ? List.of(new InlineKeyboardRow(VOZ.boton()),
                          new InlineKeyboardRow(GASOLINERAS.boton(), CARGADORES.boton()),
                          new InlineKeyboardRow(RESULTADOS.boton()))
                : List.of(new InlineKeyboardRow(INICIO.boton()));
        return InlineKeyboardMarkup.builder().keyboard(filas).build();
    }
}
