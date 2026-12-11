package gasofa.bot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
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
     * Kilómetros por grado de latitud, redondeado a la baja. La diferencia de latitud multiplicada
     * por este valor nunca supera la distancia real, así que sirve para descartar puntos sin
     * calcular la distancia completa.
     */
    private static final double KM_POR_GRADO = 111.19;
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
                        if (sitio != null) sitio.puntos++;
                        pila.push(nombre);
                    }
                    case "connector" -> {
                        conector = new BorradorConector();
                        pila.push(nombre);
                    }
                    case "publicationTime" -> publicado = instante(xml.getElementText());
                    case "value", "label", "postcode", "latitude", "longitude", "typeOfSite",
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
                    if (sitio != null) sitio.conectores.add(conector.construir());
                    conector = null;
                } else if (nombre.equals("energyInfrastructureSite") && sitio != null) {
                    var punto = sitio.construir();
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
            case "postcode" -> sitio.cp = texto;
            case "latitude" -> sitio.latitud = numero(texto);
            case "longitude" -> sitio.longitud = numero(texto);
            case "typeOfSite" -> sitio.tipoSitio = texto;
            case "authenticationAndIdentificationMethods" -> sitio.pagos.add(texto);
            case "serviceFacilityType" -> sitio.servicios.add(texto);
            case "type" -> {
                if (antecesor(pila, 0).equals("associatedFacility")) sitio.servicios.add(texto);
            }
            default -> {
                if (conector == null) return;
                switch (nombre) {
                    case "connectorType" -> conector.tipo = texto;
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
        int puntos;
        final List<PuntoRecarga.Conector> conectores = new ArrayList<>();
        final Set<String> pagos = new LinkedHashSet<>();
        final List<String> servicios = new ArrayList<>();

        Borrador(String id) {
            this.id = id == null ? "" : id.strip();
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
         * el cero inicial de los códigos postales que la fuente publica como número (7011 → 07011).
         */
        PuntoRecarga construir() {
            if (!Geo.validas(latitud, longitud) || (latitud == 0 && longitud == 0) || conectores.isEmpty()) {
                return null;
            }
            boolean sinCeroInicial = cp.length() == 4 && cp.chars().allMatch(Character::isDigit);
            String codigo = sinCeroInicial ? "0" + cp : cp;
            String identificador = id.isEmpty()
                    ? UUID.nameUUIDFromBytes((latitud + "|" + longitud + "|" + nombre).getBytes(StandardCharsets.UTF_8)).toString()
                    : id;
            double maxima = 0;
            for (var c : conectores) maxima = Math.max(maxima, c.potenciaKw());
            return new PuntoRecarga(identificador, nombre.isEmpty() ? operador : nombre, operador, direccion,
                    municipio, provincia, codigo, horario, latitud, longitud, Math.max(puntos, 1), conectores,
                    pagos, tipoSitio, servicios, maxima);
        }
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
     * @return centro del lugar, o null si no tiene ningún punto
     */
    Geo.Coordenadas centro(String consulta) {
        return Geo.centro(lugares.mejorGrupo(consulta), PuntoRecarga::latitud, PuntoRecarga::longitud);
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
