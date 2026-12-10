# Historial de cambios

## Sin publicar

- `crear-portable.ps1` genera una versión portable para Windows (`dist/CheapGasofaBot-portable.zip`) con su propio Java, el token y la última copia de precios. `dist/` está en `.gitignore`.
- Los scripts `.ps1` se guardan en UTF-8 con BOM para que Windows PowerShell 5.1 muestre bien las tildes.

## 1.1.0 · 10/12/2026

### Rendimiento y uso simultáneo

- Las conversaciones de distintos chats se atienden en paralelo con hilos virtuales, hasta 64 a la vez. Antes, todas se procesaban en un único hilo y, como cada respuesta espera a Telegram entre 100 y 300 ms, se formaba cola con mucho uso. Los mensajes de un mismo chat se siguen procesando en orden.
- Si Telegram responde con el error 429 (demasiadas peticiones), el bot espera el tiempo indicado y reintenta, en lugar de perder la respuesta.
- El catálogo se lee del JSON estación a estación, sin cargar el documento completo en memoria (unos 330 ms para unas 11 400 estaciones).
- Las expresiones regulares se compilan una sola vez. Las búsquedas por ubicación descartan por coordenadas las estaciones lejanas antes de calcular distancias. Una consulta tarda unos 0,2 ms.

### Frescura de los precios y caídas del Ministerio

- El catálogo se descarga cada 10 minutos (antes, cada 20), siempre en segundo plano. Las consultas nunca esperan a una descarga.
- Si una descarga falla, se reintenta a los 1, 2, 4 y 8 minutos, sin superar el intervalo normal. Mientras tanto se sirve la última copia válida, que también se conserva entre reinicios.
- Cuando los precios mostrados tienen más de dos horas, el listado lo indica.
- Se rechazan las respuestas con menos de la mitad de estaciones que la copia vigente y las publicadas antes que ella.
- La descarga tiene un límite total de 3 minutos. Antes, un servidor que dejara de enviar datos a mitad bloqueaba para siempre las actualizaciones.
- Si los datos son válidos pero no pueden guardarse en disco, se usan igualmente.

### Interfaz

- Iconos en el listado, los botones, la ayuda y los avisos. Medallas 🥇🥈🥉 para las tres estaciones.
- Cada estación muestra cuánto más cuesta que la más barata.

### Correcciones

- Si la edición del listado fallaba (por ejemplo, con dos pulsaciones seguidas), el botón se quedaba cargando. Ahora siempre recibe respuesta.
- Un error inesperado al procesar un mensaje ya no se propaga ni afecta a otros mensajes.
- En los grupos, el bot ya no responde «Comando desconocido» a los comandos de otros bots.
- Al detener el bot (Ctrl+C), deja de recibir mensajes y termina las respuestas en curso antes de salir, sin perder las que estaban en cola.

### Compilación y ejecución local

- Si existe `.telegram-token` en la raíz al compilar, el perfil `token-local` lo incluye en el JAR. El archivo y todos los `*.jar` están en `.gitignore`.
- Solo queda en `target/` el JAR ejecutable. Se borra la copia sin dependencias que deja el plugin shade.
- Nuevo `iniciar-bot.ps1` para Windows, que evita el error `Unable to establish loopback connection` en equipos cuya carpeta temporal usa un nombre corto.
- Documentación revisada de todas las clases y métodos.

### Dependencias

- telegrambots 10.3.0 → 10.4.0 (usa Jackson 3; las pruebas importan ahora `tools.jackson.databind`).
- maven-antrun-plugin 3.2.0 (nuevo).
- Maven del wrapper 3.10.1 → 3.10.2.
- El resto ya estaba en su última versión estable: slf4j 2.0.20, Gson 2.15.0, JUnit 6.1.3 y los plugins de Maven.

## 1.0.0

Primera versión publicada.
