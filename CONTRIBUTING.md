# Trabajar en CheapGasofaBot

El código de producción está en `src/main/java/gasofa/bot` y las pruebas en el paquete equivalente de `src/test/java`. La [guía de ejecución](EJECUCION.md) describe cómo seleccionar Java (25 o posterior) y usar el wrapper.

- Para cambiar los criterios de búsqueda de gasolineras, modifica `Catalogo` y añade a `CatalogoTest` un caso con precios y coordenadas que reproduzcan el comportamiento esperado. Para los cargadores, modifica `Cargadores` y usa el generador de XML de `CargadoresTest`.
- Los criterios del indicador de margen están en `Margen`; si cambian, actualiza la tabla del README y la ayuda del bot.
- El reconocimiento de municipios está en `IndiceLugares` (formas de cada nombre) y `Lugar` (qué fuente y qué coincidencia prevalecen). Si cambias las reglas, añade a `CatalogoTest` el nombre que fallaba.
- El aspecto de las fichas está en `Formato`, separado del diálogo. Allí se traducen los códigos oficiales (conectores, pagos, horarios): si la fuente publica un código nuevo, añádelo a su tabla.
- Para añadir otra fuente oficial, crea una fábrica en `ServicioDatos` con su `Config` (origen, caché, intervalo y lector) y añade su caché a `.gitignore`. Para añadir otro tipo de búsqueda, implementa `Modo`: al ser una interfaz sellada, el compilador señala los `switch` que hay que completar.
- Para cambiar comandos o botones, comprueba en `CheapGasofaBotTest` qué mensaje se envía o se edita y qué estación resuelve cada pulsación. El cliente simulado permite hacerlo sin una cuenta de Telegram.
- Antes de proponer un cambio, ejecuta `.\mvnw.cmd clean verify` en Windows o `sh mvnw clean verify` en Linux y macOS. Actualiza la ayuda del bot y el README si cambia el diálogo.
- `CheapGasofaBot` atiende varios chats a la vez. Cualquier estado nuevo que compartan los mensajes debe ser seguro entre hilos. Los catálogos (`Catalogo` y `Cargadores`) son inmutables y pueden leerse sin sincronización.
- Describe en la propuesta el problema, el comportamiento observable y las pruebas realizadas. Para ilustrar incidencias, utiliza ubicaciones de ejemplo y omite tokens y datos personales.
- Anota los cambios visibles en [CHANGELOG.md](CHANGELOG.md).
- No subas nunca `.telegram-token` ni ningún JAR: el JAR compilado en local puede llevar el token dentro. Ambos están en `.gitignore`.
