package gasofa.bot;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

/**
 * Descarga notas de Telegram en memoria y las envía al servicio local sin revelar el token.
 * Los límites de tamaño y concurrencia se aplican antes de descargar el audio.
 */
final class Voz implements AutoCloseable {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SEGUNDOS = 30;
    private static final int PUERTO_PREDETERMINADO = 8787;

    /** Motivos de rechazo que la capa de presentación traduce a mensajes de Telegram. */
    enum Aviso { LIMITE, OCUPADO, SILENCIO, ERROR }

    /** Contiene una consulta o un aviso, nunca ambos. */
    record Resultado(String consulta, Aviso aviso) {}

    private final Semaphore turnos = new Semaphore(4);
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    /** Una configuración incorrecta desactiva solo la voz, sin impedir el arranque del bot. */
    static Voz configurar(String valor) {
        if (valor == null || valor.isBlank()) return new Voz(PUERTO_PREDETERMINADO);
        try {
            int puerto = Integer.parseInt(valor.strip());
            if (puerto >= 1 && puerto <= 65535) return new Voz(puerto);
        } catch (NumberFormatException e) {
            // Mismo aviso que para un puerto fuera de rango.
        }
        System.getLogger(Voz.class.getName()).log(System.Logger.Level.WARNING,
                "TINYASR_PORT no es válido. La voz queda desactivada hasta corregirlo y reiniciar.");
        return new Voz(0);
    }

    /** El puerto cero desactiva las descargas. La dirección del servicio siempre es local. */
    Voz(int puerto) {
        endpoint = puerto == 0 ? null : URI.create("http://127.0.0.1:" + puerto + "/v1/transcribe");
    }

    /** Limita la lectura real incluso si Telegram omite el tamaño o lo indica por debajo del real. */
    Resultado consultar(TelegramClient cliente, Message mensaje) {
        if (endpoint == null) return new Resultado(null, Aviso.ERROR);
        var voz = mensaje.getVoice();
        if (voz.getDuration() > MAX_SEGUNDOS || (voz.getFileSize() != null && voz.getFileSize() > MAX_BYTES))
            return new Resultado(null, Aviso.LIMITE);
        if (!turnos.tryAcquire()) return new Resultado(null, Aviso.OCUPADO);
        try {
            var archivo = cliente.execute(GetFile.builder().fileId(voz.getFileId()).build());
            byte[] audio;
            try (var entrada = cliente.downloadFileAsStream(archivo)) {
                audio = entrada.readNBytes(MAX_BYTES + 1);
            }
            if (audio.length > MAX_BYTES) return new Resultado(null, Aviso.LIMITE);
            return transcribir(audio);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Resultado(null, Aviso.ERROR);
        } catch (IOException | TelegramApiException | RuntimeException e) {
            return new Resultado(null, Aviso.ERROR);
        } finally {
            turnos.release();
        }
    }

    /** Traduce los estados HTTP de TinyASR y comprueba el tipo del campo JSON antes de usarlo. */
    private Resultado transcribir(byte[] audio) throws IOException, InterruptedException {
        var peticion = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(25))
                .header("Content-Type", "audio/ogg").POST(HttpRequest.BodyPublishers.ofByteArray(audio)).build();
        var respuesta = http.send(peticion, HttpResponse.BodyHandlers.ofString());
        if (respuesta.statusCode() == 413) return new Resultado(null, Aviso.LIMITE);
        if (respuesta.statusCode() == 503) return new Resultado(null, Aviso.OCUPADO);
        if (respuesta.statusCode() != 200) return new Resultado(null, Aviso.ERROR);
        var texto = JsonParser.parseString(respuesta.body()).getAsJsonObject().get("text");
        if (texto == null || !texto.isJsonPrimitive() || !texto.getAsJsonPrimitive().isString())
            return new Resultado(null, Aviso.ERROR);
        String consulta = Consulta.interpretar(texto.getAsString());
        return consulta.isBlank() ? new Resultado(null, Aviso.SILENCIO) : new Resultado(consulta, null);
    }

    /** Cancela peticiones que excedieron el margen de cierre del bot. */
    @Override
    public void close() {
        http.shutdownNow();
    }
}
