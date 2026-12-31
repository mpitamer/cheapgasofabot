package gasofa.bot;

import java.util.regex.Pattern;

/**
 * Convierte una frase hablada o escrita en el comando y el lugar que entiende el bot.
 * La resolución de nombres queda en Toponimos para que siempre use los catálogos vigentes.
 */
final class Consulta {
    private Consulta() {}

    private static final Pattern SEPARADORES = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern CODIGO_POSTAL = Pattern.compile("(?:[0-9] *){5}");

    /** Cada paso recibe la salida del anterior. El orden permite quitar varias muletillas seguidas. */
    private record Cambio(Pattern patron, String reemplazo) {
        Cambio(String expresion, String reemplazo) {
            this(Pattern.compile(expresion), reemplazo);
        }
    }

    private static final Cambio[] FRASE = {
            new Cambio("^por favor ", ""),
            new Cambio("^(?:donde (?:hay|estan?|puedo (?:repostar|encontrar))|"
                    + "(?:me )?puedes (?:buscar(?:me)?|decir(?:me)?)|busca(?:me)?|quiero|dime|muestrame) ", ""),
            new Cambio("^(?:la|las|los|el|una|un) (?=gasolin|gasoleo|diesel|cargador|punto|carga )", ""),
            new Cambio(" por favor$", ""),
            new Cambio("^gasolineras? ", ""),
            new Cambio("^(?:mas )?barat[oa]s? ", ""),
            new Cambio("^(?:de|con|para) ", ""),
            new Cambio("^gasolina *si[nm] *plomo *", "gasolina "),
            new Cambio("^gasolina(?=9)", "gasolina "),
            new Cambio("^(gasolina (?:95|98)|diesel|gasoil|gasoleo|cargadores)en ", "$1 en ")
    };
    private static final Cambio[] LUGAR = {
            new Cambio("^(?:mas )?barat[oa]s?(?: |$)", ""),
            new Cambio("^(?:en |de |cerca de |por )", ""),
            new Cambio(" (?:mas )?barat[oa]s?$", ""),
            new Cambio("^codigo postal ", "")
    };

    /** Reutiliza los patrones compilados. Cada petición crea sus propios comparadores. */
    private static String aplicar(String texto, Cambio[] cambios) {
        for (var cambio : cambios) texto = cambio.patron.matcher(texto).replaceFirst(cambio.reemplazo);
        return texto;
    }

    /** Conserva el modo actual si el usuario solo indica el lugar. */
    static String interpretar(String texto) {
        String normalizada = IndiceLugares.normalizar(SEPARADORES.matcher(texto).replaceAll(" "));
        String frase = aplicar(normalizada, FRASE);
        String comando = "";
        String lugar = frase;
        for (var modo : MODOS) {
            var coincidencia = modo.patron.matcher(frase);
            if (coincidencia.find()) {
                comando = modo.comando;
                lugar = frase.substring(coincidencia.end()).strip();
                break;
            }
        }
        lugar = aplicar(lugar, LUGAR);
        if (CODIGO_POSTAL.matcher(lugar).matches()) lugar = lugar.replace(" ", "");
        return (comando + " " + lugar).strip();
    }

    /** Reconoce un modo solo al inicio y hasta el final de una palabra. */
    private record Regla(Pattern patron, String comando) {
        Regla(String inicio, String comando) {
            this(Pattern.compile("^(?:" + inicio + ")(?= |$)"), comando);
        }
    }

    private static final Regla[] MODOS = {
        new Regla("gasolina (?:de )?(?:9 ?8|noventa *y *ocho)", "/gasolina98"),
        new Regla("gasolina (?:de )?(?:9 ?5|noventa *y *cinco)", "/gasolina95"),
        new Regla("diesel|dias el|gasoleo(?: a)?|gasoleva|gas *oil", "/diesel"),
        new Regla("(?:re)?carga *rapida|cargador(?:es)? rapidos?|puntos? de (?:re)?carga rapida", "/cargarapida"),
        new Regla("cargador(?:es)?(?: electricos?)?|puntos? de recarga", "/cargadores")
    };
}
