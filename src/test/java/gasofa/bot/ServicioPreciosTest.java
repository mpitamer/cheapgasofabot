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

/** Prueba caídas y recuperación con un servidor HTTP local y una caché independiente. */
class ServicioPreciosTest {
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
        try (var servicio = new ServicioPrecios(ruta, uri)) {
            Files.writeString(ruta, "{");
            servicio.cargarCopia();
            servicio.refrescar();
            assertNull(servicio.actual().catalogo());
            assertTrue(servicio.actual().aviso().contains("no hay una copia"));
            String valido = """
                    {"Fecha":"lunes","ListaEESSPrecio":[{"Latitud":"40","Longitud (WGS84)":"-3","Precio Gasoleo A":"1,52"}]}
                    """;
            cuerpo.set(valido);
            codigo.set(200);
            servicio.refrescar();
            var ultimo = servicio.actual().catalogo();
            assertEquals("lunes", ultimo.fecha);
            for (String error : new String[]{"HTTP", "{", "{\"ListaEESSPrecio\":[]}"}) {
                codigo.set(error.equals("HTTP") ? 503 : 200);
                cuerpo.set(error);
                servicio.refrescar();
                assertSame(ultimo, servicio.actual().catalogo());
                assertTrue(servicio.actual().aviso().contains("últimos datos"));
                assertEquals(valido, Files.readString(ruta));
            }
            try (var reinicio = new ServicioPrecios(ruta, uri)) {
                reinicio.cargarCopia();
                assertEquals("lunes", reinicio.actual().catalogo().fecha);
                assertFalse(reinicio.actual().aviso().isBlank());
            }
            cuerpo.set(valido.replace("lunes", "martes"));
            servicio.refrescar();
            assertEquals("martes", servicio.actual().catalogo().fecha);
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
        try (var servicio = new ServicioPrecios(carpeta.resolve("descarga.json"),
                URI.create("http://127.0.0.1:" + servidor.getAddress().getPort()))) {
            cuerpo.set(catalogo("10/12/2026 12:00:00", 4, fila));
            assertTrue(servicio.refrescar());
            var vigente = servicio.actual().catalogo();

            cuerpo.set(catalogo("10/12/2026 12:30:00", 1, fila));
            assertFalse(servicio.refrescar(), "una sola estación de cuatro es una descarga incompleta");
            assertSame(vigente, servicio.actual().catalogo());

            cuerpo.set(catalogo("10/12/2026 11:00:00", 4, fila));
            assertFalse(servicio.refrescar(), "datos publicados antes que los vigentes");
            assertSame(vigente, servicio.actual().catalogo());

            cuerpo.set(catalogo("10/12/2026 13:00:00", 3, fila));
            assertTrue(servicio.refrescar());
            assertEquals("10/12/2026 13:00:00", servicio.actual().catalogo().fecha);
        } finally {
            servidor.stop(0);
        }
    }

    private static String catalogo(String fecha, int estaciones, String fila) {
        var filas = new java.util.StringJoiner(",");
        for (int i = 1; i <= estaciones; i++) filas.add(fila.formatted(i));
        return "{\"Fecha\":\"" + fecha + "\",\"ListaEESSPrecio\":[" + filas + "]}";
    }
}
