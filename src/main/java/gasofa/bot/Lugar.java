package gasofa.bot;

import java.util.*;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Lugar reconocido a partir de un texto del usuario, para buscar cargadores a su alrededor.
 *
 * @param nombre nombre para mostrar, precedido del código postal si se buscó por él
 * @param provincia provincia, o vacío si no consta
 * @param centro centro estimado a partir de los cargadores o gasolineras del lugar
 * @param exacto si el texto coincide con el nombre; false si se ha supuesto una errata o un nombre incompleto
 * @author Moisés Pita Merino
 */
record Lugar(String nombre, String provincia, Geo.Coordenadas centro, boolean exacto) {

    /** Recupera el centro del lugar elegido sin volver a resolver los nombres ambiguos. */
    static Lugar seleccionado(Toponimos.Opcion opcion, Cargadores cargadores, Catalogo catalogo, boolean exacto) {
        var estaciones = catalogo == null ? List.<Gasolinera>of() : catalogo.toponimos.grupo(opcion);
        var puntos = cargadores == null ? List.<PuntoRecarga>of() : cargadores.toponimos.grupo(opcion);
        if (estaciones.isEmpty() && puntos.isEmpty()) return null;
        var centro = estaciones.isEmpty()
                ? Geo.centro(puntos, PuntoRecarga::latitud, PuntoRecarga::longitud)
                : Geo.centro(estaciones, Gasolinera::latitud, Gasolinera::longitud);
        return new Lugar(opcion.nombre(), opcion.provincia(), centro, exacto);
    }

    /**
     * Busca el lugar en las dos fuentes. La calidad de la coincidencia manda sobre la fuente: primero
     * los municipios y códigos postales, después las localidades, los nombres sin artículo («Coruña»)
     * y solo al final los parecidos. Así un pueblo sin cargadores no se confunde con otro de nombre
     * similar que sí tiene («Abejar», en Soria, con «Béjar», en Salamanca).
     *
     * <p>A igual calidad se prefieren las gasolineras: la fuente de puntos de recarga asigna algunos a
     * un municipio equivocado (varios de «Cercedilla» están en Fuenlabrada).
     * @param cargadores puntos de recarga, o null si no están disponibles
     * @param catalogo gasolineras, o null si no están disponibles
     * @return lugar encontrado, o null si ninguna fuente lo reconoce
     */
    static Lugar resolver(String consulta, Cargadores cargadores, Catalogo catalogo) {
        for (var nivel : IndiceLugares.Nivel.values()) {
            var lugar = catalogo == null ? null : catalogo.lugar(consulta, nivel);
            if (lugar == null && cargadores != null) lugar = cargadores.lugar(consulta, nivel);
            if (lugar != null) return lugar;
        }
        return null;
    }

    /**
     * Sitúa un grupo de elementos del mismo lugar. Si hay homónimos en varias provincias se queda con
     * la que tiene más elementos: el centro de todos caería en un punto intermedio sin sentido.
     * @param nombre nombre del lugar a partir de uno de sus elementos
     * @return lugar, o null si el grupo está vacío
     */
    static <T> Lugar de(Collection<T> grupo, boolean exacto, Function<T, String> nombre, Function<T, String> provincia,
                        ToDoubleFunction<T> latitud, ToDoubleFunction<T> longitud) {
        var porProvincia = new TreeMap<String, List<T>>();
        for (var e : grupo) porProvincia.computeIfAbsent(provincia.apply(e), p -> new ArrayList<>()).add(e);
        List<T> mayor = List.of();
        for (var elementos : porProvincia.values()) if (elementos.size() > mayor.size()) mayor = elementos;
        if (mayor.isEmpty()) return null;
        var primero = mayor.getFirst();
        return new Lugar(nombre.apply(primero), IndiceLugares.legible(Cargadores.capitalizar(provincia.apply(primero))),
                Geo.centro(mayor, latitud, longitud), exacto);
    }

    /** Nombre con la provincia entre paréntesis, salvo que se llamen igual: «Abejar (Soria)», «28051 Madrid». */
    String descripcion() {
        return provincia.isBlank() || nombre.equals(provincia) || nombre.endsWith(" " + provincia)
                ? nombre : nombre + " (" + provincia + ")";
    }

    /**
     * Indica si el lugar corrige lo que se escribió («Sevila» → «Sevilla»), para avisar al usuario. No
     * lo es completar un nombre («Vitoria» → «Vitoria-Gasteiz»).
     */
    boolean corrige(String consulta) {
        return !exacto && !IndiceLugares.normalizar(nombre).contains(IndiceLugares.normalizar(consulta));
    }
}
