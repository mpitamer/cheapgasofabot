package gasofa.bot;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba el servicio de descargas (caídas, recuperación, validación y caché) con un servidor HTTP
 * local y una caché independiente en cada prueba.
 */
class ServicioDatosTest {
    @TempDir Path carpeta;

    @Test void conservaLaUltimaCopiaTrasFallosYSeRecupera() throws Exception {
        var codigo = new AtomicInteger(503);
        var cuerpo = new AtomicReference<>("error");
        var servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.createContext("/", intercambio -> {
            byte[] bytes = cuerpo.get().getBytes(StandardCharsets.UTF_8);
            try (intercambio) {
                intercambio.sendResponseHeaders(codigo.get(), bytes.length);
                intercambio.getResponseBody().write(bytes);
            }
        });
        servidor.start();
        var ruta = carpeta.resolve("descarga.json");
        var uri = URI.create("http://127.0.0.1:" + servidor.getAddress().getPort());
        try (var servicio = ServicioDatos.carburantes(ruta, uri)) {
            Files.writeString(ruta, "{");
            servicio.cargarCopia();
            servicio.refrescar();
            assertNull(servicio.actual().datos());
            assertTrue(servicio.actual().aviso().contains("no hay una copia"));
            String valido = """
                    {"Fecha":"lunes","ListaEESSPrecio":[{"Latitud":"40","Longitud (WGS84)":"-3","Precio Gasoleo A":"1,52"}]}
                    """;
            cuerpo.set(valido);
            codigo.set(200);
            servicio.refrescar();
            var ultimo = servicio.actual().datos();
            assertEquals("lunes", ultimo.fecha);
            for (String error : new String[]{"HTTP", "{", "{\"ListaEESSPrecio\":[]}"}) {
                codigo.set(error.equals("HTTP") ? 503 : 200);
                cuerpo.set(error);
                servicio.refrescar();
                assertSame(ultimo, servicio.actual().datos());
                assertTrue(servicio.actual().aviso().contains("últimos datos"));
                assertEquals(valido, Files.readString(ruta));
            }
            try (var reinicio = ServicioDatos.carburantes(ruta, uri)) {
                reinicio.cargarCopia();
                assertEquals("lunes", reinicio.actual().datos().fecha);
                assertFalse(reinicio.actual().aviso().isBlank());
            }
            cuerpo.set(valido.replace("lunes", "martes"));
            servicio.refrescar();
            assertEquals("martes", servicio.actual().datos().fecha);
            assertTrue(servicio.actual().aviso().isEmpty());
        } finally {
            servidor.stop(0);
        }
    }

    /**
     * Una respuesta que trae menos de la mitad de estaciones o datos más antiguos que los vigentes no
     * sustituye al catálogo: el Ministerio puede devolver respuestas parciales o desfasadas.
     */
    @Test void rechazaDescargasIncompletasOAnteriores() throws Exception {
        var cuerpo = new AtomicReference<String>();
        var servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.createContext("/", intercambio -> {
            byte[] bytes = cuerpo.get().getBytes(StandardCharsets.UTF_8);
            try (intercambio) {
                intercambio.sendResponseHeaders(200, bytes.length);
                intercambio.getResponseBody().write(bytes);
            }
        });
        servidor.start();
        String fila = "{\"Latitud\":\"40\",\"Longitud (WGS84)\":\"-3\",\"Precio Gasoleo A\":\"1,5\",\"IDEESS\":\"%d\"}";
        try (var servicio = ServicioDatos.carburantes(carpeta.resolve("descarga.json"),
                URI.create("http://127.0.0.1:" + servidor.getAddress().getPort()))) {
            cuerpo.set(catalogo("10/12/2026 12:00:00", 4, fila));
            assertTrue(servicio.refrescar());
            var vigente = servicio.actual().datos();

            cuerpo.set(catalogo("10/12/2026 12:30:00", 1, fila));
            assertFalse(servicio.refrescar(), "una sola estación de cuatro es una descarga incompleta");
            assertSame(vigente, servicio.actual().datos());

            cuerpo.set(catalogo("10/12/2026 11:00:00", 4, fila));
            assertFalse(servicio.refrescar(), "datos publicados antes que los vigentes");
            assertSame(vigente, servicio.actual().datos());

            cuerpo.set(catalogo("10/12/2026 13:00:00", 3, fila));
            assertTrue(servicio.refrescar());
            assertEquals("10/12/2026 13:00:00", servicio.actual().datos().fecha);
        } finally {
            servidor.stop(0);
        }
    }

    /**
     * La fuente de puntos de recarga usa el mismo servicio: pide XML comprimido, guarda la copia
     * comprimida y la lee al arrancar, publica los datos y rechaza una descarga con menos de la
     * mitad de puntos que la vigente.
     */
    @Test void descargaYValidaLosPuntosDeRecarga() throws Exception {
        var cuerpo = new AtomicReference<String>();
        var aceptado = new AtomicReference<String>();
        var servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.createContext("/", intercambio -> {
            aceptado.set(intercambio.getRequestHeaders().getFirst("Accept"));
            byte[] bytes = cuerpo.get().getBytes(StandardCharsets.UTF_8);
            // Como el Punto de Acceso Nacional, responde comprimido si se le pide.
            if ("gzip".equals(intercambio.getRequestHeaders().getFirst("Accept-Encoding"))) {
                var comprimido = new java.io.ByteArrayOutputStream();
                try (var salida = new java.util.zip.GZIPOutputStream(comprimido)) {
                    salida.write(bytes);
                }
                bytes = comprimido.toByteArray();
                intercambio.getResponseHeaders().set("Content-Encoding", "gzip");
            }
            try (intercambio) {
                intercambio.sendResponseHeaders(200, bytes.length);
                intercambio.getResponseBody().write(bytes);
            }
        });
        servidor.start();
        var ruta = carpeta.resolve("electrolineras.xml.gz");
        try (var servicio = ServicioDatos.cargadores(ruta, URI.create("http://127.0.0.1:" + servidor.getAddress().getPort()))) {
            assertNull(servicio.actual().datos());
            assertTrue(servicio.actual().aviso().contains("puntos de recarga"));
            cuerpo.set(CargadoresTest.xml("2026-12-11T13:00:00+01:00", sitios(4)));
            assertTrue(servicio.refrescar());
            assertEquals("application/xml", aceptado.get());
            assertEquals(4, servicio.actual().datos().tamano());
            assertTrue(Files.isRegularFile(ruta));
            assertEquals(0x1f, Files.readAllBytes(ruta)[0] & 0xff, "la copia se guarda comprimida, tal como llega");
            try (var reinicio = ServicioDatos.cargadores(ruta, URI.create("http://127.0.0.1:1"))) {
                reinicio.cargarCopia();
                assertEquals(4, reinicio.actual().datos().tamano(), "y se lee al arrancar");
            }

            cuerpo.set(CargadoresTest.xml("2026-12-12T13:00:00+01:00", sitios(1)));
            assertFalse(servicio.refrescar(), "un punto de cuatro es una descarga incompleta");
            assertEquals(4, servicio.actual().datos().tamano());
            assertTrue(servicio.actual().aviso().contains("últimos datos"));
        } finally {
            servidor.stop(0);
        }
    }

    private static CargadoresTest.Sitio[] sitios(int cuantos) {
        var sitios = new CargadoresTest.Sitio[cuantos];
        for (int i = 0; i < cuantos; i++) {
            sitios[i] = new CargadoresTest.Sitio("S" + i, "Sitio " + i, "Op", "28001", "Madrid", 40 + i / 100.0, -3, "",
                    "iec62196T2,mode3AC3p,socket,22000");
        }
        return sitios;
    }

    private static String catalogo(String fecha, int estaciones, String fila) {
        var filas = new java.util.StringJoiner(",");
        for (int i = 1; i <= estaciones; i++) filas.add(fila.formatted(i));
        return "{\"Fecha\":\"" + fecha + "\",\"ListaEESSPrecio\":[" + filas + "]}";
    }
}
