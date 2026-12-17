package gasofa.bot;

import java.io.IOException;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static gasofa.bot.Combustible.*;

/**
 * Pruebas de lectura, selección geográfica y ordenación con datos locales controlados.
 *
 * @author Moisés Pita Merino
 */
class CatalogoTest {
    /**
     * Construye estaciones con empates, carburantes ausentes y valores inválidos para probar los
     * límites de la búsqueda.
     */
    static Catalogo catalogo() throws IOException {
        return Catalogo.leer(new StringReader("""
                {"Fecha":"20/11/2026","ListaEESSPrecio":[
                  {"Rótulo":"Lejos","Latitud":"40,03","Longitud (WGS84)":"-3","Municipio":"Ávila",
                   "C.P.":"05001","Precio Gasoleo A":"1,10","Precio Gasolina 98 E5":"1,55"},
                  {"Rótulo":"Norte","Latitud":"40,02","Longitud (WGS84)":"-3","Municipio":"Ávila",
                   "C.P.":"05001","Precio Gasoleo A":"1,40","Precio Gasolina 95 E5":"1,5"},
                  {"Rótulo":"Centro","Latitud":"40","Longitud (WGS84)":"-3","Localidad":"San-José",
                   "C.P.":"05002","Precio Gasoleo A":"1,400","Precio Gasolina 95 E5":""},
                  {"Rótulo":"Diagonal","Latitud":"40,019","Longitud (WGS84)":"-2,981","Localidad":"San-José",
                   "Precio Gasoleo A":"1,00","Precio Gasolina 95 E5":"-1"},
                  {"Rótulo":"Solo 95","Latitud":"40","Longitud (WGS84)":"-3","Localidad":"San-José",
                   "Precio Gasoleo A":"error","Precio Gasolina 95 E5":"1,3"},
                  {"Rótulo":"Fuera del radio","Latitud":"40,08","Longitud (WGS84)":"-3","Precio Gasoleo A":"0,90"},
                  {"Latitud":"NaN","Longitud (WGS84)":"0","Precio Gasoleo A":"0,01"},
                  {"Rótulo":"Sin coordenadas","Latitud":"0","Longitud (WGS84)":"0","Localidad":"San-José","Precio Gasoleo A":"0,01"}]}
                """));
    }

    /**
     * Verifica que el precio se compara dentro del radio elegido y que el empate favorece a la
     * estación más próxima.
     */
    @Test void comparaDentroDelPrimerRadioYOrdenaLosEmpatesPorDistancia() throws IOException {
        var encontrados = catalogo().cercanas(40, -3, DIESEL);
        assertEquals(java.util.List.of("Diagonal", "Lejos", "Centro"),
                encontrados.stream().map(r -> r.estacion().nombre()).toList());
        assertEquals(0, encontrados.getLast().distanciaKm(), 0.005);
    }

    /**
     * Comprueba la ampliación del radio y el resultado vacío cuando se supera la distancia máxima.
     */
    @Test void ampliaElRadioSoloSiFaltaElCarburante() throws IOException {
        assertEquals("Lejos", catalogo().cercanas(40, -3, GASOLINA98).getFirst().estacion().nombre());
        assertTrue(catalogo().cercanas(42, -3, DIESEL).isEmpty());
    }

    /**
     * Comprueba las variantes de nombres y que la consulta postal conserva los ceros iniciales.
     */
    @Test void admiteAcentosGuionesErroresYCerosIniciales() throws IOException {
        var catalogo = catalogo();
        for (var lugar : java.util.List.of("san jose", "San-José", "san josa")) {
            assertEquals("Solo 95", catalogo.porLugar(lugar, GASOLINA95).getFirst().estacion().nombre());
        }
        assertEquals("Lejos", catalogo.porLugar("avila", DIESEL).getFirst().estacion().nombre());
        assertEquals("Centro", catalogo.porLugar("05002", DIESEL).getFirst().estacion().nombre());
        assertTrue(catalogo.porLugar("05002", GASOLINA95).isEmpty());
        assertTrue(catalogo.porLugar("5002", DIESEL).isEmpty());
    }

    /**
     * Las fuentes escriben el artículo al final («Coruña (A)», «Ejido, El») y los nombres bilingües
     * con barra («Alicante/Alacant»); los usuarios los escriben de la forma habitual.
     */
    @Test void encuentraNombresConArticuloYBilingues() throws IOException {
        var catalogo = Catalogo.leer(new StringReader("""
                {"Fecha":"","ListaEESSPrecio":[
                  {"Rótulo":"Coruña","Latitud":"43,3","Longitud (WGS84)":"-8,4","Municipio":"Coruña (A)","Provincia":"CORUÑA (A)","Precio Gasoleo A":"1"},
                  {"Rótulo":"Ejido","Latitud":"36,7","Longitud (WGS84)":"-2,8","Municipio":"Ejido (El)","Provincia":"ALMERÍA","Precio Gasoleo A":"1"},
                  {"Rótulo":"Alicante","Latitud":"38,3","Longitud (WGS84)":"-0,5","Municipio":"Alicante/Alacant","Provincia":"ALICANTE","Precio Gasoleo A":"1"},
                  {"Rótulo":"Hospitalet","Latitud":"41,3","Longitud (WGS84)":"2,1","Municipio":"Hospitalet de Llobregat (L')","Precio Gasoleo A":"1"},
                  {"Rótulo":"Elche","Latitud":"38,2","Longitud (WGS84)":"-0,7","Municipio":"Elche/Elx","Precio Gasoleo A":"1"},
                  {"Rótulo":"Sierra","Latitud":"38,4","Longitud (WGS84)":"-2","Municipio":"Elche de la Sierra","Precio Gasoleo A":"1"},
                  {"Rótulo":"Palmas","Latitud":"28,1","Longitud (WGS84)":"-15,4","Municipio":"Palmas de Gran Canaria (Las)","Precio Gasoleo A":"1"}]}"""));
        var esperados = java.util.Map.of("A Coruña", "Coruña", "coruña", "Coruña", "El Ejido", "Ejido", "Alicante", "Alicante",
                "alacant", "Alicante", "L'Hospitalet de Llobregat", "Hospitalet", "L’Hospitalet", "Hospitalet",
                "Elche", "Elche", "Las Palmas", "Palmas", "Coruña (A)", "Coruña");
        esperados.forEach((consulta, rotulo) -> assertEquals(java.util.List.of(rotulo),
                catalogo.porLugar(consulta, DIESEL).stream().map(r -> r.estacion().nombre()).toList(), consulta));
        assertEquals("Las Palmas de Gran Canaria", Lugar.resolver("Las Palmas", null, catalogo).nombre());
        assertFalse(Lugar.resolver("Las Palmas", null, catalogo).corrige("Las Palmas"), "completar no es corregir");
        var lugar = Lugar.resolver("coruña", null, catalogo);
        assertEquals("A Coruña", lugar.descripcion(), "nombre habitual y sin repetir la provincia");
        assertEquals("El Ejido (Almería)", Lugar.resolver("el ejido", null, catalogo).descripcion());
    }

    /**
     * Al situar un lugar, un municipio gana a las aldeas homónimas, entre provincias se elige la que
     * tiene más estaciones y unas coordenadas equivocadas no desplazan el centro.
     */
    @Test void situaElLugarSinMezclarHomonimosNiErroresDeCoordenadas() throws IOException {
        String fila = "{\"Latitud\":\"%s\",\"Longitud (WGS84)\":\"%s\",\"Localidad\":\"%s\",\"Municipio\":\"%s\",\"Provincia\":\"%s\",\"Precio Gasoleo A\":\"1\"}";
        var catalogo = Catalogo.leer(new StringReader("{\"ListaEESSPrecio\":[" + String.join(",",
                fila.formatted("39,5", "-2,7", "BELMONTE", "Belmonte", "CUENCA"),
                fila.formatted("43,2", "-6,2", "BELMONTE", "Miranda", "ASTURIAS"),
                fila.formatted("43,2", "-6,2", "BELMONTE", "Miranda", "ASTURIAS"),
                fila.formatted("38,1", "-4,9", "VISO (EL)", "Viso (El)", "CÓRDOBA"),
                fila.formatted("43,3", "-5,7", "EL VISO", "Langreo", "ASTURIAS"),
                fila.formatted("41,38", "2,17", "BARCELONA", "Barcelona", "BARCELONA"),
                fila.formatted("41,40", "2,15", "BARCELONA", "Barcelona", "BARCELONA"),
                fila.formatted("28,1", "-15,4", "BARCELONA", "Barcelona", "BARCELONA"),
                fila.formatted("43,31", "-1,98", "SAN SEBASTIAN", "Donostia-San Sebastián", "GIPUZKOA"),
                fila.formatted("40,5", "-3,6", "SAN SEBASTIAN DE LOS REYES", "San Sebastián de los Reyes", "MADRID")) + "]}"));
        assertEquals("Belmonte (Cuenca)", Lugar.resolver("belmonte", null, catalogo).descripcion());
        assertEquals("El Viso (Córdoba)", Lugar.resolver("el viso", null, catalogo).descripcion());
        assertEquals(2, catalogo.porLugar("el viso", DIESEL).size(), "los precios muestran los dos, con su provincia");
        assertEquals(41.38, Lugar.resolver("barcelona", null, catalogo).centro().latitud(), 1e-9);
        assertEquals("GIPUZKOA", catalogo.porLugar("San Sebastián", DIESEL).getFirst().estacion().provincia());
        assertEquals(1, catalogo.porLugar("San Sebastián", DIESEL).size());
    }

    /**
     * Evita que una descarga vacía o incompleta se acepte como catálogo.
     */
    @Test void rechazaDescargasVaciasOTruncadas() {
        for (String json : java.util.List.of("{}", "{", "{\"ListaEESSPrecio\":[]}")) {
            assertThrows(IOException.class, () -> Catalogo.leer(new StringReader(json)));
        }
    }
}
