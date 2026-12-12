package gasofa.bot;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Ubicación de recarga eléctrica de acceso público («electrolinera»): un sitio con uno o varios
 * puntos de carga, cada uno con sus conectores. Los códigos de conector, pago, tipo de sitio y
 * servicios se guardan tal como los publica la fuente (DATEX II) y se traducen al mostrarlos en
 * {@link Formato}.
 *
 * @param id identificador del sitio en la fuente
 * @param nombre nombre del sitio
 * @param operador empresa que lo gestiona
 * @param direccion dirección postal, sin municipio
 * @param municipio municipio
 * @param provincia provincia
 * @param cp código postal de cinco cifras (o vacío)
 * @param horario horario resumido («24 h todos los días», «L-V 09:00-21:30 · S-D cerrado»), o
 *                vacío si no está informado
 * @param latitud latitud en grados
 * @param longitud longitud en grados
 * @param puntos número de puntos de carga (vehículos que pueden cargar a la vez)
 * @param puntosRapidos cuántos de ellos tienen algún conector de carga rápida
 * @param conectores conectores de todos los puntos del sitio
 * @param pagos formas de identificación y pago (apps, rfid, creditCard…)
 * @param tipoSitio tipo de emplazamiento (openSpace, onstreet, inBuilding…), o vacío
 * @param servicios servicios cercanos o instalaciones asociadas (cafe, restaurant, parkingSite…)
 * @param potenciaMaxKw potencia máxima de cualquiera de sus conectores, en kW
 * @param actualizado última actualización del registro por el operador, o null si no consta
 * @param registroReciente si esa actualización entra en el plazo de {@link Margen#REGISTRO_RECIENTE}
 *                         respecto a la publicación del conjunto
 * @author Moisés Pita Merino
 */
record PuntoRecarga(String id, String nombre, String operador, String direccion, String municipio,
                    String provincia, String cp, String horario, double latitud, double longitud,
                    int puntos, int puntosRapidos, List<Conector> conectores, Set<String> pagos, String tipoSitio,
                    List<String> servicios, double potenciaMaxKw, Instant actualizado, boolean registroReciente) {

    /**
     * Conector de un punto de carga.
     * @param tipo código del conector (iec62196T2, iec62196T2COMBO, chademo…)
     * @param continua true si carga en corriente continua (modo 4), la propia de la carga rápida
     * @param conCable true si el cable está instalado en el punto; false si es una toma y el
     *                 conductor debe llevar su propio cable
     * @param potenciaKw potencia máxima del conector en kW
     */
    record Conector(String tipo, boolean continua, boolean conCable, double potenciaKw) {}

    /**
     * Copia las colecciones para que el punto sea inmutable y seguro entre hilos. Las formas de pago
     * conservan el orden de la fuente, para que la ficha sea estable.
     */
    PuntoRecarga {
        conectores = List.copyOf(conectores);
        pagos = Collections.unmodifiableSet(new LinkedHashSet<>(pagos));
        servicios = List.copyOf(servicios);
    }

    /**
     * Margen del punto según lo que se busca: en carga rápida solo cuentan los puntos rápidos, porque
     * uno lento no es alternativa si el rápido está ocupado o averiado.
     */
    Margen margen(Recarga modo) {
        return Margen.de(modo == Recarga.RAPIDA ? puntosRapidos : puntos,
                pagos.contains("creditCard") || pagos.contains("debitCard"),
                horario.equals(Cargadores.ABIERTO_SIEMPRE), registroReciente);
    }

    /** Distancia de círculo máximo hasta un origen, en kilómetros. */
    double distanciaKm(double lat, double lon) {
        return Geo.distanciaKm(lat, lon, latitud, longitud);
    }
}
