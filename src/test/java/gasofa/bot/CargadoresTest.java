package gasofa.bot;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba la lectura del XML oficial de puntos de recarga (DATEX II), la búsqueda de los tres más
 * cercanos y la presentación de sus fichas.
 *
 * @author Moisés Pita Merino
 */
class CargadoresTest {
    /**
     * Datos de un sitio para generar el XML de prueba.
     * @param conectores cada uno como «tipo,modo,formato,vatios»
     */
    record Sitio(String id, String nombre, String operador, String cp, String municipio, double lat, double lon,
                 String horario, String... conectores) {}

    /**
     * Catálogo de ejemplo alrededor de Madrid (40, -3): un cargador lento a 1 km, uno semirrápido a
     * 2 km, uno rápido a 30 km, uno ultrarrápido a 60 km y uno en Ávila (05001) a unos 90 km. Todos
     * admiten tarjeta bancaria; el de Ávila (identificador «C…») tiene el registro actualizado en
     * 2022 y los demás, de noviembre de 2026.
     */
    static Cargadores cargadores() throws IOException {
        return leer(xml("2026-12-11T13:21:07.805+01:00",
                new Sitio("A1", "Garaje Lento", "Operador Uno", "28001", "Madrid", 40.009, -3, TODOS_LOS_DIAS_24H,
                        "domesticF,mode2AC1p,socket,3700", "iec62196T2,mode3AC3p,socket,7400"),
                new Sitio("A2", "Centro Comercial", "Operador Dos", "28002", "Madrid", 40.018, -3,
                        "Lunes (08:00 - 22:00) Martes (08:00 - 22:00) Miercoles (08:00 - 22:00) Jueves (08:00 - 22:00) "
                                + "Viernes (08:00 - 22:00) Sabado (10:00 - 14:00) Domingo (10:00 - 14:00)",
                        "iec62196T2,mode3AC3p,socket,22000", "iec62196T2,mode3AC3p,socket,22000"),
                new Sitio("B1", "Electrolinera Sur", "Operador Tres", "28900", "Getafe", 40.27, -3, TODOS_LOS_DIAS_24H,
                        "iec62196T2COMBO,mode4DC,cableMode3,100000", "chademo,mode4DC,cableMode3,50000"),
                new Sitio("B2", "Hub Autovía", "Operador Tres", "28700", "San Sebastián de los Reyes", 40.54, -3, "",
                        "iec62196T2COMBO,mode4DC,cableMode3,350000"),
                new Sitio("C1", "Plaza Ávila", "Operador Cuatro", "5001", "Ávila", 40.656, -4.70, "",
                        "iec62196T2,mode3AC3p,socket,11000")));
    }

    static final String TODOS_LOS_DIAS_24H = "Jueves (00:00 - 23:59) Lunes (00:00 - 23:59) Martes (00:00 - 23:59) "
            + "Miercoles (00:00 - 23:59) Viernes (00:00 - 23:59) Sabado (00:00 - 23:59) Domingo (00:00 - 23:59) ";

    static Cargadores leer(String xml) throws IOException {
        return Cargadores.leer(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    /** Genera un documento con la misma estructura y espacios de nombres que el publicado. */
    static String xml(String publicado, Sitio... sitios) {
        var texto = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?><d2:payload xmlns:d2="http://datex2.eu/schema/3/d2Payload" \
                xsi:type="egi:EnergyInfrastructureTablePublication" xmlns:com="http://datex2.eu/schema/3/common" \
                xmlns:loc="http://datex2.eu/schema/3/locationReferencing" xmlns:egi="http://datex2.eu/schema/3/energyInfrastructure" \
                xmlns:fac="http://datex2.eu/schema/3/facilities" xmlns:locx="http://datex2.eu/schema/3/locationExtension" \
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                <com:publicationTime>%s</com:publicationTime>
                <egi:energyInfrastructureTable id="ELECTROLINERAS">
                """.formatted(publicado));
        for (var s : sitios) {
            texto.append("""
                    <egi:energyInfrastructureSite id="%s"><fac:name><com:values><com:value lang="es">%s</com:value></com:values></fac:name>
                    <fac:lastUpdated>%s</fac:lastUpdated>
                    <fac:accessibility xsi:nil="true"/>
                    <fac:operatingHours><fac:label>%s</fac:label></fac:operatingHours>
                    <fac:locationReference xsi:type="loc:PointLocation"><loc:_locationReferenceExtension><loc:facilityLocation><locx:address>
                    <locx:postcode>%s</locx:postcode>
                    <locx:addressLine order="1"><locx:type>generalTextLine</locx:type><locx:text><com:values><com:value lang="es">Dirección: Calle Mayor 1</com:value></com:values></locx:text></locx:addressLine>
                    <locx:addressLine order="2"><locx:type>generalTextLine</locx:type><locx:text><com:values><com:value lang="es">Municipio: %s</com:value></com:values></locx:text></locx:addressLine>
                    <locx:addressLine order="3"><locx:type>generalTextLine</locx:type><locx:text><com:values><com:value lang="es">Provincia: Madrid</com:value></com:values></locx:text></locx:addressLine>
                    </locx:address></loc:facilityLocation></loc:_locationReferenceExtension>
                    <loc:coordinatesForDisplay><loc:latitude>%s</loc:latitude><loc:longitude>%s</loc:longitude></loc:coordinatesForDisplay></fac:locationReference>
                    <fac:operator id="ES*1"><fac:name><com:values><com:value lang="es">%s</com:value></com:values></fac:name></fac:operator>
                    <fac:supplementalFacility><fac:serviceFacilityType>cafe</fac:serviceFacilityType></fac:supplementalFacility>
                    <egi:typeOfSite>openSpace</egi:typeOfSite>
                    <egi:energyInfrastructureStation id="%s_1">
                    <egi:authenticationAndIdentificationMethods>apps</egi:authenticationAndIdentificationMethods>
                    <egi:authenticationAndIdentificationMethods>creditCard</egi:authenticationAndIdentificationMethods>
                    <egi:authenticationAndIdentificationMethods>debitCard</egi:authenticationAndIdentificationMethods>
                    """.formatted(s.id(), s.nombre(),
                    s.id().startsWith("C") ? "2022-05-01T10:00:00.000+02:00" : "2026-11-01T10:00:00.000+01:00", s.horario(), s.cp(), s.municipio(), s.lat(), s.lon(), s.operador(), s.id()));
            for (var c : s.conectores()) {
                var partes = c.split(",");
                texto.append("""
                        <egi:refillPoint xsi:type="egi:ElectricChargingPoint" id="P"><fac:name><com:values><com:value lang="es">ES*1*P</com:value></com:values></fac:name>
                        <egi:connector><egi:connectorType>%s</egi:connectorType><egi:chargingMode>%s</egi:chargingMode>
                        <egi:connectorFormat>%s</egi:connectorFormat><egi:maxPowerAtSocket>%s</egi:maxPowerAtSocket></egi:connector></egi:refillPoint>
                        """.formatted(partes[0], partes[1], partes[2], partes[3]));
            }
            texto.append("</egi:energyInfrastructureStation></egi:energyInfrastructureSite>\n");
        }
        return texto.append("</egi:energyInfrastructureTable></d2:payload>").toString();
    }

    @Test void leeLosCamposDeCadaSitio() throws Exception {
        var datos = cargadores();
        assertEquals(5, datos.tamano());
        assertEquals("11/12/2026 13:21", datos.fecha());
        var lento = datos.punto("A1");
        assertEquals("Garaje Lento", lento.nombre());
        assertEquals("Operador Uno", lento.operador());
        assertEquals("Calle Mayor 1", lento.direccion());
        assertEquals("Madrid", lento.municipio());
        assertEquals("Madrid", lento.provincia());
        assertEquals(2, lento.puntos());
        assertEquals(7.4, lento.potenciaMaxKw(), 1e-9);
        assertEquals("openSpace", lento.tipoSitio());
        assertTrue(lento.pagos().contains("apps"));
        assertEquals(java.util.List.of("cafe"), lento.servicios());
        assertFalse(lento.conectores().getFirst().conCable());
        var rapido = datos.punto("B1").conectores().getFirst();
        assertTrue(rapido.continua());
        assertTrue(rapido.conCable());
        assertEquals("05001", datos.punto("C1").cp(), "repone el cero inicial del código postal");
    }

    @Test void rechazaDocumentosSinPuntosValidosYEntidadesExternas() {
        assertThrows(IOException.class, () -> leer("<a/>"));
        assertThrows(IOException.class, () -> leer("no es xml"));
        assertThrows(IOException.class, () -> leer(xml("2026-12-11T13:21:07+01:00",
                new Sitio("X", "Sin coordenadas", "Op", "28001", "Madrid", Double.NaN, Double.NaN, "",
                        "iec62196T2,mode3AC3p,socket,7400"))));
        // Un documento con una DTD externa (ataque XXE) se rechaza en lugar de seguir la referencia.
        assertThrows(IOException.class, () -> leer("""
                <?xml version="1.0"?><!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/passwd">]><a>&x;</a>"""));
    }

    /** El radio se adapta: siempre se obtienen tres puntos, aunque el tercero esté lejos. */
    @Test void devuelveSiempreLosTresMasCercanos() throws Exception {
        var datos = cargadores();
        var todos = datos.cercanos(40, -3, Recarga.TODAS);
        assertEquals(java.util.List.of("A1", "A2", "B1"), todos.stream().map(r -> r.punto().id()).toList());
        assertEquals(1, todos.getFirst().distanciaKm(), 0.05);
        assertTrue(todos.get(1).distanciaKm() <= todos.get(2).distanciaKm());

        var rapidos = datos.cercanos(40, -3, Recarga.RAPIDA);
        assertEquals(java.util.List.of("B1", "B2"), rapidos.stream().map(r -> r.punto().id()).toList(),
                "solo hay dos de 50 kW o más: se devuelven los que haya");

        var lejos = datos.cercanos(43, -8, Recarga.TODAS);
        assertEquals(3, lejos.size(), "aunque estén a cientos de kilómetros");
    }

    @Test void situaUnLugarPorSusPuntos() throws Exception {
        var datos = cargadores();
        assertEquals(40.656, Lugar.resolver("avila", datos, null).centro().latitud(), 1e-9);
        assertEquals("05001 Ávila", Lugar.resolver("05001", datos, null).nombre());
        var compuesto = Lugar.resolver("san sebastian", datos, null);
        assertEquals("San Sebastián de los Reyes", compuesto.nombre(), "por el comienzo de un nombre compuesto");
        assertFalse(compuesto.exacto());
        assertNull(Lugar.resolver("Toledo", datos, null));
    }

    /**
     * En carga rápida solo cuentan los puntos de 50 kW o más: un sitio con un punto rápido y tres
     * lentos no ofrece alternativa si el rápido está ocupado. El umbral se aplica antes de redondear
     * y dos conectores del mismo punto cuentan una vez.
     */
    @Test void elMargenDeCargaRapidaSoloCuentaLosPuntosRapidos() throws Exception {
        String xml = xml("2026-12-11T13:00:00+01:00",
                new Sitio("M1", "Mixto", "Op", "28001", "Madrid", 40, -3, TODOS_LOS_DIAS_24H,
                        "iec62196T2COMBO,mode4DC,cableMode3,50000", "iec62196T2,mode3AC3p,socket,49999",
                        "iec62196T2,mode3AC3p,socket,22000", "iec62196T2,mode3AC3p,socket,22000"),
                new Sitio("M2", "Doble", "Op", "28001", "Madrid", 40.01, -3, "",
                        "iec62196T2COMBO,mode4DC,cableMode3,50000", "chademo,mode4DC,cableMode3,50000"));
        // Une los dos puntos de M2 en uno solo con dos conectores.
        int segundo = xml.indexOf("id=\"M2\"");
        String union = xml.substring(0, segundo) + xml.substring(segundo).replaceFirst(
                "</egi:connector></egi:refillPoint>\\s*<egi:refillPoint.*?</fac:name>", "</egi:connector>");
        var datos = leer(union);
        var mixto = datos.punto("M1");
        assertEquals(4, mixto.puntos());
        assertEquals(1, mixto.puntosRapidos());
        assertEquals(Margen.de(4, true, true, true), mixto.margen(Recarga.TODAS));
        assertEquals(Margen.de(1, true, true, true), mixto.margen(Recarga.RAPIDA));
        var resultado = new Cargadores.Resultado(mixto, 1);
        assertTrue(Formato.fichaCargador(1, resultado, Recarga.RAPIDA).contains(" · 1 punto rápido de 4"));
        assertTrue(Formato.fichaCargador(1, resultado, Recarga.TODAS).contains(" · 4 puntos de carga"));
        var doble = datos.punto("M2");
        assertEquals(1, doble.puntos());
        assertEquals(2, doble.conectores().size());
        assertEquals(1, doble.puntosRapidos());
        assertTrue(Formato.fichaCargador(1, new Cargadores.Resultado(doble, 1), Recarga.RAPIDA).contains(" · 1 punto de carga"));
    }

    /** Un día con dos tramos conserva ambos, en orden, y solo se agrupa con días iguales. */
    @Test void conservaLosHorariosPartidos() {
        assertEquals("L 08:00-14:00 y 16:00-20:00",
                Cargadores.resumirHorario("Lunes (16:00 - 20:00) Lunes (8:00 - 14:00)"));
        assertEquals("L-M 08:00-14:00 y 16:00-20:00 · X 08:00-14:00", Cargadores.resumirHorario(
                "Lunes (08:00 - 14:00) Lunes (16:00 - 20:00) Martes (08:00 - 14:00) Martes (16:00 - 20:00) Miercoles (08:00 - 14:00)"));
        assertEquals("L 24 h", Cargadores.resumirHorario("Lunes (08:00 - 14:00) Lunes (00:00 - 23:59)"));
        assertEquals("L 08:00-14:00", Cargadores.resumirHorario("Lunes (00:00 - 00:00) Lunes (08:00 - 14:00)"));
    }

    @Test void presentaLasFichasConLoMasImportante() throws Exception {
        var datos = cargadores();
        var ficha = Formato.fichaCargador(1, new Cargadores.Resultado(datos.punto("B1"), 30.02), Recarga.TODAS);
        assertEquals("""
                <blockquote>🥇 <b>1. Electrolinera Sur</b>
                ⚡ <b>Rápida · 100 kW</b> · a <b>30,02 km</b>
                <b>CCS2</b> 1 × 100 kW · <b>CHAdeMO</b> 1 × 50 kW
                ●●● Margen alto · 2 puntos de carga · Operador Tres
                📍 Calle Mayor 1, 28900 Getafe (Madrid)
                <i>Abierto 24 h todos los días</i>
                <i>Pago con app o tarjeta bancaria · Al aire libre, junto a cafetería</i></blockquote>""", ficha);
        long emojis = ficha.substring(ficha.indexOf('\n')).codePoints()
                .filter(c -> c > 0x2000 && c != '●' && c != '○' && c != '×').count();
        assertTrue(emojis <= 2, "solo potencia y dirección llevan icono debajo del título");

        var lento = Formato.fichaCargador(1, new Cargadores.Resultado(datos.punto("A1"), 1), Recarga.TODAS);
        assertTrue(lento.contains("🐢 <b>Lenta · 7,4 kW</b>"));
        assertTrue(lento.contains("<b>Schuko</b> 1 × 3,7 kW <i>(lleva tu cable)</i>"));
        assertTrue(lento.contains("Horario") == false && lento.contains("Abierto 24 h"));
        var centro = Formato.fichaCargador(1, new Cargadores.Resultado(datos.punto("A2"), 2), Recarga.TODAS);
        assertTrue(centro.contains("<i>Horario · L-V 08:00-22:00 · S-D 10:00-14:00</i>"));

        assertEquals("L-V 08:00-22:00 · S-D 10:00-14:00", datos.punto("A2").horario());
        assertEquals(datos.punto("A2").horario(), Cargadores.resumirHorario(datos.punto("A2").horario()), "un resumen no cambia");
        assertEquals("Abierto según temporada", Cargadores.resumirHorario("Abierto según temporada"));
        assertEquals("L-V 09:00-21:30 · S-D cerrado", Cargadores.resumirHorario("Lunes (09:00 - 21:30) Martes (09:00 - 21:30) "
                + "Miercoles (09:00 - 21:30) Jueves (09:00 - 21:30) Viernes (09:00 - 21:30) Sabado (00:00 - 00:00) Domingo (00:00 - 00:00)"));
        assertEquals("", Cargadores.resumirHorario(TODOS_LOS_DIAS_24H.replace("23:59", "00:00")), "sin horario informado");
        assertEquals("🚀 <b>Ultrarrápida · 350 kW</b>", Formato.clasePotencia(350));
        assertEquals("🔋 <b>Semirrápida · 22 kW</b>", Formato.clasePotencia(22));
        assertEquals("app", Formato.pagos(new java.util.LinkedHashSet<>(java.util.List.of("apps"))));
        assertEquals("a&lt;b&amp;c o app", Formato.pagos(new java.util.LinkedHashSet<>(java.util.List.of("a<b&c", "apps"))),
                "un código desconocido no rompe el HTML");
        assertEquals("Junto a cafetería y tienda", Formato.entorno("", java.util.List.of("cafe", "shop", "cafe")));
    }

    /**
     * El margen suma puntos de carga, pago con tarjeta, apertura 24 h y registro reciente; un
     * registro antiguo se indica en la ficha.
     */
    @Test void calculaElMargenConLosDatosOficiales() throws Exception {
        assertEquals(Margen.BAJO, Margen.de(1, false, false, true));
        assertEquals(Margen.MEDIO, Margen.de(2, false, false, true));
        assertEquals(Margen.MEDIO, Margen.de(4, false, false, false));
        assertEquals(Margen.ALTO, Margen.de(4, false, false, true));
        assertEquals(Margen.ALTO, Margen.de(1, true, true, true));

        var datos = cargadores();
        assertEquals(Margen.ALTO, datos.punto("A1").margen(Recarga.TODAS), "2 puntos, tarjeta, 24 h y registro reciente");
        assertEquals(Margen.MEDIO, datos.punto("B2").margen(Recarga.TODAS), "1 punto, tarjeta, registro reciente, sin horario");
        var avila = datos.punto("C1");
        assertFalse(avila.registroReciente());
        assertEquals(Margen.BAJO, avila.margen(Recarga.TODAS), "1 punto y tarjeta, pero registro de 2022");
        var ficha = Formato.fichaCargador(1, new Cargadores.Resultado(avila, 90), Recarga.TODAS);
        assertTrue(ficha.contains("●○○ Margen bajo · 1 punto de carga"));
        assertTrue(ficha.endsWith(" · registro actualizado en 2022</i></blockquote>"), ficha);
        assertFalse(Formato.fichaCargador(1, new Cargadores.Resultado(datos.punto("A1"), 1), Recarga.TODAS).contains("registro"));
    }

    /**
     * Muchos sitios oficiales se llaman con un código interno del operador: se sustituye por un
     * nombre legible sacado de la dirección, del propio código o del operador.
     */
    @Test void sustituyeLosNombresQueSonCodigos() {
        assertArrayEquals(new String[]{"Repsol", "C. Alto Del Retiro, Sn, 28051"},
                Cargadores.nombreLegible("62031026110006", "Repsol - C. Alto Del Retiro, Sn, 28051", "Endesa X Way"));
        assertArrayEquals(new String[]{"Iberdrola", "N-301,32"},
                Cargadores.nombreLegible("MU-Murcia-050", "N-301,32", "Iberdrola"));
        assertArrayEquals(new String[]{"Piscina Municipal", "C/ Gabriel Alomar,4"},
                Cargadores.nombreLegible("ES*INC*E PISCINA MUNICIPAL", "C/ Gabriel Alomar,4", "Ajuntament d'Inca"));
        assertArrayEquals(new String[]{"Ajuntament des Castell", "Carrer de s'Escola, SN"},
                Cargadores.nombreLegible("ES*CAS*3", "Carrer de s'Escola, SN", "Ajuntament des Castell"));
        assertArrayEquals(new String[]{"Parking Saba Plaza Mostenses", "Plaza De Los Mostenses"},
                Cargadores.nombreLegible("Parking Saba Plaza Mostenses", "Plaza De Los Mostenses", "Op"),
                "un nombre normal no se toca");
        assertArrayEquals(new String[]{"Endesa X Way", "N-6 - Km 5"},
                Cargadores.nombreLegible("6201", "N-6 - Km 5", "Endesa X Way"), "un prefijo con cifras no es un nombre");

        assertEquals("Endesa X Way", Cargadores.empresa("ENDESA X WAY, S.L."));
        assertEquals("Iberdrola", Cargadores.empresa("IBERDROLA CLIENTES S.A.U"));
        assertEquals("Etecnic Movilidad Electrica", Cargadores.empresa("Etecnic Movilidad Electrica, SRL"));
        assertEquals("Tesla Spain", Cargadores.empresa("Tesla Spain SLU"));
        assertEquals("Eranovum E-Mobility", Cargadores.empresa("ERANOVUM E-MOBILITY, S.L."));
        assertEquals("Ajuntament d'Inca", Cargadores.empresa("AJUNTAMENT D'INCA"));
        assertEquals("Zunder", Cargadores.empresa("ZUNDER"));
        assertEquals("Araba/Álava", Cargadores.capitalizar("ARABA/ÁLAVA"));
        assertEquals("La Laguna", Cargadores.capitalizar("LA LAGUNA"));
    }
}
