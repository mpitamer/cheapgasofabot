# Ejecutar CheapGasofaBot

Ejecuta los comandos desde la raíz del proyecto, donde está `pom.xml`. Necesitas un JDK 25 o posterior. El wrapper descarga Maven y sus dependencias en la primera compilación. Para atender mensajes, el proceso necesita acceso a Telegram y al servicio de precios del Ministerio, además de permiso de escritura en el directorio de trabajo.

## 1. Seleccionar Java y compilar

**Windows (PowerShell).** Si usas otra versión de Java para otro proyecto, abre una ventana nueva y configura el JDK solo para esta sesión. Sustituye la ruta de ejemplo por la de tu JDK.

```powershell
$env:JAVA_HOME = 'C:\ruta\al\jdk-25'
& "$env:JAVA_HOME\bin\java.exe" -version
.\mvnw.cmd clean verify
```

**Linux o macOS.** Ajusta la ruta al directorio del JDK que contiene `bin/java`.

```sh
export JAVA_HOME=/ruta/al/jdk-25
"$JAVA_HOME/bin/java" -version
sh mvnw clean verify
```

Comprueba que la versión es 25 o posterior y que Maven termina con `BUILD SUCCESS`. El archivo ejecutable con dependencias es `target/cheapgasofabot.jar`, el único JAR que queda en `target/`. Las pruebas usan un catálogo local y simulan Telegram, por lo que puedes compilarlas y ejecutarlas antes de configurar el bot.

## 2. Configurar el token

Si ya tienes `.telegram-token` en esta carpeta, puedes pasar al arranque. Para una instalación nueva, guarda el token facilitado por BotFather en ese archivo de texto UTF-8, en una sola línea. También puedes inyectar la variable de entorno `TELEGRAM_BOT_TOKEN` desde la configuración de tu servicio. La variable tiene prioridad cuando contiene un valor.

Si `.telegram-token` existe al compilar, el perfil Maven `token-local` lo incluye dentro del JAR, de modo que el JAR arranca desde cualquier carpeta sin más configuración. El archivo y todos los `*.jar` están en `.gitignore`: **no subas ni compartas ese JAR**, porque contiene el token. Orden de búsqueda del token: variable de entorno, archivo en el directorio de arranque y, por último, el incluido en el JAR.

## 3. Arrancar, comprobar y detener

**Windows.** Haz doble clic en `run.bat`, en la raíz del proyecto. El lanzador comprueba si [TinyASR](tinyasr/README.md) está listo y, si hace falta, lo inicia en segundo plano. La primera vez descarga el modelo. Para la voz necesitas Node.js y FFmpeg. Si falla el arranque de voz, el bot sigue atendiendo texto y ubicaciones.

El lanzador usa el Java de `JAVA_HOME` o el del sistema. Cierra la ventana para detener el bot. Si TinyASR arrancó automáticamente, se cerrará unos tres segundos después del último bot registrado, una vez terminadas las transcripciones pendientes. Si abriste TinyASR manualmente, ciérralo en su propia ventana. Para iniciar solo el bot desde la consola, ejecuta

```powershell
& "$env:JAVA_HOME\bin\java.exe" -jar .\target\cheapgasofabot.jar
```

**Linux o macOS**

```sh
"$JAVA_HOME/bin/java" -jar target/cheapgasofabot.jar
```

Cuando aparezca `Bot iniciado`, abre el chat y envía `/help`. Para comprobar la búsqueda, comparte una ubicación o escribe una localidad. Cambia el carburante en la primera fila y pulsa «Obtener ubicación» en la estación que elijas. En un primer arranque puede haber una breve espera hasta que se descargue el catálogo.

Usa una sola instancia por token. Para detener una ejecución en primer plano, pulsa **Ctrl+C**: el bot deja de recibir mensajes y termina las respuestas en curso antes de salir. Detén la instancia antes de sustituir el JAR y vuelve a ejecutar el comando de arranque.

## Versión portable para otro PC (Windows)

`.\crear-portable.ps1` genera `dist\CheapGasofaBot-portable.zip` a partir del JAR compilado. El zip incluye un Java reducido (creado con `jlink`, por lo que el otro equipo no necesita instalar Java), el JAR con el token, la última copia de precios y de puntos de recarga, un lanzador `Iniciar CheapGasofaBot.cmd` y un `LEEME.txt`. En el otro PC basta con descomprimirlo y hacer doble clic en el lanzador.

Requiere un JDK con `jlink` en este equipo (lo busca en `JAVA_HOME` o en `C:\Program Files\Java`) y haber compilado antes con `.telegram-token`. **El zip contiene el token**: `dist/` está en `.gitignore`. No lo compartas y ejecuta el bot en un solo equipo a la vez.

## Incidencias frecuentes

| Síntoma | Comprobación |
| --- | --- |
| Java indica que la versión del archivo de clase es incompatible | Ejecuta el JAR con Java 25 o posterior. |
| El bot pide el token aunque el archivo existe | Comprueba el directorio desde el que has arrancado el proceso. El archivo se resuelve respecto a ese directorio. |
| El catálogo o los cargadores no están disponibles | Revisa el acceso al Ministerio y a `nap.dgt.es`, y los permisos de escritura para `descarga.json` y `electrolineras.xml.gz`. Tras un fallo, el proceso reintenta a los 1, 2, 4 y 8 minutos y mientras tanto sirve la última copia válida. |
| La consola muestra «No se pudo actualizar precios: Catálogo sin estaciones válidas» | Es un fallo del servicio del Ministerio, que a veces responde correctamente pero sin estaciones utilizables. El bot rechaza esa respuesta, sigue sirviendo la última copia válida y reintenta solo. Si el fallo dura más de dos horas, los listados indican la antigüedad de los precios. El aviso se repite una vez por hora mientras dure, y al recuperarse aparece «precios actualizado de nuevo». |
| El bot no arranca y repite «Sin conexión con Telegram» | No hay red todavía (por ejemplo, justo al encender el equipo). El bot reintenta cada vez más espaciado, hasta cada 5 minutos, y arranca en cuanto hay conexión. Si Telegram rechaza el token, se detiene con el error. |
| Telegram devuelve 409 al recibir actualizaciones (`getUpdates`) | Comprueba si hay otra copia abierta en este equipo o en un servidor. Esta versión evita arranques duplicados del mismo bot bajo la misma cuenta local mediante un bloqueo en `.cheapgasofabot` dentro de tu carpeta de usuario. Se libera al salir. No hace falta borrar el archivo. |
| `Unable to establish loopback connection` al arrancar o en `ServicioDatosTest` (Windows) | La carpeta temporal usa un nombre corto (`NOMBRE~1`). Arranca con `.\iniciar-bot.ps1`, o añade `-Djdk.net.unixdomain.tmpdir=<ruta corta>` a `java`; para las pruebas, `-DargLine=-Djdk.net.unixdomain.tmpdir=<ruta corta>` a Maven. |
