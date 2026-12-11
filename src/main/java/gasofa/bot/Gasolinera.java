package gasofa.bot;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Estación del catálogo con coordenadas en grados y precios en euros por litro. La ausencia de un
 * carburante en el mapa indica que la estación carece de precio válido para él.
 *
 * @author Moisés Pita Merino
 */
record Gasolinera(String id, String nombre, String direccion, String localidad, String municipio,
                  String provincia, String cp, String horario, double latitud, double longitud,
                  Map<Combustible, BigDecimal> precios) {
    /**
     * Copia el mapa de precios para que los cambios del lector del catálogo no afecten a la estación.
     */
    Gasolinera {
        precios = Map.copyOf(precios);
    }

    /**
     * Calcula la distancia de círculo máximo hasta un origen (ver {@link Geo#distanciaKm}).
     * @param lat latitud del origen en grados
     * @param lon longitud del origen en grados
     * @return distancia en kilómetros sobre la superficie terrestre
     */
    double distanciaKm(double lat, double lon) {
        return Geo.distanciaKm(lat, lon, latitud, longitud);
    }
}
