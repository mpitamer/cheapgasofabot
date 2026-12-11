package gasofa.bot;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Índice de búsqueda por nombre de lugar (localidad, municipio) o código postal, compartido por
 * gasolineras y puntos de recarga. Tolera mayúsculas, tildes, guiones y pequeñas erratas.
 *
 * <p>Reglas de coincidencia, en orden:
 * <ol>
 *   <li>Clave exacta tras normalizar («San-José» = «san jose»).</li>
 *   <li>Si no hay, y la consulta tiene al menos 3 letras: nombres compuestos que empiezan por ella
 *       («san» encuentra «san jose»).</li>
 *   <li>Con 5 o más letras, también nombres a una errata de distancia («sevila» encuentra «sevilla»).</li>
 * </ol>
 * Los códigos postales solo admiten coincidencia exacta y conservan sus ceros iniciales.
 *
 * <p>Se construye una vez por descarga y después solo se lee, por lo que es seguro entre hilos.
 *
 * @param <T> tipo de elemento indexado
 * @author Moisés Pita Merino
 */
final class IndiceLugares<T> {
    // Expresiones precompiladas: se usan miles de veces al indexar cada descarga.
    private static final Pattern DIACRITICOS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARADORES = Pattern.compile("[\\s-]+");
    private static final Pattern SOLO_DIGITOS = Pattern.compile("\\d+");

    private final Map<String, List<T>> grupos = new HashMap<>();

    /**
     * Añade un elemento bajo varias claves (por ejemplo localidad, municipio y código postal). Las
     * claves vacías o repetidas se ignoran, para no indexar dos veces el mismo elemento.
     */
    void anadir(T elemento, String... claves) {
        var unicas = new HashSet<String>();
        for (var clave : claves) {
            String normalizada = normalizar(clave);
            if (!normalizada.isEmpty() && unicas.add(normalizada)) {
                grupos.computeIfAbsent(normalizada, k -> new ArrayList<>()).add(elemento);
            }
        }
    }

    /**
     * Devuelve todos los elementos que coinciden con la consulta: el grupo exacto o, si no existe,
     * la unión de los grupos aproximados.
     */
    Collection<T> buscar(String consulta) {
        String clave = normalizar(consulta);
        var exacto = grupos.get(clave);
        if (exacto != null) return exacto;
        var coincidencias = new LinkedHashSet<T>();
        recorrerAproximados(clave, (nombre, grupo) -> coincidencias.addAll(grupo));
        return coincidencias;
    }

    /**
     * Devuelve un único grupo, para situar la consulta en el mapa: el exacto o, si no existe, el
     * aproximado con más elementos. No mezcla grupos: «san» no debe dar como centro un punto medio
     * entre todos los «San …» de España.
     */
    List<T> mejorGrupo(String consulta) {
        String clave = normalizar(consulta);
        var exacto = grupos.get(clave);
        if (exacto != null) return exacto;
        var mejor = new ArrayList<List<T>>(1);
        mejor.add(List.of());
        recorrerAproximados(clave, (nombre, grupo) -> {
            if (grupo.size() > mejor.getFirst().size()) mejor.set(0, grupo);
        });
        return mejor.getFirst();
    }

    /** Aplica {@code accion} a cada grupo cuya clave coincide de forma aproximada con {@code clave}. */
    private void recorrerAproximados(String clave, java.util.function.BiConsumer<String, List<T>> accion) {
        if (clave.length() < 3 || SOLO_DIGITOS.matcher(clave).matches()) return;
        String prefijo = clave + " ";
        boolean admiteErrata = clave.length() >= 5;
        grupos.forEach((nombre, grupo) -> {
            if (nombre.startsWith(prefijo) || (admiteErrata && aUnaEdicion(clave, nombre))) {
                accion.accept(nombre, grupo);
            }
        });
    }

    /**
     * Unifica mayúsculas, diacríticos, guiones y espacios para usar la misma clave al indexar y
     * buscar.
     */
    static String normalizar(String texto) {
        String sinTildes = DIACRITICOS.matcher(Normalizer.normalize(texto, Normalizer.Form.NFD)).replaceAll("");
        return SEPARADORES.matcher(sinTildes.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    /**
     * Indica si dos textos difieren como mucho en una inserción, eliminación o sustitución (distancia
     * de Levenshtein ≤ 1), recorriéndolos una sola vez.
     */
    static boolean aUnaEdicion(String a, String b) {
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
}
