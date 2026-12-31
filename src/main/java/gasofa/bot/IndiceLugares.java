package gasofa.bot;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Índice de búsqueda por nombre de lugar (localidad, municipio) o código postal, compartido por
 * gasolineras y puntos de recarga. Tolera mayúsculas, tildes, guiones y pequeñas erratas.
 *
 * <p>Reglas de coincidencia, en orden (véase {@link Nivel}):
 * <ol>
 *   <li>Nombre completo, tras normalizar («San-José» = «san jose»). Las fuentes escriben el artículo
 *       al final («Coruña, A», «Ejido (El)») y juntan los nombres bilingües («Alicante/Alacant»):
 *       valen igual «A Coruña», «El Ejido», «Alicante» y «Alacant».</li>
 *   <li>Nombre sin su artículo («Coruña»).</li>
 *   <li>Si no hay, y la consulta tiene al menos 3 letras: nombres compuestos que empiezan por ella
 *       («san» encuentra «san jose»). Con 5 o más letras, también nombres a una errata de distancia
 *       («sevila» encuentra «sevilla»).</li>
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
    private static final Pattern BARRA = Pattern.compile("\\s*/\\s*");
    /** Nombre con el artículo al final: «Coruña, A», «Ejido (El)», «Hospitalet de Llobregat, L'». */
    private static final Pattern ARTICULO_FINAL = Pattern.compile(
            "(.+?)(?:,\\s*|\\s*\\()(a|as|o|os|el|la|los|las|els|les|es|sa|ses|illes|l'|s')\\)?",
            Pattern.CASE_INSENSITIVE);

    /** Calidad de una coincidencia, de mejor a peor. */
    enum Nivel {
        /** Nombre completo de un municipio, en cualquiera de sus formas, o código postal. */
        EXACTO,
        /** Nombre completo de una localidad, cuando la fuente la distingue del municipio. */
        LOCALIDAD,
        /** Nombre al que le falta el artículo. */
        SIN_ARTICULO,
        /** Nombre incompleto o con una errata. */
        PARECIDO
    }

    private final Map<String, List<T>> grupos = new HashMap<>();
    /** Nombres sin su artículo. Van aparte para que nunca se mezclen con un nombre completo. */
    private final Map<String, List<T>> sinArticulo = new HashMap<>();
    /** Nombres bilingües que alguna fuente une con guion, que al normalizar se pierde. */
    private static final Map<String, String> UNIDOS_CON_GUION = Map.of(
            "donostia san sebastian", "donostia/san sebastian", "vitoria gasteiz", "vitoria/gasteiz");

    /**
     * Añade un elemento bajo varias claves (por ejemplo localidad, municipio y código postal). Las
     * claves vacías o repetidas se ignoran, para no indexar dos veces el mismo elemento.
     */
    void anadir(T elemento, String... claves) {
        var completos = new HashSet<String>();
        var cortos = new HashSet<String>();
        for (var clave : claves) {
            for (var forma : formas(clave)) {
                completos.add(forma);
                var m = ARTICULO_FINAL.matcher(forma);
                if (m.matches()) cortos.add(m.group(1));
            }
        }
        cortos.removeAll(completos);
        for (var forma : completos) grupos.computeIfAbsent(forma, k -> new ArrayList<>()).add(elemento);
        for (var forma : cortos) sinArticulo.computeIfAbsent(forma, k -> new ArrayList<>()).add(elemento);
    }

    /**
     * Formas completas y normalizadas de escribir un nombre: la de la fuente, cada uno de sus
     * nombres si es bilingüe y con el artículo delante.
     */
    private static Set<String> formas(String nombre) {
        String normalizado = normalizar(nombre);
        if (normalizado.isEmpty()) return Set.of();
        var formas = new HashSet<String>();
        formas.add(normalizado);
        for (var parte : BARRA.split(UNIDOS_CON_GUION.getOrDefault(normalizado, normalizado))) {
            if (parte.isEmpty()) continue;
            formas.add(parte);
            formas.add(legible(parte));
        }
        return formas;
    }

    /** Indica si {@code nombre} es, en cualquiera de sus formas completas, la clave ya normalizada. */
    static boolean nombra(String nombre, String clave) {
        return formas(nombre).contains(clave);
    }

    /** Reúne las variantes del nombre, incluidas las formas sin artículo. */
    static Set<String> alias(String nombre) {
        var completos = formas(nombre);
        var nombres = new HashSet<>(completos);
        for (String forma : completos) {
            var m = ARTICULO_FINAL.matcher(forma);
            if (m.matches()) nombres.add(m.group(1));
        }
        return nombres;
    }

    /** Misma identidad para «Alicante/Alacant» y «Alacant/Alicante» o variantes con guion. */
    static String identidad(String nombre) {
        String normal = normalizar(nombre);
        return Arrays.stream(BARRA.split(UNIDOS_CON_GUION.getOrDefault(normal, normal)))
                .map(IndiceLugares::legible).sorted().distinct().collect(java.util.stream.Collectors.joining("/"));
    }

    /** Coloca delante el artículo que la fuente pone al final: «Coruña, A» → «A Coruña». */
    static String legible(String nombre) {
        var m = ARTICULO_FINAL.matcher(nombre);
        if (!m.matches()) return nombre;
        return m.group(2) + (m.group(2).endsWith("'") ? "" : " ") + m.group(1);
    }

    /**
     * Devuelve todos los elementos que coinciden con la consulta: el grupo exacto, el del nombre
     * sin artículo o, si no existen, la unión de los grupos parecidos.
     */
    Collection<T> buscar(String consulta) {
        String clave = normalizar(consulta);
        var directo = grupos.getOrDefault(clave, sinArticulo.get(clave));
        if (directo != null) return directo;
        var coincidencias = new LinkedHashSet<T>();
        recorrerParecidos(clave, (nombre, grupo) -> coincidencias.addAll(grupo));
        return coincidencias;
    }

    /**
     * Devuelve un único grupo con la calidad pedida, para situar la consulta en el mapa. Entre los
     * parecidos elige el que tiene más elementos (a igualdad, el primero por orden alfabético) y no
     * los mezcla: «san» no debe dar como centro un punto medio entre todos los «San …» de España.
     * @return elementos del grupo, o una lista vacía si no hay coincidencia
     */
    List<T> grupo(String consulta, Nivel nivel) {
        String clave = normalizar(consulta);
        return switch (nivel) {
            case EXACTO, LOCALIDAD -> grupos.getOrDefault(clave, List.of());
            case SIN_ARTICULO -> sinArticulo.getOrDefault(clave, List.of());
            case PARECIDO -> {
                var candidatos = new TreeMap<String, List<T>>();
                recorrerParecidos(clave, candidatos::putIfAbsent);
                List<T> mejor = List.of();
                for (var grupo : candidatos.values()) if (grupo.size() > mejor.size()) mejor = grupo;
                yield mejor;
            }
        };
    }

    /** Aplica {@code accion} a cada grupo cuyo nombre se parece a {@code clave}. */
    private void recorrerParecidos(String clave, java.util.function.BiConsumer<String, List<T>> accion) {
        if (clave.length() < 3 || SOLO_DIGITOS.matcher(clave).matches()) return;
        String prefijo = clave + " ";
        boolean admiteErrata = clave.length() >= 5;
        for (var indice : List.of(grupos, sinArticulo)) {
            indice.forEach((nombre, grupo) -> {
                if (nombre.startsWith(prefijo) || (admiteErrata && aUnaEdicion(clave, nombre))) {
                    accion.accept(nombre, grupo);
                }
            });
        }
    }

    /**
     * Unifica mayúsculas, diacríticos, apóstrofos, guiones y espacios para usar la misma clave al
     * indexar y buscar.
     */
    static String normalizar(String texto) {
        String conApostrofo = texto.replace('\u2019', '\'').replace('\u00b4', '\'').replace('`', '\'');
        String sinTildes = DIACRITICOS.matcher(Normalizer.normalize(conApostrofo, Normalizer.Form.NFD)).replaceAll("");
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
