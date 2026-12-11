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
     * 2 km, uno rápido a 30 km, uno ultrarrápido a 60 km y uno en Ávila (05001) a unos 90 km.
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
                    """.formatted(s.id(), s.nombre(), s.horario(), s.cp(), s.municipio(), s.lat(), s.lon(), s.operador(), s.id()));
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
        var avila = datos.centro("avila");
        assertEquals(40.656, avila.latitud(), 1e-9);
        assertNotNull(datos.centro("05001"));
        assertNotNull(datos.centro("san sebastian"), "por el comienzo de un nombre compuesto");
        assertNull(datos.centro("Toledo"));
    }

    @Test void presentaLasFichasConLoMasImportante() throws Exception {
        var datos = cargadores();
        var ficha = Formato.fichaCargador(new Cargadores.Resultado(datos.punto("B1"), 30.02));
        assertTrue(ficha.startsWith("Electrolinera Sur</b>"));
        assertTrue(ficha.contains("⚡ <b>Hasta 100 kW · carga rápida</b>"));
        assertTrue(ficha.contains("30,02 km"));
        assertTrue(ficha.contains("CCS2 ×1 · 100 kW"));
        assertTrue(ficha.indexOf("CCS2") < ficha.indexOf("CHAdeMO"), "de más a menos potencia");
        assertTrue(ficha.contains("🏢 Operador Tres"));
        assertTrue(ficha.contains("24 h todos los días"));
        assertTrue(ficha.contains("💳 App · Tarjeta bancaria"));
        assertTrue(ficha.contains("☕ Junto a: cafetería"));

        var lento = Formato.fichaCargador(new Cargadores.Resultado(datos.punto("A1"), 1));
        assertTrue(lento.contains("🐢 <b>Hasta 7,4 kW · carga lenta</b>"));
        assertTrue(lento.contains("Schuko ×1 · 3,7 kW · <i>trae tu cable</i>"));

        assertEquals("L-V 08:00-22:00 · S-D 10:00-14:00", Formato.horario(datos.punto("A2").horario()));
        assertEquals("Abierto según temporada", Formato.horario("Abierto según temporada"));
        assertEquals("L-V 09:00-21:30 · S-D cerrado", Formato.horario("Lunes (09:00 - 21:30) Martes (09:00 - 21:30) "
                + "Miercoles (09:00 - 21:30) Jueves (09:00 - 21:30) Viernes (09:00 - 21:30) Sabado (00:00 - 00:00) Domingo (00:00 - 00:00)"));
        assertEquals("", Formato.horario(TODOS_LOS_DIAS_24H.replace("23:59", "00:00")), "sin horario informado");
        assertEquals("🚀 <b>Hasta 350 kW · carga ultrarrápida</b>", Formato.clasePotencia(350));
        assertEquals("🔋 <b>Hasta 22 kW · carga semirrápida</b>", Formato.clasePotencia(22));
    }
}
