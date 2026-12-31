# Historial de cambios

## 1.4.0 · 31/12/2026

### 🎙️ Busca por voz o por texto

En un chat privado, envía una nota de voz de hasta 30 segundos y 2 MiB. Prueba «Gasolina 95 en Buitrago del Lozoya» o «Carga rápida en Zaragoza». Si ya has elegido combustible o tipo de carga, basta con decir el lugar.

- TinyASR transcribe el audio en el equipo donde se ejecuta el bot. También puedes seguir escribiendo o compartir tu ubicación.
- El bot contrasta los nombres con los catálogos de municipios y localidades para corregir posibles errores de escritura o transcripción. Si escribes o dices «Torrejón», podrás elegir entre Torrejón de Velasco, Torrejón de la Calzada y las demás coincidencias.

### 🗺️ Amplía cada búsqueda

- Empieza con tres resultados y pulsa **Ver más** o **Ver alrededores** cuando haya alternativas. Cada búsqueda conserva sus propios botones.
- Usa **Anterior** y **Siguiente** para recorrer los resultados. Desde la tercera página, **⏮️** vuelve directamente a los tres primeros.
- Los menús de `/start` y `/help` incluyen una guía breve por temas. Las fichas, los avisos y los botones usan iconos, colores y formato coherentes para distinguir combustible, recarga, ubicación y navegación.

### ⚙️ Arranque y mantenimiento

- En Windows, haz doble clic en `run.bat` después de compilar. El lanzador inicia TinyASR si hace falta o reutiliza el servicio local. La instancia automática se cierra al salir el último bot registrado.
- La voz requiere Node.js 24.2 o posterior y FFmpeg en el PATH. El modelo se descarga en el primer arranque. Si la voz no está disponible, siguen funcionando el texto y la ubicación.
- Se ha reducido la memoria temporal de las búsquedas de nombres y se han limitado las subidas simultáneas de audio.

### 🔒 Distribución

Esta versión se distribuye como código fuente. Configura tu propio token en el equipo del bot. Mantén en privado el archivo `.telegram-token`, el JAR compilado y el paquete portable, que pueden contener credenciales.

## 1.3.2 · 17/12/2026

### Fallos del servicio del Ministerio

- El servicio de precios responde a veces con éxito pero sin estaciones utilizables, durante horas. El bot ya rechazaba esas respuestas y seguía con la última copia válida, pero escribía un aviso en la consola cada pocos minutos. Ahora lo registra al empezar, una vez por hora mientras dura (con el número de intentos) y al recuperarse. El aviso incluye cuántas filas llegaron y el motivo que indica el Ministerio, si lo da.
- Los usuarios ya no ven «El servicio del Ministerio no responde» en cada listado por un fallo de minutos. Si la copia vigente tiene fecha, el listado indica su antigüedad cuando supera dos horas (tres días en los cargadores).
- Un error grave durante una descarga (por ejemplo, falta de memoria) ya no detiene para siempre las actualizaciones.
- Si no se puede borrar un archivo temporal de descarga, el fallo ya no oculta el motivo real; se borra al cerrar.

### Arranque y botones

- Sin conexión al arrancar (por ejemplo, al encender el equipo con el bot en el inicio automático), el bot reintenta en vez de cerrarse. Un token rechazado lo detiene con el error.
- Se quita la marca BOM que el Bloc de notas puede añadir a `.telegram-token`.
- El botón «Obtener ubicación» envía el mapa aunque Telegram no acepte la respuesta al botón.
- La parada ordenada dispone de 30 segundos para terminar las respuestas y cerrar las descargas.
- Las estaciones con coordenadas (0, 0) se descartan.
- 32 pruebas.

## 1.3.1 · 12/12/2026

Versión de correcciones, a partir de una auditoría del proyecto.

### Búsqueda por nombre de lugar

- Se reconocen los municipios escritos de la forma habitual. Las fuentes publican «Coruña (A)», «Ejido (El)» o «Alicante/Alacant», y el bot no encontraba «A Coruña», «Las Palmas», «El Ejido», «Alicante» o «Pamplona»; «Elche» llevaba a Elche de la Sierra y «San Sebastián», a San Sebastián de los Reyes. Afectaba a gasolineras y a cargadores.
- Un pueblo sin cargadores ya no se confunde con otro de nombre parecido: `/cargadores Abejar` (Soria) mostraba los de Béjar (Salamanca). Ocurría en 111 municipios.
- El lugar se sitúa con sus gasolineras antes que con sus cargadores, porque la fuente de puntos de recarga asigna algunos a un municipio equivocado, y unas coordenadas erróneas ya no desplazan el centro. Un municipio prevalece sobre las aldeas homónimas.
- El listado de cargadores indica el lugar y su provincia, y avisa cuando ha corregido una errata.
- Comprobado con los 3259 municipios del catálogo de gasolineras: todos se encuentran, y ninguno a más de 30 km de su posición.

### Margen en carga rápida

- En `/cargarapida`, el margen y la capacidad solo cuentan los puntos de 50 kW o más («1 punto rápido de 4»). Antes contaban también los lentos, y el margen salía más alto de lo debido en 704 de los 5349 sitios de carga rápida.
- «Sin revisar desde 2023» pasa a «registro actualizado en 2023»: la fecha es la del registro, no la de una revisión del cargador.

### Datos y mensajes

- Una descarga que pierde la fecha de publicación ya no sustituye a una fechada (después se habría aceptado una versión más antigua), y una con fecha futura se rechaza (habría bloqueado las correctas). El mínimo de la mitad de elementos se calcula sin redondeo.
- Los horarios con dos tramos en un mismo día conservan ambos («L 08:00-14:00 y 16:00-20:00»).
- Las búsquedas de más de 100 caracteres se rechazan con un mensaje claro, en vez de provocar una respuesta que Telegram no admite. Las formas de pago desconocidas se escapan en el HTML.

### Desarrollo

- El proyecto se compila para Java 25 (antes 27) y se comprueba en GitHub con las dos versiones.
- Nueva clase `Lugar`. 28 pruebas, con una por cada fallo corregido.

## 1.3.0 · 11/12/2026

### Margen de cada punto de recarga

- Cada ficha muestra un indicador de margen (●●● alto, ●●○ medio, ●○○ bajo) para ayudar a elegir entre opciones cercanas. Se calcula con los datos oficiales: número de puntos de carga (la señal de más peso), pago con tarjeta bancaria, apertura 24 h y que el operador haya revisado el registro en los últimos 24 meses. No mide averías ni disponibilidad en tiempo real, que aún no se publican como datos abiertos.
- Si el registro lleva más de dos años sin revisar, la línea final de la ficha lo indica («sin revisar desde 2023»).
- La ayuda (`/help`) explica qué significa el margen.

### Rendimiento

- Las descargas piden el contenido comprimido con gzip. El Punto de Acceso Nacional lo admite: los puntos de recarga pasan de unos 85 MB a menos de 3 MB por descarga y en disco (`electrolineras.xml.gz`, antes `electrolineras.xml`). El servicio del Ministerio no comprime y se sigue descargando igual.
- El horario de cada punto se resume una sola vez al leer los datos, no en cada respuesta.
- Los textos que se repiten en miles de puntos (operadores, municipios, tipos de conector…) se comparten en memoria: los puntos de recarga ocupan unos 15 MB en lugar de 19.

### Código

- Nueva clase `Margen`. `PuntoRecarga` guarda la fecha de actualización del registro, si es reciente y su margen.
- El resumen de horarios pasa de `Formato` a `Cargadores` (`resumirHorario`), porque forma parte de la interpretación de los datos.
- `ServicioDatos.abrir` lee las copias comprimidas o sin comprimir, reconociéndolas por su contenido.
- 21 pruebas: se añaden el cálculo del margen y la descarga comprimida con su lectura al arrancar.

## 1.2.1 · 11/12/2026

### Puntos de recarga: nombres y fichas más legibles

- Casi la mitad de los sitios oficiales se llaman con un código interno del operador («62031026110006», «MU-Murcia-050», «ES*CAS*3»). Ahora se muestra un nombre legible: el del lugar cuando la dirección empieza por él («Repsol - C. Alto del Retiro…» → «Repsol»), el que acompaña al código o, si no hay otro, el del operador. Con los datos actuales no queda ningún nombre con forma de código.
- Los nombres de operadores se limpian: sin forma jurídica ni el sufijo «Clientes», y sin mayúsculas sostenidas («ERANOVUM E-MOBILITY, S.L.» → «Eranovum E-Mobility»).
- La ficha de cada cargador pasa de unos diez iconos a tres (medalla, clase de potencia y dirección). La jerarquía la marca la tipografía: negrita para la clase, la potencia y los conectores; texto normal para puntos y operador; cursiva para horario, pago y entorno. La distancia va junto a la potencia y los conectores, en una sola línea.
- Las direcciones que ya traen el código postal añaden el municipio si falta y pierden el país final («…, Spain»).
- Los avisos del listado de cargadores (radio ampliado, lugar buscado, precios) van en cursiva sin iconos. Las gasolineras no cambian.

## 1.2.0 · 11/12/2026

### Puntos de recarga para coches eléctricos

- Nuevos comandos `/cargadores` y `/cargarapida`: muestran los tres puntos de recarga más cercanos (todos, o solo los de 50 kW o más). El radio se adapta para mostrar siempre tres opciones y el listado avisa cuando ha tenido que ampliar la búsqueda más allá de 5 km.
- Cada ficha muestra la potencia máxima con su tipo de carga (🐢 lenta, 🔋 semirrápida, ⚡ rápida, 🚀 ultrarrápida), la distancia, los conectores agrupados con su potencia y si hay que llevar cable, los puntos de carga, el operador, la dirección, el horario resumido («L-V 09:00-21:30 · S-D cerrado», «24 h todos los días»), las formas de pago y los servicios cercanos.
- Botones para alternar entre todos los cargadores y carga rápida, para pasar de los cargadores a las gasolineras y viceversa sin repetir la búsqueda, y «🗺️ Obtener ubicación» para cada punto. La preferencia de modo se recuerda por usuario.
- Búsqueda por municipio o código postal; si el lugar no tiene cargadores, se sitúa con sus gasolineras y se muestran los más cercanos.
- Datos del Punto de Acceso Nacional (DGT/MITERD, DATEX II), descargados cada 6 horas en segundo plano, con la misma protección ante caídas que los precios. El XML de unos 85 MB se lee en flujo (menos de 1 s y unos 20 MB en memoria) y con las entidades externas desactivadas.
- Si los datos de cargadores aún no están disponibles, se avisa sin afectar a las búsquedas de gasolineras.

### Código

- `ServicioPrecios` pasa a ser `ServicioDatos`, un servicio genérico configurado por fuente (origen, caché, intervalo, límite de descarga, lector y avisos). Conserva el comportamiento anterior para los precios.
- La búsqueda por lugar (`IndiceLugares`), los cálculos geográficos (`Geo`) y la presentación de los mensajes (`Formato`) se separan en clases propias, compartidas por gasolineras y cargadores.
- `Modo`, una interfaz sellada que implementan `Combustible` y `Recarga`, representa lo que busca el usuario. El compilador obliga a tratar cualquier modo nuevo.
- Los botones de cambio de modo usan el prefijo `modo:`. Se sigue aceptando `fuel:` para los listados enviados por versiones anteriores.
- Ocho pruebas nuevas (19 en total): lectura del XML, rechazo de documentos inválidos y de XXE, búsqueda de los tres más cercanos, filtro de carga rápida, búsqueda por lugar, fichas, flujo completo en el bot y descarga de la nueva fuente.

### Portable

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
