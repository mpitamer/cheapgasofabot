package gasofa.bot;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Presentación de los mensajes del bot en el modo HTML de Telegram: fichas de gasolineras y de
 * puntos de recarga, y traducción a lenguaje claro de los códigos de la fuente oficial (conectores,
 * formas de pago, tipo de emplazamiento, horarios…).
 *
 * <p>Separar la presentación de la lógica conversacional ({@link CheapGasofaBot}) permite cambiar
 * el aspecto de los mensajes sin tocar el flujo, y probar cada parte por separado.
 *
 * @author Moisés Pita Merino
 */
final class Formato {
    private static final Locale ESPANOL = Locale.forLanguageTag("es-ES");
    /** Medallas para las tres primeras posiciones de cada listado. */
    static final String[] MEDALLAS = {"🥇", "🥈", "🥉"};
    /** Tipos de conector distintos que se detallan por punto; el resto se resume. */
    private static final int MAX_LINEAS_CONECTOR = 4;

    private static final Map<String, String> CONECTORES = Map.ofEntries(
            Map.entry("iec62196T2", "Tipo 2"), Map.entry("iec62196T2COMBO", "CCS2"),
            Map.entry("chademo", "CHAdeMO"), Map.entry("domesticF", "Schuko"),
            Map.entry("iec62196T1", "Tipo 1"), Map.entry("iec62196T1COMBO", "CCS1"),
            Map.entry("iec62196T3A", "Tipo 3A"), Map.entry("iec62196T3C", "Tipo 3C"),
            Map.entry("iec60309x2single16", "CEE monofásico"), Map.entry("iec60309x2three32", "CEE trifásico"),
            Map.entry("domesticA", "Enchufe tipo A"), Map.entry("domesticE", "Enchufe tipo E"),
            Map.entry("domesticL", "Enchufe tipo L"));
    private static final Map<String, String> PAGOS = Map.of(
            "apps", "app", "rfid", "tarjeta RFID", "creditCard", "tarjeta bancaria",
            "debitCard", "tarjeta bancaria", "nfc", "móvil (NFC)", "pinpad", "teclado PIN");
    private static final Map<String, String> SITIOS = Map.of(
            "openSpace", "Al aire libre", "onstreet", "En la calle", "inBuilding", "En aparcamiento cubierto");
    /** País que algunos operadores añaden al final de la dirección («…, 28033 Madrid, Spain»). */
    private static final Pattern PAIS_FINAL = Pattern.compile("[,\\s]+(Spain|España|ESP)$", Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> SERVICIOS = Map.ofEntries(
            Map.entry("cafe", "cafetería"), Map.entry("restaurant", "restaurante"),
            Map.entry("foodShopping", "supermercado"), Map.entry("shop", "tienda"),
            Map.entry("leisureActivities", "ocio"), Map.entry("hotel", "hotel"),
            Map.entry("petrolStation", "gasolinera"), Map.entry("bikeSharing", "bici compartida"),
            Map.entry("parkingSite", "aparcamiento"), Map.entry("publicTransportHub", "intercambiador de transporte"),
            Map.entry("trainStation", "estación de tren"), Map.entry("airport", "aeropuerto"));

    /** Día y horario tal como los publica la fuente: «Lunes (08:30 - 17:30)». */
    private static final Pattern DIA_HORARIO = Pattern.compile(
            "(Lunes|Martes|Mi[eé]rcoles|Jueves|Viernes|S[aá]bado|Domingo)\\s*\\((\\d{1,2}:\\d{2})\\s*-\\s*(\\d{1,2}:\\d{2})\\)");
    private static final String[] INICIALES = {"L", "M", "X", "J", "V", "S", "D"};
    private static final String CERRADO = "cerrado";

    private Formato() {}

    // ---------------------------------------------------------------- Gasolineras

    /**
     * Compone el resumen de una gasolinera: precio (y diferencia con la más barata), distancia solo
     * cuando la búsqueda tiene coordenadas de origen, dirección, localidad y horario. Empieza dentro
     * de la etiqueta {@code <b>} que abre el número de posición.
     * @param masBarato precio de la primera estación del listado, para mostrar cuánto más cuesta esta
     */
    static String fichaGasolinera(Catalogo.Resultado resultado, Combustible tipo, BigDecimal masBarato) {
        var g = resultado.estacion();
        var precio = g.precios().get(tipo);
        var texto = new StringBuilder(html(nombreVisible(g))).append("</b>\n💶 <b>")
                .append(decimal(precio)).append(" € por litro</b>");
        var diferencia = precio.subtract(masBarato);
        if (diferencia.signum() > 0) texto.append(" <i>(+").append(decimal(diferencia)).append(" €)</i>");
        if (Double.isFinite(resultado.distanciaKm())) {
            texto.append("\n📏 ").append(km(resultado.distanciaKm())).append(" en línea recta");
        }
        if (!g.direccion().isBlank()) texto.append("\n📍 ").append(html(g.direccion()));
        String localidad = String.join(" ", g.cp(), g.localidad()).strip();
        if (!g.provincia().isBlank()) localidad += localidad.isEmpty() ? g.provincia() : " (" + g.provincia() + ")";
        if (!localidad.isBlank()) texto.append("\n🏙️ ").append(html(localidad));
        if (!g.horario().isBlank()) texto.append("\n🕒 <i>Horario · ").append(html(g.horario())).append("</i>");
        return texto.toString();
    }

    /** Título legible para el listado y el mapa cuando falta el rótulo oficial. */
    static String nombreVisible(Gasolinera g) {
        return g.nombre().isBlank() ? "Nombre no disponible" : g.nombre();
    }

    // ---------------------------------------------------------------- Puntos de recarga

    /**
     * Compone el resumen de un punto de recarga con lo que más importa a quien conduce un coche
     * eléctrico. Empieza dentro de la etiqueta {@code <b>} que abre el número de posición.
     *
     * <p>Para que tres fichas seguidas se lean de un vistazo, la jerarquía la marca la tipografía y
     * no los iconos: solo se usa el icono de la clase de potencia (lo primero que se busca) y el de
     * la dirección (igual que en las gasolineras). Los datos clave van en negrita, los secundarios
     * en texto normal y los complementarios en cursiva:
     * <pre>
     * 🥇 1. Repsol                                      ← nombre (negrita)
     * ⚡ Rápida · 50 kW · a 3,24 km                     ← clase y potencia (negrita), distancia
     * CCS2 1 × 50 kW · CHAdeMO 1 × 50 kW · Tipo 2 …     ← conectores (nombre en negrita)
     * 3 puntos de carga · Endesa X Way                  ← capacidad y operador
     * 📍 C. Alto del Retiro, Sn, 28051 Madrid           ← dirección
     * Horario · L-V 09:00-21:30 · S-D cerrado           ← horario (cursiva)
     * Pago con app o tarjeta RFID · Al aire libre       ← pago y entorno (cursiva)
     * </pre>
     */
    static String fichaCargador(Cargadores.Resultado resultado) {
        var p = resultado.punto();
        var texto = new StringBuilder(html(nombreVisible(p))).append("</b>\n").append(clasePotencia(p.potenciaMaxKw()));
        if (Double.isFinite(resultado.distanciaKm())) texto.append(" · a ").append(km(resultado.distanciaKm()));
        var conectores = conectores(p.conectores());
        if (!conectores.isEmpty()) texto.append("\n").append(String.join(" · ", conectores));
        texto.append("\n").append(p.puntos()).append(p.puntos() == 1 ? " punto de carga" : " puntos de carga");
        if (!p.operador().isBlank() && !p.operador().equalsIgnoreCase(p.nombre())) {
            texto.append(" · ").append(html(p.operador()));
        }
        String direccion = direccion(p);
        if (!direccion.isBlank()) texto.append("\n📍 ").append(html(direccion));
        String horario = horario(p.horario());
        if (!horario.isBlank()) {
            texto.append("\n<i>").append(horario.endsWith("todos los días") && horario.startsWith("24 h")
                    ? "Abierto 24 h todos los días" : "Horario · " + html(horario)).append("</i>");
        }
        var extra = new ArrayList<String>(2);
        String pagos = pagos(p.pagos());
        if (!pagos.isBlank()) extra.add("Pago con " + pagos);
        String entorno = entorno(p.tipoSitio(), p.servicios());
        if (!entorno.isBlank()) extra.add(entorno);
        if (!extra.isEmpty()) texto.append("\n<i>").append(String.join(" · ", extra)).append("</i>");
        return texto.toString();
    }

    /**
     * Dirección completa sin repeticiones: añade código postal, municipio y provincia salvo que la
     * dirección ya los incluya, y quita el país que algunos operadores añaden al final.
     */
    private static String direccion(PuntoRecarga p) {
        String calle = PAIS_FINAL.matcher(p.direccion().strip()).replaceAll("");
        String lugar = String.join(" ", p.cp(), p.municipio()).strip();
        if (!p.provincia().isBlank() && !p.provincia().equalsIgnoreCase(p.municipio())) {
            lugar += lugar.isEmpty() ? p.provincia() : " (" + p.provincia() + ")";
        }
        if (calle.isBlank()) return lugar;
        if (!p.cp().isBlank() && calle.contains(p.cp())) {
            // Ya trae el código postal; se añade el municipio si falta («…, Sn, 28051» → «…, 28051 Madrid»).
            boolean conMunicipio = p.municipio().isBlank()
                    || calle.toLowerCase(Locale.ROOT).contains(p.municipio().toLowerCase(Locale.ROOT));
            return conMunicipio ? calle : calle + " " + p.municipio();
        }
        return lugar.isBlank() ? calle : calle + ", " + lugar;
    }

    /** Título legible para el listado y el mapa. */
    static String nombreVisible(PuntoRecarga p) {
        return p.nombre().isBlank() ? "Punto de recarga" : p.nombre();
    }

    /**
     * Clase de carga y potencia máxima, para saber de un vistazo cuánto tardará: lenta (menos de
     * 22 kW, horas), semirrápida (22–49 kW), rápida (50–149 kW, en torno a media hora) y
     * ultrarrápida (150 kW o más). Ejemplo: «⚡ <b>Rápida · 50 kW</b>».
     */
    static String clasePotencia(double kw) {
        if (kw <= 0) return "🔌 <b>Potencia no indicada</b>";
        String clase;
        if (kw < 22) clase = "🐢 <b>Lenta · %s</b>";
        else if (kw < Recarga.POTENCIA_RAPIDA_KW) clase = "🔋 <b>Semirrápida · %s</b>";
        else if (kw < 150) clase = "⚡ <b>Rápida · %s</b>";
        else clase = "🚀 <b>Ultrarrápida · %s</b>";
        return clase.formatted(kilovatios(kw));
    }

    /**
     * Agrupa los conectores iguales y los ordena de más a menos potencia, por ejemplo
     * «<b>CCS2</b> 2 × 150 kW» o «<b>Tipo 2</b> 4 × 22 kW <i>(lleva tu cable)</i>».
     */
    static List<String> conectores(List<PuntoRecarga.Conector> conectores) {
        record Grupo(String nombre, double kw, boolean conCable) {}
        var cuenta = new LinkedHashMap<Grupo, Integer>();
        for (var c : conectores) {
            var grupo = new Grupo(CONECTORES.getOrDefault(c.tipo(), c.tipo().isBlank() ? "Conector" : c.tipo()),
                    Math.round(c.potenciaKw() * 10) / 10.0, c.conCable());
            cuenta.merge(grupo, 1, Integer::sum);
        }
        var grupos = new ArrayList<>(cuenta.keySet());
        grupos.sort(Comparator.comparingDouble(Grupo::kw).reversed().thenComparing(Grupo::nombre));
        var lineas = new ArrayList<String>();
        for (var g : grupos) {
            if (lineas.size() == MAX_LINEAS_CONECTOR) {
                lineas.add("y " + (grupos.size() - MAX_LINEAS_CONECTOR) + " tipos más");
                break;
            }
            var linea = new StringBuilder("<b>").append(html(g.nombre())).append("</b> ").append(cuenta.get(g));
            if (g.kw() > 0) linea.append(" × ").append(kilovatios(g.kw()));
            if (!g.conCable()) linea.append(" <i>(lleva tu cable)</i>");
            lineas.add(linea.toString());
        }
        return lineas;
    }

    /** Formas de pago legibles y sin repetir, en una frase: «app, tarjeta RFID o tarjeta bancaria». */
    static String pagos(Set<String> codigos) {
        var nombres = new ArrayList<String>(new LinkedHashSet<>(codigos.stream().map(c -> PAGOS.getOrDefault(c, c)).toList()));
        if (nombres.size() <= 1) return String.join("", nombres);
        return String.join(", ", nombres.subList(0, nombres.size() - 1)) + " o " + nombres.getLast();
    }

    /** Tipo de emplazamiento y servicios cercanos: «Al aire libre, junto a cafetería y tienda». */
    static String entorno(String tipoSitio, List<String> servicios) {
        String sitio = SITIOS.getOrDefault(tipoSitio, "");
        var cerca = new ArrayList<String>(new LinkedHashSet<>(servicios.stream()
                .map(SERVICIOS::get).filter(Objects::nonNull).toList()));
        String junto = cerca.isEmpty() ? "" : "junto a " + (cerca.size() == 1 ? cerca.getFirst()
                : String.join(", ", cerca.subList(0, cerca.size() - 1)) + " y " + cerca.getLast());
        if (sitio.isEmpty()) return junto.isEmpty() ? "" : "J" + junto.substring(1);
        return junto.isEmpty() ? sitio : sitio + ", " + junto;
    }

    /**
     * Resume el horario de la fuente, que llega con los días desordenados («Miercoles (00:00 - 23:59)
     * Lunes (00:00 - 23:59)…»): ordena los días, agrupa los consecutivos con el mismo horario y usa
     * «24 h» para el día completo. Ejemplos: «24 h todos los días», «L-V 08:30-17:30 · S-D 24 h».
     *
     * <p>La fuente usa «00:00 - 00:00» de dos formas: en todos los días a la vez (sin horario
     * informado) y en algunos días de sitios que abren otros días (cerrado). En el primer caso no se
     * muestra horario, para no afirmar nada dudoso; en el segundo se indica «cerrado».
     * Si el texto no tiene el formato esperado se devuelve tal cual.
     */
    static String horario(String texto) {
        var porDia = new String[7];
        var m = DIA_HORARIO.matcher(texto);
        boolean alguno = false;
        while (m.find()) {
            int dia = switch (m.group(1).charAt(0)) {
                case 'L' -> 0;
                case 'M' -> m.group(1).startsWith("Ma") ? 1 : 2;
                case 'J' -> 3;
                case 'V' -> 4;
                case 'S' -> 5;
                default -> 6;
            };
            String inicio = m.group(2).length() == 4 ? "0" + m.group(2) : m.group(2);
            String fin = m.group(3).length() == 4 ? "0" + m.group(3) : m.group(3);
            if (inicio.equals("00:00") && (fin.equals("23:59") || fin.equals("24:00"))) porDia[dia] = "24 h";
            else if (inicio.equals(fin)) porDia[dia] = CERRADO;
            else porDia[dia] = inicio + "-" + fin;
            alguno = true;
        }
        if (!alguno) return texto.strip();
        if (Arrays.stream(porDia).allMatch(h -> h != null && h.equals(porDia[0]))) {
            return porDia[0].equals(CERRADO) ? "" : porDia[0] + " todos los días";
        }
        var grupos = new ArrayList<String>();
        for (int i = 0; i < 7; ) {
            if (porDia[i] == null) {
                i++;
                continue;
            }
            int j = i;
            while (j + 1 < 7 && porDia[i].equals(porDia[j + 1])) j++;
            grupos.add((i == j ? INICIALES[i] : INICIALES[i] + "-" + INICIALES[j]) + " " + porDia[i]);
            i = j + 1;
        }
        return String.join(" · ", grupos);
    }

    // ---------------------------------------------------------------- Utilidades comunes

    /** Potencia en kW sin decimales innecesarios: «22 kW», «7,4 kW». */
    static String kilovatios(double kw) {
        return Math.abs(kw - Math.rint(kw)) < 0.05
                ? String.format(ESPANOL, "%.0f kW", kw) : String.format(ESPANOL, "%.1f kW", kw);
    }

    /** Distancia con dos decimales y coma decimal: «1,25 km». */
    static String km(double km) {
        return String.format(ESPANOL, "%.2f km", km);
    }

    /** Conserva la precisión decimal de la fuente y usa coma decimal. */
    static String decimal(BigDecimal valor) {
        return valor.toPlainString().replace('.', ',');
    }

    /** Expresa una antigüedad en horas o días, redondeando hacia abajo. */
    static String duracion(Duration antiguedad) {
        long horas = antiguedad.toHours();
        if (horas < 48) return horas + " horas";
        return (horas / 24) + " días";
    }

    /**
     * Escapa los caracteres reservados del modo HTML de Telegram para que los datos oficiales no se
     * interpreten como etiquetas.
     */
    static String html(String valor) {
        return valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
