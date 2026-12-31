package gasofa.bot;

import java.time.Duration;

/**
 * Margen de un punto de recarga: cuánto se puede confiar en encontrar una forma de cargar al
 * llegar, según los datos oficiales. No mide la fiabilidad real (los datos públicos no incluyen
 * averías ni disponibilidad en tiempo real); resume las señales que reducen el riesgo de un viaje en
 * balde:
 * <ul>
 *   <li><b>Puntos de carga</b> (la señal de más peso): con varios, una avería o un coche cargando no
 *       te dejan sin opción. 2 o 3 puntos suman 1; 4 o más suman 2. En una búsqueda de
 *       carga rápida solo cuentan los puntos rápidos.</li>
 *   <li><b>Pago con tarjeta bancaria</b>: se puede cargar sin app ni registro previo. Suma 1.</li>
 *   <li><b>Abierto 24 h todos los días</b>: no depende de la hora de llegada. Suma 1.</li>
 *   <li><b>Registro actualizado</b> en los últimos {@value #MESES_REGISTRO_RECIENTE} meses: un
 *       registro que el operador no toca desde hace años es menos fiable (aunque uno reciente no
 *       implica que alguien haya revisado el cargador). Suma 1.</li>
 * </ul>
 * Con 3 puntos o más el margen es alto, con 2 es medio y con menos, bajo.
 *
 * @author Moisés Pita Merino
 */
enum Margen {
    BAJO("●○○", "Margen bajo"),
    MEDIO("●●○", "Margen medio"),
    ALTO("●●●", "Margen alto");

    /** Antigüedad máxima, en meses, de un registro que se considera reciente. */
    static final int MESES_REGISTRO_RECIENTE = 24;
    /** {@link #MESES_REGISTRO_RECIENTE} expresado como duración (meses de 30 días). */
    static final Duration REGISTRO_RECIENTE = Duration.ofDays(30L * MESES_REGISTRO_RECIENTE);

    /** Indicador visual de tres posiciones, legible sin colores ni emojis. */
    final String puntos;
    /** Texto que acompaña al indicador. */
    final String etiqueta;

    /** Asocia el indicador visual con su descripción para la ficha de recarga. */
    Margen(String puntos, String etiqueta) {
        this.puntos = puntos;
        this.etiqueta = etiqueta;
    }

    /**
     * Calcula el margen a partir de las señales oficiales.
     * @param puntosDeCarga vehículos que pueden cargar a la vez en el modo buscado
     * @param pagoConTarjeta si admite tarjeta bancaria
     * @param abierto24h si abre las 24 horas todos los días
     * @param registroReciente si el operador ha actualizado el registro hace poco
     */
    static Margen de(int puntosDeCarga, boolean pagoConTarjeta, boolean abierto24h, boolean registroReciente) {
        int total = (puntosDeCarga >= 4 ? 2 : puntosDeCarga >= 2 ? 1 : 0)
                + (pagoConTarjeta ? 1 : 0) + (abierto24h ? 1 : 0) + (registroReciente ? 1 : 0);
        return total >= 3 ? ALTO : total == 2 ? MEDIO : BAJO;
    }
}
