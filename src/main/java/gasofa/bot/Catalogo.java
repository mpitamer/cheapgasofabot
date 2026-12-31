package gasofa.bot;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Catálogo inmutable con las gasolineras y sus precios de una descarga del Ministerio. Construye sus
 * índices una sola vez y responde, hasta la siguiente actualización, a tres tipos de consulta: por
 * identificador (botones de mapa), por lugar (texto o código postal) y por cercanía (ubicación
 * compartida). Al ser inmutable, lo pueden consultar muchos usuarios a la vez sin sincronización.
 *
 * @author Moisés Pita Merino
 */
final class Catalogo implements ServicioDatos.Datos {
    /** Radios de búsqueda crecientes, en kilómetros, que se prueban hasta reunir tres estaciones. */
    private static final double[] RADIOS_KM = {2.5, 5, 10, 20, 50};
    /** Grados de latitud que abarcan, con margen, el radio máximo (1° ≈ 111 km). */
    private static final double MARGEN_GRADOS = 0.46;
    /** Número máximo de estaciones que se muestran en cada listado. */
    static final int MAX_RESULTADOS = 3;

    /** Identificador oficial de estación (IDEESS); si falta o no es numérico se deriva uno estable. */
    private static final Pattern ID_OFICIAL = Pattern.compile("[0-9]{1,20}");

    private final List<Gasolinera> estaciones;
    /** Índice por identificador, para resolver los botones «Obtener ubicación». */
    private final Map<String, Gasolinera> porId = new HashMap<>();
    /** Índice por localidad, municipio y código postal. */
    private final IndiceLugares<Gasolinera> lugares = new IndiceLugares<>();
    final Toponimos<Gasolinera> toponimos = new Toponimos<>();
    /** Fecha de publicación de los precios tal como la indica el Ministerio; puede estar vacía. */
    final String fecha;
    /** Momento de publicación interpretado a partir de {@link #fecha}; null si no tiene el formato esperado. */
    private final Instant publicado;
    /** Formato de la fecha del Ministerio, en hora peninsular española. */
    private static final DateTimeFormatter FORMATO_FECHA =
            DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm:ss")
                    .withResolverStyle(ResolverStyle.STRICT).withZone(ZoneId.of("Europe/Madrid"));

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
            lugares.anadir(g, g.localidad(), g.municipio(), g.cp());
            toponimos.anadir(g, g.provincia(), g.municipio(), g.localidad());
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
            String resultado = "";
            int filas = 0;
            List<Gasolinera> estaciones = null;
            json.beginObject();
            while (json.hasNext()) {
                switch (json.nextName()) {
                    case "Fecha" -> fecha = texto(JsonParser.parseReader(json));
                    case "ResultadoConsulta" -> resultado = texto(JsonParser.parseReader(json));
                    case "ListaEESSPrecio" -> {
                        estaciones = new ArrayList<>();
                        json.beginArray();
                        while (json.hasNext()) {
                            var fila = JsonParser.parseReader(json);
                            filas++;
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
            // El Ministerio explica sus fallos en ResultadoConsulta («OK» si todo va bien).
            String explicacion = resultado.isEmpty() || resultado.equalsIgnoreCase("OK") ? "" : " (el Ministerio indica: «" + resultado + "»)";
            if (estaciones == null) throw new IOException("Falta ListaEESSPrecio" + explicacion);
            if (estaciones.isEmpty()) {
                throw new IOException("Catálogo sin estaciones válidas: " + filas + " filas recibidas" + explicacion);
            }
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
        // También descarta NaN y (0, 0), el valor que dejan algunas fichas sin coordenadas.
        if (!Geo.validas(lat, lon) || (lat == 0 && lon == 0)) return null;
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

    /** Interpreta la fecha oficial para calcular la antigüedad de los precios. */
    private static Instant interpretarFecha(String fecha) {
        try {
            return Instant.from(FORMATO_FECHA.parse(fecha));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** Número de estaciones válidas, para detectar descargas incompletas. */
    @Override
    public int tamano() {
        return estaciones.size();
    }

    /** Momento de publicación de los precios; null si la fecha no tiene el formato esperado. */
    @Override
    public Instant publicado() {
        return publicado;
    }

    /**
     * Lee un valor escalar como texto y devuelve una cadena vacía para campos ausentes o compuestos.
     */
    private static String campo(JsonObject obj, String clave) {
        return texto(obj.get(clave));
    }

    /** Devuelve texto limpio o una cadena vacía si falta el campo o tiene una estructura inesperada. */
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
     * Busca por localidad, municipio o código postal, con las reglas de {@link IndiceLugares}.
     * @param consulta texto escrito por el usuario
     * @param tipo carburante cuyo precio se compara
     * @return hasta tres estaciones ordenadas por precio, con distancia NaN
     */
    List<Resultado> porLugar(String consulta, Combustible tipo) {
        return todasPorLugar(consulta, tipo, null).stream().limit(MAX_RESULTADOS).toList();
    }

    /** Ordena todas las estaciones con precio para paginar dentro del lugar elegido. */
    List<Resultado> todasPorLugar(String consulta, Combustible tipo, Toponimos.Opcion seleccion) {
        var candidatas = seleccion == null ? lugares.buscar(consulta) : toponimos.grupo(seleccion);
        return candidatas.stream().filter(g -> g.precios().containsKey(tipo))
                .map(g -> new Resultado(g, Double.NaN)).sorted(porPrecio(tipo)).toList();
    }

    /**
     * Sitúa en el mapa un lugar escrito por el usuario a partir de sus gasolineras. Sirve para
     * buscar los cargadores más cercanos a él (véase {@link Lugar#resolver}).
     * @return lugar, o null si ninguna estación coincide con la calidad indicada
     */
    Lugar lugar(String consulta, IndiceLugares.Nivel nivel) {
        String clave = IndiceLugares.normalizar(consulta);
        var grupo = lugares.grupo(consulta, nivel);
        if (nivel == IndiceLugares.Nivel.EXACTO) {
            // Un municipio pesa más que las aldeas homónimas de otros: «Belmonte» es el de Cuenca.
            grupo = grupo.stream().filter(g -> g.cp().equals(clave) || IndiceLugares.nombra(g.municipio(), clave)).toList();
        }
        return Lugar.de(grupo, nivel != IndiceLugares.Nivel.PARECIDO,
                g -> nombreLugar(g, clave), Gasolinera::provincia, Gasolinera::latitud, Gasolinera::longitud);
    }

    /** Nombre del lugar buscado: la localidad si es lo que se escribió; si no, el municipio. */
    private static String nombreLugar(Gasolinera g, String clave) {
        boolean porLocalidad = g.municipio().isBlank()
                || (IndiceLugares.nombra(g.localidad(), clave) && !IndiceLugares.nombra(g.municipio(), clave));
        return (g.cp().equals(clave) ? clave + " " : "")
                + IndiceLugares.legible(Cargadores.capitalizar(porLocalidad ? g.localidad() : g.municipio()));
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
        return alternativas(lat, lon, tipo, Set.of(), MAX_RESULTADOS);
    }

    /** Conserva el radio inicial y añade las siguientes franjas de distancia sin repetir estaciones. */
    List<Resultado> alternativas(double lat, double lon, Combustible tipo, Set<String> excluir, int limite) {
        var franjas = new ArrayList<List<Resultado>>();
        for (double radio : RADIOS_KM) franjas.add(new ArrayList<>());
        // Un grado de longitud mide menos cuanto más cerca del polo; se usa la latitud más alta posible.
        double cosLat = Math.cos(Math.toRadians(Math.min(90, Math.abs(lat) + MARGEN_GRADOS)));
        double margenLon = cosLat > 1e-6 ? MARGEN_GRADOS / cosLat : 360;
        for (var g : estaciones) {
            if (!g.precios().containsKey(tipo) || Math.abs(g.latitud() - lat) > MARGEN_GRADOS) continue;
            if (excluir.contains(g.id())) continue;
            double difLon = Math.abs(g.longitud() - lon);
            if (Math.min(difLon, 360 - difLon) > margenLon) continue;
            double distancia = g.distanciaKm(lat, lon);
            int radio = 0;
            while (radio < RADIOS_KM.length && distancia > RADIOS_KM[radio]) radio++;
            if (radio == RADIOS_KM.length) continue;
            franjas.get(radio).add(new Resultado(g, distancia));
        }
        // El primer radio compara juntas todas sus estaciones, como en la búsqueda original.
        var inicial = franjas.getFirst();
        while (franjas.size() > 1 && inicial.size() < MAX_RESULTADOS) inicial.addAll(franjas.remove(1));
        var resultados = new ArrayList<Resultado>();
        for (var franja : franjas) {
            franja.sort(porPrecio(tipo));
            resultados.addAll(franja.subList(0, Math.min(franja.size(), limite - resultados.size())));
            if (resultados.size() == limite) break;
        }
        return resultados;
    }

    /**
     * Desempata por distancia, nombre e identificador para obtener un orden reproducible.
     */
    static Comparator<Resultado> porPrecio(Combustible tipo) {
        return Comparator.comparing((Resultado r) -> r.estacion().precios().get(tipo))
                .thenComparingDouble(Resultado::distanciaKm)
                .thenComparing(r -> r.estacion().nombre()).thenComparing(r -> r.estacion().id());
    }
}
