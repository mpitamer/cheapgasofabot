package gasofa.bot;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Índice de nombres para las consultas de texto y voz. Se construye durante la lectura de cada
 * catálogo y después solo se consulta. Los botones guardan claves, nunca la descarga completa.
 *
 * @param <T> gasolinera o punto de recarga situado en un lugar
 */
final class Toponimos<T> {
    private static final Pattern NO_LETRAS = Pattern.compile("[^a-z]");
    private static final int MAX_ERRORES = 3;

    /** Distingue homónimos. Una localidad vacía representa el municipio completo. */
    record Clave(String provincia, String municipio, String localidad) {}

    /** La clave de ordenación se calcula una sola vez, no en cada comparación del menú. */
    record Opcion(Clave clave, String nombre, String provincia, String orden) {
        Opcion(Clave clave, String nombre, String provincia) {
            this(clave, nombre, provincia, IndiceLugares.normalizar(etiqueta(nombre, provincia)));
        }

        /** Texto que se muestra en el botón de selección. */
        String etiqueta() {
            return etiqueta(nombre, provincia);
        }

        private static String etiqueta(String nombre, String provincia) {
            return provincia.isBlank() ? nombre : nombre + " (" + provincia + ")";
        }
    }

    private final Map<Clave, List<T>> grupos = new HashMap<>();
    private final NavigableMap<String, Set<Opcion>> nombres = new TreeMap<>();
    /** Dos cadenas con longitudes que difieren en más del margen nunca pueden coincidir. */
    private final Map<Integer, Map<String, Set<Opcion>>> sonidos = new HashMap<>();

    /** Registra la localidad por separado solo cuando difiere del municipio. */
    void anadir(T elemento, String provincia, String municipio, String localidad) {
        String prov = legible(provincia);
        String mun = legible(municipio);
        String loc = legible(localidad);
        String zona = IndiceLugares.normalizar(prov.split("/", 2)[0]);
        String ayuntamiento = IndiceLugares.identidad(mun);
        if (!mun.isBlank()) {
            registrar(elemento, new Clave(zona, ayuntamiento, ""), mun, prov, municipio);
        }
        if (!loc.isBlank() && !IndiceLugares.nombra(municipio, IndiceLugares.normalizar(loc))) {
            String nombre = mun.isBlank() ? loc : loc + " · " + mun;
            registrar(elemento, new Clave(zona, ayuntamiento, IndiceLugares.identidad(loc)), nombre, prov, localidad);
        }
    }

    /** Recupera la capitalización y el artículo inicial de los nombres oficiales. */
    private static String legible(String texto) {
        return IndiceLugares.legible(Cargadores.capitalizar(texto));
    }

    /** Agrupa todos los puntos del lugar, pero indexa sus alias solo una vez. */
    private void registrar(T elemento, Clave clave, String nombre, String provincia, String original) {
        var grupo = grupos.computeIfAbsent(clave, k -> new ArrayList<>());
        grupo.add(elemento);
        if (grupo.size() != 1) return;
        var opcion = new Opcion(clave, nombre, provincia);
        for (var forma : IndiceLugares.alias(original)) {
            nombres.computeIfAbsent(forma, k -> new HashSet<>()).add(opcion);
            indexarSonido(sonido(forma), opcion);
            // Una transcripción puede separar «Torre jón» o juntar varias palabras.
            for (int i = forma.indexOf(' '); i >= 0; i = forma.indexOf(' ', i + 1)) {
                String inicio = sonido(forma.substring(0, i));
                if (inicio.length() >= 5) indexarSonido(inicio, opcion);
            }
        }
    }

    /** Guarda juntos los nombres que suenan igual, aunque se escriban de forma distinta. */
    private void indexarSonido(String codigo, Opcion opcion) {
        sonidos.computeIfAbsent(codigo.length(), k -> new HashMap<>())
                .computeIfAbsent(codigo, k -> new HashSet<>()).add(opcion);
    }

    /** Resuelve la selección en la descarga actual, incluso si procede de la otra fuente. */
    List<T> grupo(Opcion opcion) {
        return grupos.getOrDefault(opcion.clave(), List.of());
    }

    /** Conserva homónimos, reúne variantes de las dos fuentes y prioriza los datos de precios. */
    static List<Opcion> buscar(String texto, Catalogo precios, Cargadores cargadores) {
        String consulta = IndiceLugares.normalizar(texto);
        if (consulta.isEmpty() || consulta.chars().allMatch(c -> c == ' ' || Character.isDigit(c))) return List.of();
        var fuentes = new ArrayList<Toponimos<?>>();
        if (precios != null) fuentes.add(precios.toponimos);
        if (cargadores != null) fuentes.add(cargadores.toponimos);
        var opciones = new LinkedHashMap<Clave, Opcion>();
        for (var fuente : fuentes) {
            fuente.directos(consulta, opciones);
        }
        if (opciones.isEmpty()) {
            String codigo = sonido(consulta);
            if (codigo.length() < 3 || consulta.chars().anyMatch(Character::isDigit)) return List.of();
            for (var fuente : fuentes) {
                var mismaLongitud = fuente.sonidos.getOrDefault(codigo.length(), Map.of());
                for (var opcion : mismaLongitud.getOrDefault(codigo, Set.of()))
                    opciones.putIfAbsent(opcion.clave(), opcion);
            }
            if (opciones.isEmpty() && codigo.length() >= 4) aproximados(codigo, fuentes, opciones);
        }
        if (opciones.size() < 2) return List.copyOf(opciones.values());
        return opciones.values().stream().sorted(Comparator.comparing(Opcion::orden)).toList();
    }

    /** Admite un error por cada cuatro letras y conserva todos los empates de ambas fuentes. */
    private static void aproximados(String codigo, List<Toponimos<?>> fuentes, Map<Clave, Opcion> opciones) {
        int mejor = Math.min(MAX_ERRORES, codigo.length() / 4);
        // Una sola fila de trabajo por consulta, independiente de los demás chats.
        int[] fila = new int[codigo.length() + mejor + 1];
        for (var fuente : fuentes) {
            for (int n = codigo.length() - mejor; n <= codigo.length() + mejor; n++) {
                var grupo = fuente.sonidos.get(n);
                if (grupo == null) continue;
                for (var entrada : grupo.entrySet()) {
                    int coste = distancia(codigo, entrada.getKey(), mejor, fila);
                    if (coste > mejor) continue;
                    if (coste < mejor) {
                        opciones.clear();
                        mejor = coste;
                    }
                    for (var opcion : entrada.getValue()) opciones.putIfAbsent(opcion.clave(), opcion);
                }
            }
        }
    }

    /** Combina nombres completos y prefijos de palabras, sin confundir Torrejón con Torrejoncillo. */
    private void directos(String consulta, Map<Clave, Opcion> opciones) {
        for (var opcion : nombres.getOrDefault(consulta, Set.of())) opciones.putIfAbsent(opcion.clave(), opcion);
        if (consulta.length() < 3) return;
        String inicio = consulta + " ";
        for (var entrada : nombres.tailMap(inicio).entrySet()) {
            if (!entrada.getKey().startsWith(inicio)) break;
            for (var opcion : entrada.getValue()) opciones.putIfAbsent(opcion.clave(), opcion);
        }
    }

    /** Aproximación fonética española. Solo se usa cuando no hay coincidencias literales. */
    private static String sonido(String nombre) {
        return NO_LETRAS.matcher(nombre).replaceAll("").replace("h", "").replace("v", "b").replace("rr", "r")
                .replace("ll", "y").replace("qu", "k").replace("ce", "ze").replace("ci", "zi")
                .replace("c", "k").replace("ge", "je").replace("gi", "ji");
    }

    /** Distancia de edición acotada. Descarta pronto los nombres que exceden el margen. */
    private static int distancia(String a, String b, int limite, int[] fila) {
        if (Math.abs(a.length() - b.length()) > limite) return limite + 1;
        if (limite == 1) return IndiceLugares.aUnaEdicion(a, b) ? 1 : 2;
        for (int j = 0; j <= b.length(); j++) fila[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = fila[0];
            int min = fila[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int anterior = fila[j];
                fila[j] = Math.min(Math.min(anterior, fila[j - 1]) + 1,
                        diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                diagonal = anterior;
                min = Math.min(min, fila[j]);
            }
            if (min > limite) return limite + 1;
        }
        return fila[b.length()];
    }
}
