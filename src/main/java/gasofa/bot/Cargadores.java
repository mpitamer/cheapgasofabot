package gasofa.bot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Catálogo inmutable de puntos de recarga eléctrica de acceso público, leído del conjunto oficial
 * «Puntos de recarga eléctrica para vehículos» que publica la DGT en el Punto de Acceso Nacional con
 * datos del Ministerio para la Transición Ecológica (formato DATEX II v3, actualización diaria).
 *
 * <p>A diferencia de las gasolineras, los cargadores están mucho más dispersos. Por eso las
 * búsquedas no usan radios fijos: devuelven siempre los {@value #MAX_RESULTADOS} más cercanos que
 * cumplan el modo pedido, estén a la distancia que estén. Los datos oficiales todavía no incluyen
 * precios ni disponibilidad en tiempo real.
 *
 * <p>Al ser inmutable, lo pueden consultar muchos usuarios a la vez sin sincronización.
 *
 * @author Moisés Pita Merino
 */
final class Cargadores implements ServicioDatos.Datos {
    /** Puntos que se muestran en cada listado. */
    static final int MAX_RESULTADOS = 3;
    /**
     * Bytes que puede ocupar un identificador para caber en un botón de Telegram (64) con su prefijo.
     * Los actuales no pasan de 20; uno más largo se sustituye por otro derivado y estable.
     */
    private static final int MAX_BYTES_ID = 58;
    /**
     * Kilómetros por grado de latitud, redondeado a la baja. La diferencia de latitud multiplicada
     * por este valor nunca supera la distancia real, así que sirve para descartar puntos sin
     * calcular la distancia completa.
     */
    private static final double KM_POR_GRADO = 111.19;
    /** Forma jurídica al final del nombre de una empresa («, S.L.», « S.A.U», « SLU», «, SRL»…). */
    private static final Pattern FORMA_JURIDICA = Pattern.compile(
            "[,\\s]+(S\\.?\\s?R\\.?\\s?L\\.?|S\\.?\\s?L\\.?\\s?U?\\.?|S\\.?\\s?A\\.?\\s?U?\\.?|S\\.?\\s?C\\.?\\s?C\\.?\\s?L\\.?)$",
            Pattern.CASE_INSENSITIVE);
    /** Código de punto de recarga seguido de un nombre: «ES*INC*E PISCINA MUNICIPAL». */
    private static final Pattern CODIGO_CON_NOMBRE = Pattern.compile("[A-Z]{2}\\*[A-Z0-9]+\\*\\S*\\s+(.+)");
    /** Palabras que no se escriben con mayúscula inicial dentro de un nombre. */
    private static final Set<String> ENLACES = Set.of("de", "del", "la", "las", "los", "el", "y", "e", "i", "en", "des");
    private static final DateTimeFormatter FORMATO_FECHA =
            DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm").withZone(ZoneId.of("Europe/Madrid"));

    private final List<PuntoRecarga> puntos;
    /** Índice por identificador, para resolver los botones «Obtener ubicación». */
    private final Map<String, PuntoRecarga> porId = new HashMap<>();
    /** Índice por municipio y código postal. */
    private final IndiceLugares<PuntoRecarga> lugares = new IndiceLugares<>();
    private final Instant publicado;

    /**
     * Asocia un punto de recarga con su distancia al origen de la búsqueda.
     */
    record Resultado(PuntoRecarga punto, double distanciaKm) {}

    private Cargadores(List<PuntoRecarga> puntos, Instant publicado) {
        this.puntos = List.copyOf(puntos);
        this.publicado = publicado;
        for (var p : this.puntos) {
            porId.put(p.id(), p);
            lugares.anadir(p, p.municipio(), p.cp());
        }
    }

    /**
     * Interpreta el XML DATEX II en flujo: solo se mantiene en memoria el sitio que se está leyendo,
     * no el documento completo (más de 80 MB). Se desactivan las DTD y las entidades externas para
     * que un archivo malicioso no pueda leer archivos locales ni hacer peticiones (XXE).
     * @param entrada contenido del archivo; el llamador se encarga de cerrarlo
     * @return catálogo con al menos un punto válido
     * @throws IOException si el XML no es válido o no contiene puntos utilizables
     */
    static Cargadores leer(InputStream entrada) throws IOException {
        var fabrica = XMLInputFactory.newFactory();
        fabrica.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        fabrica.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            var xml = fabrica.createXMLStreamReader(entrada);
            try {
                return interpretar(xml);
            } finally {
                xml.close();
            }
        } catch (XMLStreamException | RuntimeException e) {
            throw new IOException("Formato de puntos de recarga incorrecto: " + e.getMessage(), e);
        }
    }

    /**
     * Recorre los eventos del XML. La pila guarda los elementos abiertos para saber a qué pertenece
     * cada texto: por ejemplo, un {@code value} dentro de {@code name} es el nombre del sitio si su
     * abuelo es {@code energyInfrastructureSite} y el del operador si es {@code operator}.
     */
    private static Cargadores interpretar(XMLStreamReader xml) throws XMLStreamException, IOException {
        var pila = new ArrayDeque<String>();
        var puntos = new ArrayList<PuntoRecarga>();
        Instant publicado = null;
        Borrador sitio = null;
        BorradorConector conector = null;
        while (xml.hasNext()) {
            int evento = xml.next();
            if (evento == XMLStreamConstants.START_ELEMENT) {
                String nombre = xml.getLocalName();
                switch (nombre) {
                    case "energyInfrastructureSite" -> {
                        sitio = new Borrador(xml.getAttributeValue(null, "id"));
                        pila.push(nombre);
                    }
                    case "refillPoint" -> {
                        if (sitio != null) {
                            sitio.puntos++;
                            sitio.puntoRapido = false;
                        }
                        pila.push(nombre);
                    }
                    case "connector" -> {
                        conector = new BorradorConector();
                        pila.push(nombre);
                    }
                    case "publicationTime" -> publicado = instante(xml.getElementText());
                    case "value", "label", "postcode", "latitude", "longitude", "typeOfSite", "lastUpdated",
                         "authenticationAndIdentificationMethods", "connectorType", "chargingMode",
                         "connectorFormat", "maxPowerAtSocket", "serviceFacilityType", "type" -> {
                        // Elementos hoja: se lee su texto, lo que consume también su cierre.
                        String texto = xml.getElementText().strip();
                        if (sitio != null && !texto.isEmpty()) hoja(nombre, texto, pila, sitio, conector);
                    }
                    default -> pila.push(nombre);
                }
            } else if (evento == XMLStreamConstants.END_ELEMENT) {
                String nombre = pila.pop();
                if (nombre.equals("connector") && conector != null) {
                    if (sitio != null) sitio.anadir(conector.construir());
                    conector = null;
                } else if (nombre.equals("energyInfrastructureSite") && sitio != null) {
                    var punto = sitio.construir(publicado);
                    if (punto != null) puntos.add(punto);
                    sitio = null;
                }
            }
        }
        if (puntos.isEmpty()) throw new IOException("Sin puntos de recarga válidos");
        return new Cargadores(puntos, publicado);
    }

    /** Asigna el texto de un elemento hoja al campo correspondiente según su contexto. */
    private static void hoja(String nombre, String texto, Deque<String> pila, Borrador sitio, BorradorConector conector) {
        switch (nombre) {
            case "value" -> {
                String padre = antecesor(pila, 1);
                String abuelo = antecesor(pila, 2);
                if (padre.equals("name") && abuelo.equals("energyInfrastructureSite")) sitio.nombre = texto;
                else if (padre.equals("name") && abuelo.equals("operator")) sitio.operador = texto;
                else if (padre.equals("text") && abuelo.equals("addressLine")) sitio.lineaDireccion(texto);
            }
            case "label" -> {
                if (antecesor(pila, 0).equals("operatingHours")) sitio.horario = texto;
            }
            case "lastUpdated" -> {
                if (antecesor(pila, 0).equals("energyInfrastructureSite")) sitio.actualizado = instante(texto);
            }
            case "postcode" -> sitio.cp = texto;
            case "latitude" -> sitio.latitud = numero(texto);
            case "longitude" -> sitio.longitud = numero(texto);
            // Los textos que se repiten en miles de sitios se comparten en memoria (intern).
            case "typeOfSite" -> sitio.tipoSitio = texto.intern();
            case "authenticationAndIdentificationMethods" -> sitio.pagos.add(texto.intern());
            case "serviceFacilityType" -> sitio.servicios.add(texto.intern());
            case "type" -> {
                if (antecesor(pila, 0).equals("associatedFacility")) sitio.servicios.add(texto.intern());
            }
            default -> {
                if (conector == null) return;
                switch (nombre) {
                    case "connectorType" -> conector.tipo = texto.intern();
                    case "chargingMode" -> conector.modo = texto;
                    case "connectorFormat" -> conector.formato = texto;
                    case "maxPowerAtSocket" -> conector.vatios = numero(texto);
                    default -> { }
                }
            }
        }
    }

    /** Elemento abierto a {@code nivel} pasos de la cima de la pila (0 = padre directo), o "". */
    private static String antecesor(Deque<String> pila, int nivel) {
        var it = pila.iterator();
        for (int i = 0; i < nivel && it.hasNext(); i++) it.next();
        return it.hasNext() ? it.next() : "";
    }

    private static double numero(String texto) {
        try {
            return Double.parseDouble(texto.replace(',', '.'));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static Instant instante(String texto) {
        try {
            return OffsetDateTime.parse(texto.strip()).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Datos de un sitio mientras se lee; solo lo usa el hilo que interpreta el XML. */
    private static final class Borrador {
        final String id;
        String nombre = "";
        String operador = "";
        String direccion = "";
        String municipio = "";
        String provincia = "";
        String cp = "";
        String horario = "";
        String tipoSitio = "";
        double latitud = Double.NaN;
        double longitud = Double.NaN;
        Instant actualizado;
        int puntos;
        int puntosRapidos;
        /** Si el punto de carga que se está leyendo ya se ha contado como rápido. */
        boolean puntoRapido;
        final List<PuntoRecarga.Conector> conectores = new ArrayList<>();
        final Set<String> pagos = new LinkedHashSet<>();
        final List<String> servicios = new ArrayList<>();

        Borrador(String id) {
            this.id = id == null ? "" : id.strip();
        }

        /** Añade un conector y, si es el primero rápido de su punto de carga, lo cuenta. */
        void anadir(PuntoRecarga.Conector conector) {
            conectores.add(conector);
            if (!puntoRapido && Recarga.RAPIDA.admite(conector.potenciaKw())) {
                puntoRapido = true;
                puntosRapidos++;
            }
        }

        /** Las líneas de dirección llegan como «Dirección: …», «Municipio: …», «Provincia: …». */
        void lineaDireccion(String linea) {
            int separador = linea.indexOf(':');
            if (separador < 0) return;
            String valor = linea.substring(separador + 1).strip();
            switch (linea.substring(0, separador).strip()) {
                case "Dirección" -> direccion = valor;
                case "Municipio" -> municipio = valor;
                case "Provincia" -> provincia = valor;
                default -> { }
            }
        }

        /**
         * Valida y crea el punto. Descarta sitios sin coordenadas válidas o sin conectores. Repone
         * el cero inicial de los códigos postales que la fuente publica como número (7011 → 07011),
         * resume el horario y comprueba si el registro es reciente.
         * @param publicado fecha de publicación del conjunto, referencia para saber si el registro
         *                  es reciente (así el resultado no depende del reloj del equipo)
         */
        PuntoRecarga construir(Instant publicado) {
            if (!Geo.validas(latitud, longitud) || (latitud == 0 && longitud == 0) || conectores.isEmpty()) {
                return null;
            }
            boolean sinCeroInicial = cp.length() == 4 && cp.chars().allMatch(Character::isDigit);
            String codigo = sinCeroInicial ? "0" + cp : cp;
            String identificador = id.isEmpty() || id.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES_ID
                    ? UUID.nameUUIDFromBytes((latitud + "|" + longitud + "|" + nombre).getBytes(StandardCharsets.UTF_8)).toString()
                    : id;
            double maxima = 0;
            for (var c : conectores) maxima = Math.max(maxima, c.potenciaKw());
            String empresa = empresa(operador).intern();
            var legible = nombreLegible(nombre, direccion, empresa);
            String resumen = resumirHorario(horario);
            int capacidad = Math.max(puntos, 1);
            boolean reciente = actualizado != null && publicado != null
                    && Duration.between(actualizado, publicado).compareTo(Margen.REGISTRO_RECIENTE) <= 0;
            return new PuntoRecarga(identificador, legible[0], empresa, legible[1], municipio.intern(),
                    provincia.intern(), codigo, resumen, latitud, longitud, capacidad, puntosRapidos, conectores,
                    pagos, tipoSitio, servicios, maxima, actualizado, reciente);
        }
    }

    /**
     * Elige un nombre que una persona entienda. Casi la mitad de los sitios oficiales se llaman con
     * un código interno del operador («62031026110006», «MU-Murcia-050», «ES*CAS*3»). En ese caso:
     * <ol>
     *   <li>si el código lleva un nombre detrás («ES*INC*E PISCINA MUNICIPAL»), se usa ese nombre;</li>
     *   <li>si la dirección empieza por el nombre del lugar («Repsol - C. Alto del Retiro, Sn»), se
     *       usa ese nombre y se quita de la dirección;</li>
     *   <li>si no, se usa el nombre de la empresa operadora.</li>
     * </ol>
     * Los nombres en mayúsculas se pasan a mayúscula inicial para que no parezcan gritos.
     * @return nombre legible y dirección (sin el nombre del lugar, si se ha extraído de ella)
     */
    static String[] nombreLegible(String nombre, String direccion, String empresa) {
        if (!esCodigo(nombre)) return new String[]{capitalizar(nombre), direccion};
        var conNombre = CODIGO_CON_NOMBRE.matcher(nombre);
        if (conNombre.matches()) return new String[]{capitalizar(conNombre.group(1)), direccion};
        int guion = direccion.indexOf(" - ");
        if (guion > 0 && guion <= 40 && direccion.substring(0, guion).chars().noneMatch(Character::isDigit)
                && !direccion.substring(guion + 3).isBlank()) {
            return new String[]{capitalizar(direccion.substring(0, guion).strip()), direccion.substring(guion + 3).strip()};
        }
        return new String[]{empresa.isBlank() ? "Punto de recarga" : empresa, direccion};
    }

    /** Un nombre es un código si está vacío o es una sola «palabra» con cifras. */
    private static boolean esCodigo(String nombre) {
        String n = nombre.strip();
        return n.isEmpty() || CODIGO_CON_NOMBRE.matcher(n).matches()
                || (n.indexOf(' ') < 0 && n.chars().anyMatch(Character::isDigit));
    }

    /**
     * Nombre comercial de la empresa: sin forma jurídica, sin el sufijo «Clientes» de las
     * comercializadoras («IBERDROLA CLIENTES S.A.U» → «Iberdrola») y con mayúscula inicial.
     */
    static String empresa(String operador) {
        String limpio = capitalizar(FORMA_JURIDICA.matcher(operador.strip()).replaceAll("").strip());
        if (limpio.endsWith(" Clientes")) limpio = limpio.substring(0, limpio.length() - " Clientes".length());
        return limpio.isEmpty() ? operador.strip() : limpio;
    }

    /**
     * Pasa un texto escrito todo en mayúsculas a mayúscula inicial («ERANOVUM E-MOBILITY» →
     * «Eranovum E-Mobility», «AJUNTAMENT D'INCA» → «Ajuntament d'Inca»). Conserva en mayúsculas las palabras de una o dos letras (siglas como
     * «X» o «BP») salvo los enlaces («de», «la»…). Un texto que ya tiene minúsculas no se toca.
     */
    static String capitalizar(String texto) {
        if (texto.chars().anyMatch(Character::isLowerCase)) return texto;
        var resultado = new StringBuilder(texto.length());
        boolean primera = true;
        for (var palabra : texto.toLowerCase(Locale.ROOT).split(" ")) {
            if (!resultado.isEmpty()) resultado.append(' ');
            if (palabra.isEmpty()) continue;
            if (ENLACES.contains(palabra)) {
                resultado.append(primera ? Character.toUpperCase(palabra.charAt(0)) + palabra.substring(1) : palabra);
            } else if (palabra.length() <= 2 && palabra.chars().allMatch(Character::isLetter)) {
                resultado.append(palabra.toUpperCase(Locale.ROOT));
            } else {
                // Mayúscula al principio y tras guion, apóstrofo, punto, paréntesis o barra: «e-mobility» → «E-Mobility».
                // Las elisiones van en minúscula dentro del nombre: «Ajuntament d'Inca».
                boolean inicio = primera || !(palabra.startsWith("d'") || palabra.startsWith("l'"));
                for (char c : palabra.toCharArray()) {
                    resultado.append(inicio ? Character.toUpperCase(c) : c);
                    inicio = c == '-' || c == '\'' || c == '.' || c == '(' || c == '/';
                }
            }
            primera = false;
        }
        return resultado.toString();
    }

    /** Resumen del horario de un sitio que abre siempre. */
    static final String ABIERTO_SIEMPRE = "24 h todos los días";
    /** Día y horario tal como los publica la fuente: «Lunes (08:30 - 17:30)». */
    private static final Pattern DIA_HORARIO = Pattern.compile(
            "(Lunes|Martes|Mi[eé]rcoles|Jueves|Viernes|S[aá]bado|Domingo)\\s*\\((\\d{1,2}:\\d{2})\\s*-\\s*(\\d{1,2}:\\d{2})\\)");
    private static final String[] INICIALES = {"L", "M", "X", "J", "V", "S", "D"};
    private static final String CERRADO = "cerrado";

    /**
     * Resume el horario de la fuente, que llega con los días desordenados («Miercoles (00:00 - 23:59)
     * Lunes (00:00 - 23:59)…»): ordena los días, agrupa los consecutivos con el mismo horario y usa
     * «24 h» para el día completo. Ejemplos: «24 h todos los días», «L-V 08:30-17:30 · S-D 24 h».
     *
     * <p>La fuente usa «00:00 - 00:00» de dos formas: en todos los días a la vez (sin horario
     * informado) y en algunos días de sitios que abren otros días (cerrado). En el primer caso se
     * devuelve vacío, para no afirmar nada dudoso; en el segundo se indica «cerrado». Un día con
     * varios tramos los conserva en orden («L 08:00-14:00 y 16:00-20:00»). Un texto sin el formato
     * esperado se devuelve tal cual, y un resumen ya hecho no cambia.
     */
    static String resumirHorario(String texto) {
        var tramos = new ArrayList<SortedSet<String>>(7);
        for (int i = 0; i < 7; i++) tramos.add(new TreeSet<>());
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
            if (inicio.equals("00:00") && (fin.equals("23:59") || fin.equals("24:00"))) tramos.get(dia).add("24 h");
            else tramos.get(dia).add(inicio.equals(fin) ? CERRADO : inicio + "-" + fin);
            alguno = true;
        }
        if (!alguno) return texto.strip();
        var porDia = new String[7];
        for (int i = 0; i < 7; i++) {
            var delDia = tramos.get(i);
            if (delDia.size() > 1) delDia.remove(CERRADO);
            if (!delDia.isEmpty()) porDia[i] = delDia.contains("24 h") ? "24 h" : String.join(" y ", delDia);
        }
        if (Arrays.stream(porDia).allMatch(h -> h != null && h.equals(porDia[0]))) {
            return porDia[0].equals(CERRADO) ? "" : porDia[0].equals("24 h") ? ABIERTO_SIEMPRE : porDia[0] + " todos los días";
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
        return String.join(" · ", grupos).intern();
    }

    /** Datos de un conector mientras se lee. */
    private static final class BorradorConector {
        String tipo = "";
        String modo = "";
        String formato = "";
        double vatios = Double.NaN;

        PuntoRecarga.Conector construir() {
            double kw = Double.isFinite(vatios) && vatios > 0 ? vatios / 1000 : 0;
            return new PuntoRecarga.Conector(tipo, modo.contains("DC"), formato.startsWith("cable"), kw);
        }
    }

    /**
     * Busca los puntos más cercanos a una ubicación que cumplan el modo. Recorre el catálogo una sola
     * vez conservando solo los {@value #MAX_RESULTADOS} mejores, sin ordenar la lista completa. Una
     * vez reunidos tres, descarta con una resta los puntos cuya diferencia de latitud ya los aleja
     * más que el tercero, sin calcular su distancia.
     * @param lat latitud del origen en grados
     * @param lon longitud del origen en grados
     * @param modo todos los cargadores o solo carga rápida
     * @return hasta tres puntos ordenados por distancia (siempre tres si el catálogo los tiene)
     */
    List<Resultado> cercanos(double lat, double lon, Recarga modo) {
        var mejores = new Resultado[MAX_RESULTADOS];
        int encontrados = 0;
        for (var p : puntos) {
            if (!modo.admite(p.potenciaMaxKw())) continue;
            if (encontrados == MAX_RESULTADOS
                    && Math.abs(p.latitud() - lat) * KM_POR_GRADO >= mejores[MAX_RESULTADOS - 1].distanciaKm()) continue;
            double distancia = p.distanciaKm(lat, lon);
            if (encontrados == MAX_RESULTADOS && distancia >= mejores[MAX_RESULTADOS - 1].distanciaKm()) continue;
            // Inserción ordenada en un arreglo de tres posiciones.
            int i = Math.min(encontrados, MAX_RESULTADOS - 1);
            while (i > 0 && mejores[i - 1].distanciaKm() > distancia) {
                mejores[i] = mejores[i - 1];
                i--;
            }
            mejores[i] = new Resultado(p, distancia);
            if (encontrados < MAX_RESULTADOS) encontrados++;
        }
        return List.copyOf(Arrays.asList(mejores).subList(0, encontrados));
    }

    /**
     * Sitúa en el mapa un municipio o código postal a partir de sus propios puntos de recarga.
     * @return lugar, o null si ningún punto coincide con la calidad indicada
     */
    Lugar lugar(String consulta, IndiceLugares.Nivel nivel) {
        String clave = IndiceLugares.normalizar(consulta);
        return Lugar.de(lugares.grupo(consulta, nivel), nivel != IndiceLugares.Nivel.PARECIDO,
                p -> (p.cp().equals(clave) ? clave + " " : "") + IndiceLugares.legible(p.municipio()),
                PuntoRecarga::provincia, PuntoRecarga::latitud, PuntoRecarga::longitud);
    }

    /** Resuelve el identificador guardado en un botón de mapa; null si ya no existe. */
    PuntoRecarga punto(String id) {
        return porId.get(id);
    }

    /** Fecha y hora de publicación en hora peninsular, o vacío si no se conoce. */
    String fecha() {
        return publicado == null ? "" : FORMATO_FECHA.format(publicado);
    }

    @Override
    public int tamano() {
        return puntos.size();
    }

    @Override
    public Instant publicado() {
        return publicado;
    }
}
