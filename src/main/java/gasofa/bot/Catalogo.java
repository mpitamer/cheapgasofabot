package gasofa.bot;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Catálogo inmutable con las estaciones de una descarga del Ministerio. Construye sus índices una
 * sola vez y responde, hasta la siguiente actualización, a tres tipos de consulta: por identificador
 * (botones de mapa), por lugar (texto o código postal) y por cercanía (ubicación compartida).
 *
 * @author Moisés Pita Merino
 */
final class Catalogo {
    /** Radios de búsqueda crecientes, en kilómetros, que se prueban hasta reunir tres estaciones. */
    private static final double[] RADIOS_KM = {2.5, 5, 10, 20, 50};
    /** Grados de latitud que abarcan, con margen, el radio máximo (1° ≈ 111 km). */
    private static final double MARGEN_GRADOS = 0.46;
    /** Número máximo de estaciones que se muestran en cada listado. */
    private static final int MAX_RESULTADOS = 3;

    // Expresiones precompiladas: se usan miles de veces al indexar cada catálogo.
    private static final Pattern DIACRITICOS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARADORES = Pattern.compile("[\\s-]+");
    private static final Pattern ID_OFICIAL = Pattern.compile("[0-9]{1,20}");
    private static final Pattern SOLO_DIGITOS = Pattern.compile("\\d+");

    private final List<Gasolinera> estaciones;
    /** Índice por identificador, para resolver los botones «Obtener ubicación». */
    private final Map<String, Gasolinera> porId = new HashMap<>();
    /** Índice por localidad, municipio (normalizados) y código postal. */
    private final Map<String, List<Gasolinera>> lugares = new HashMap<>();
    /** Fecha de publicación de los precios tal como la indica el Ministerio; puede estar vacía. */
    final String fecha;
    /** Momento de publicación interpretado a partir de {@link #fecha}; null si no tiene el formato esperado. */
    final Instant publicado;
    /** Formato de la fecha del Ministerio, en hora peninsular española. */
    private static final DateTimeFormatter FORMATO_FECHA =
            DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm:ss").withZone(ZoneId.of("Europe/Madrid"));

    /**
     * Agrupa cada estación por municipio, localidad y código postal. Las claves coincidentes de una
     * misma estación se indexan una sola vez.
     */
    private Catalogo(List<Gasolinera> estaciones, String fecha) {
        this.estaciones = List.copyOf(estaciones);
        this.fecha = fecha;
        this.publicado = interpretarFecha(fecha);
        for (var g : estaciones) {
            porId.put(g.id(), g);
            var claves = new HashSet<>(List.of(normalizar(g.localidad()), normalizar(g.municipio()), g.cp()));
            claves.remove("");
            for (var clave : claves) {
                lugares.computeIfAbsent(clave, k -> new ArrayList<>()).add(g);
            }
        }
    }

    /**
     * Interpreta el JSON del Ministerio. Descarta coordenadas inválidas y precios no positivos o
     * ilegibles. Si falta el identificador oficial, deriva uno de la posición, el rótulo y la
     * dirección.
     * @param reader lector del documento; el llamador se encarga de cerrarlo
     * @return catálogo con al menos una estación válida
     * @throws IOException si el documento no puede interpretarse como catálogo o carece de estaciones utilizables
     */
    static Catalogo leer(Reader reader) throws IOException {
        // Lectura en flujo: solo se materializa en memoria una estación cada vez, no el documento
        // completo (más de 12 MB), lo que reduce mucho el pico de memoria en cada actualización.
        var json = new JsonReader(reader);
        try {
            String fecha = "";
            List<Gasolinera> estaciones = null;
            json.beginObject();
            while (json.hasNext()) {
                switch (json.nextName()) {
                    case "Fecha" -> fecha = texto(JsonParser.parseReader(json));
                    case "ListaEESSPrecio" -> {
                        estaciones = new ArrayList<>();
                        json.beginArray();
                        while (json.hasNext()) {
                            var fila = JsonParser.parseReader(json);
                            if (fila.isJsonObject()) {
                                var g = gasolinera(fila.getAsJsonObject());
                                if (g != null) estaciones.add(g);
                            }
                        }
                        json.endArray();
                    }
                    default -> json.skipValue();
                }
            }
            json.endObject();
            if (estaciones == null) throw new IOException("Falta ListaEESSPrecio");
            if (estaciones.isEmpty()) throw new IOException("Catálogo sin estaciones válidas");
            return new Catalogo(estaciones, fecha);
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException("Formato de catálogo incorrecto", e);
        }
    }

    /**
     * Convierte una fila del Ministerio en estación. Descarta la fila (devuelve null) si sus
     * coordenadas no son válidas o no tiene ningún precio utilizable.
     */
    private static Gasolinera gasolinera(JsonObject obj) {
        double lat = coordenada(obj, "Latitud");
        double lon = coordenada(obj, "Longitud (WGS84)");
        if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)) return null; // también descarta NaN
        var precios = new EnumMap<Combustible, BigDecimal>(Combustible.class);
        for (var tipo : Combustible.values()) {
            String valor = campo(obj, tipo.campo);
            if (valor.isEmpty()) continue;
            try {
                var precio = new BigDecimal(valor.replace(',', '.'));
                if (precio.signum() > 0) precios.put(tipo, precio);
            } catch (NumberFormatException ignored) {
                // Un precio incorrecto no invalida los demás carburantes de esta estación.
            }
        }
        if (precios.isEmpty()) return null;
        String rotulo = campo(obj, "Rótulo");
        String direccion = campo(obj, "Dirección");
        String id = campo(obj, "IDEESS");
        if (!ID_OFICIAL.matcher(id).matches()) {
            String referencia = lat + "|" + lon + "|" + rotulo + "|" + direccion;
            id = UUID.nameUUIDFromBytes(referencia.getBytes(StandardCharsets.UTF_8)).toString();
        }
        return new Gasolinera(id, rotulo, direccion, campo(obj, "Localidad"), campo(obj, "Municipio"),
                campo(obj, "Provincia"), campo(obj, "C.P."), campo(obj, "Horario"), lat, lon, precios);
    }

    private static Instant interpretarFecha(String fecha) {
        try {
            return Instant.from(FORMATO_FECHA.parse(fecha));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** Número de estaciones válidas, para detectar descargas incompletas. */
    int tamano() {
        return estaciones.size();
    }

    /**
     * Lee un valor escalar como texto y devuelve una cadena vacía para campos ausentes o compuestos.
     */
    private static String campo(JsonObject obj, String clave) {
        return texto(obj.get(clave));
    }

    private static String texto(JsonElement valor) {
        return valor != null && valor.isJsonPrimitive() ? valor.getAsString().strip() : "";
    }

    /**
     * Acepta coma o punto decimal. Devuelve NaN cuando el valor no puede convertirse.
     */
    private static double coordenada(JsonObject obj, String clave) {
        try {
            return Double.parseDouble(campo(obj, clave).replace(',', '.'));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /**
     * Unifica mayúsculas, diacríticos, guiones y espacios para usar la misma clave al indexar y
     * buscar.
     */
    private static String normalizar(String texto) {
        String sinTildes = DIACRITICOS.matcher(Normalizer.normalize(texto, Normalizer.Form.NFD)).replaceAll("");
        return SEPARADORES.matcher(sinTildes.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    /**
     * Asocia la estación con la distancia al usuario. En consultas por nombre o código postal la
     * distancia es NaN.
     */
    record Resultado(Gasolinera estacion, double distanciaKm) {}

    /**
     * Resuelve el identificador guardado en un botón de mapa. Devuelve null si ya no aparece en el
     * catálogo actual.
     */
    Gasolinera estacion(String id) {
        return porId.get(id);
    }

    /**
     * Busca por localidad, municipio o código postal. Prioriza la clave exacta; si no existe, admite
     * el comienzo de un nombre compuesto («san» encuentra «san jose») y una errata en nombres de cinco
     * o más letras. Los códigos postales conservan sus ceros iniciales y exigen coincidencia exacta.
     * @param consulta texto escrito por el usuario
     * @param tipo carburante cuyo precio se compara
     * @return hasta tres estaciones ordenadas por precio, con distancia NaN
     */
    List<Resultado> porLugar(String consulta, Combustible tipo) {
        String clave = normalizar(consulta);
        Collection<Gasolinera> candidatas = lugares.get(clave);
        if (candidatas == null) {
            if (clave.length() < 3 || SOLO_DIGITOS.matcher(clave).matches()) return List.of();
            String prefijo = clave + " ";
            boolean admiteErrata = clave.length() >= 5;
            var coincidencias = new LinkedHashSet<Gasolinera>();
            lugares.forEach((nombre, grupo) -> {
                if (nombre.startsWith(prefijo) || (admiteErrata && aUnaEdicion(clave, nombre))) {
                    coincidencias.addAll(grupo);
                }
            });
            candidatas = coincidencias;
        }
        var resultados = new ArrayList<Resultado>(candidatas.size());
        for (var g : candidatas) resultados.add(new Resultado(g, Double.NaN));
        return masBaratas(resultados, tipo);
    }

    /**
     * Indica si dos textos difieren como mucho en una inserción, eliminación o sustitución (distancia
     * de Levenshtein ≤ 1), recorriéndolos una sola vez.
     */
    private static boolean aUnaEdicion(String a, String b) {
        if (a.length() > b.length()) return aUnaEdicion(b, a);
        if (b.length() - a.length() > 1) return false;
        int i = 0;
        int j = 0;
        boolean corregido = false;
        while (i < a.length() && j < b.length()) {
            if (a.charAt(i) == b.charAt(j)) {
                i++;
            } else {
                if (corregido) return false;
                corregido = true;
                if (a.length() == b.length()) i++;
            }
            j++;
        }
        return !corregido || j == b.length();
    }

    /**
     * Busca alrededor de una ubicación. Elige el primer radio de {@link #RADIOS_KM} que reúne al menos
     * tres estaciones con ese carburante (o el máximo si no se alcanzan) y compara precios dentro de él.
     * Antes de calcular distancias descarta, con una comparación barata de grados, las estaciones
     * claramente fuera del radio máximo.
     * @param lat latitud del usuario en grados
     * @param lon longitud del usuario en grados
     * @param tipo carburante cuyo precio se compara
     * @return hasta tres estaciones ordenadas por precio y, en caso de empate, por distancia
     */
    List<Resultado> cercanas(double lat, double lon, Combustible tipo) {
        var resultados = new ArrayList<Resultado>();
        var porRadio = new int[RADIOS_KM.length];
        // Un grado de longitud mide menos cuanto más cerca del polo; se usa la latitud más alta posible.
        double cosLat = Math.cos(Math.toRadians(Math.min(90, Math.abs(lat) + MARGEN_GRADOS)));
        double margenLon = cosLat > 1e-6 ? MARGEN_GRADOS / cosLat : 360;
        for (var g : estaciones) {
            if (!g.precios().containsKey(tipo) || Math.abs(g.latitud() - lat) > MARGEN_GRADOS) continue;
            double difLon = Math.abs(g.longitud() - lon);
            if (Math.min(difLon, 360 - difLon) > margenLon) continue;
            double distancia = g.distanciaKm(lat, lon);
            int radio = 0;
            while (radio < RADIOS_KM.length && distancia > RADIOS_KM[radio]) radio++;
            if (radio == RADIOS_KM.length) continue;
            porRadio[radio]++;
            resultados.add(new Resultado(g, distancia));
        }
        int total = 0;
        for (int i = 0; i < porRadio.length; i++) {
            total += porRadio[i];
            if (total >= MAX_RESULTADOS) {
                double limite = RADIOS_KM[i];
                resultados.removeIf(r -> r.distanciaKm() > limite);
                break;
            }
        }
        return masBaratas(resultados, tipo);
    }

    /**
     * Descarta estaciones sin precio del carburante y se queda con las {@value #MAX_RESULTADOS} más
     * baratas. Desempata por distancia, nombre e identificador para obtener un orden reproducible.
     */
    private static List<Resultado> masBaratas(List<Resultado> resultados, Combustible tipo) {
        return resultados.stream().filter(r -> r.estacion().precios().containsKey(tipo))
                .sorted(Comparator.comparing((Resultado r) -> r.estacion().precios().get(tipo))
                        .thenComparingDouble(Resultado::distanciaKm)
                        .thenComparing(r -> r.estacion().nombre()).thenComparing(r -> r.estacion().id()))
                .limit(MAX_RESULTADOS).toList();
    }
}
