package gasofa.bot;

import java.util.Collection;
import java.util.function.ToDoubleFunction;

/**
 * Utilidades geográficas compartidas por gasolineras y puntos de recarga: validación de
 * coordenadas, distancia sobre la superficie terrestre y centro de un grupo de puntos.
 *
 * @author Moisés Pita Merino
 */
final class Geo {
    /** Radio medio terrestre en kilómetros (IUGG). */
    private static final double RADIO_TIERRA_KM = 6371.0088;

    /**
     * Posición en grados decimales (WGS84).
     */
    record Coordenadas(double latitud, double longitud) {}

    private Geo() {}

    /** Indica si latitud y longitud están dentro de sus rangos; descarta también NaN. */
    static boolean validas(double latitud, double longitud) {
        return Math.abs(latitud) <= 90 && Math.abs(longitud) <= 180;
    }

    /**
     * Calcula la distancia de círculo máximo con la fórmula de Haversine.
     * @return distancia en kilómetros entre los dos puntos
     */
    static double distanciaKm(double lat1, double lon1, double lat2, double lon2) {
        double senoLat = Math.sin(Math.toRadians(lat2 - lat1) / 2);
        double senoLon = Math.sin(Math.toRadians(lon2 - lon1) / 2);
        double a = senoLat * senoLat + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * senoLon * senoLon;
        return RADIO_TIERRA_KM * 2 * Math.asin(Math.sqrt(Math.clamp(a, 0, 1)));
    }

    /**
     * Calcula el centro de un grupo de elementos, como los de un municipio o un código postal. Usa la
     * mediana de cada coordenada y no la media: las fuentes traen algún sitio con las coordenadas
     * equivocadas, y uno solo bastaría para alejar la media decenas de kilómetros.
     * @return centro del grupo, o null si está vacío
     */
    static <T> Coordenadas centro(Collection<T> elementos, ToDoubleFunction<T> latitud, ToDoubleFunction<T> longitud) {
        if (elementos.isEmpty()) return null;
        return new Coordenadas(mediana(elementos, latitud), mediana(elementos, longitud));
    }

    private static <T> double mediana(Collection<T> elementos, ToDoubleFunction<T> valor) {
        double[] valores = elementos.stream().mapToDouble(valor).sorted().toArray();
        int mitad = valores.length / 2;
        return valores.length % 2 == 1 ? valores[mitad] : (valores[mitad - 1] + valores[mitad]) / 2;
    }
}
