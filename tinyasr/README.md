# TinyASR para notas de voz en español

Servicio HTTP independiente para bots que se ejecutan en el mismo equipo. Requiere Node.js 24.2 o posterior y FFmpeg en el PATH. No necesita npm ni credenciales de Telegram.

## Arranque

En Windows, `run.bat` de CheapGasofaBot comprueba `/health`, reutiliza el servicio o lo inicia en segundo plano y registra el proceso de Java. La instancia automática se cierra unos tres segundos después de que termine el último bot registrado. Espera a que acaben las solicitudes en curso y detecta también los cierres inesperados.

Para compartir el servicio con otro bot, usa el mismo lanzador desde la carpeta de ese bot. Por ejemplo, para un bot Python en Windows

```bat
node "E:\cheapgasofabot\tinyasr\auto.mjs" -- python bot.py
```

El comando tras `--` debe ejecutar el bot en primer plano. Si el propio bot invoca `node auto.mjs` sin argumentos, se registra el proceso padre del lanzador. Otra opción es registrar el PID local del bot una vez al arrancar con `POST /v1/clients/<pid>`. Un cliente que solo envía audio no mantiene activo el servicio entre consultas.

Si prefieres que el servicio permanezca activo hasta pulsar Ctrl+C, abre `iniciar.bat` en una ventana propia o ejecuta desde esta carpeta

```sh
node setup.mjs
node server.mjs
```

La primera orden descarga el [motor WebAssembly de TinyASR](https://github.com/dkaraush/tinyasr), el [modelo en-es-it-pt y Silero VAD](https://huggingface.co/TelegramMessenger/TinyASR) y verifica sus SHA-256. Se guardan en `runtime/`. En los siguientes arranques basta con el contenido local. El reconocimiento está fijado al español. Para reutilizarlo en otro equipo, copia esta carpeta y ejecuta la instalación allí.

El servicio escucha en `127.0.0.1:8787`. Para cambiar de puerto, define `TINYASR_PORT` con el mismo número en el servicio y en CheapGasofaBot. Usa un puerto del 1 al 65535. Si el lanzador no puede comprobar el servicio, el bot arranca sin voz. Corrige el problema y vuelve a ejecutar `run.bat` para reactivarla. La API local carece de autenticación. No la publiques en Internet.

## API

Cada bot obtiene el fichero de Telegram con su propio token y envía los bytes OGG/Opus directamente en el cuerpo. No envíes el token, una URL ni un formulario multipart. El servicio procesa el audio en memoria y no registra audios ni transcripciones.

```sh
curl http://127.0.0.1:8787/health
curl -H "Content-Type: audio/ogg" --data-binary "@nota.ogg" http://127.0.0.1:8787/v1/transcribe
```

En PowerShell usa `curl.exe`. El primer comando devuelve `{"ready":true}` cuando el modelo está cargado. El segundo devuelve, por ejemplo, `{"text":"Gasolina 95 en Madrid."}`. El silencio produce texto vacío. Cada bot interpreta el texto según sus propias reglas.

| HTTP | Motivo |
| --- | --- |
| 413 | Más de 2 MiB o 30 segundos |
| 415 | Falta el tipo audio/ogg |
| 422 | No se pudo decodificar el audio |
| 500 | El motor no pudo transcribir la nota |
| 503 | Ya hay cuatro solicitudes en subida, en proceso o en espera |

El modelo procesa una nota a la vez. Ejecuta `node --test server.test.mjs` después de la instalación para comprobar la API, los límites y la decodificación.
