# CheapGasofaBot

Bot de Telegram para comparar precios de carburante en España y encontrar los puntos de recarga eléctrica más cercanos. Envía una ubicación, un código postal de cinco cifras o el nombre de una localidad o municipio. Recibirás un listado con hasta tres estaciones (🥇🥈🥉), sus precios para el carburante elegido y cuánto más cuestan que la más barata, distancia, dirección, horario publicado y fecha del catálogo. La primera fila de botones permite cambiar de combustible con un toque. El bot confirma la selección y recalcula el mismo listado. Pulsa el botón numerado «Obtener ubicación» para recibir el mapa de esa estación.

Para coches eléctricos, `/cargadores` muestra los tres puntos de recarga más cercanos y `/cargarapida` solo los de 50 kW o más. Cada ficha, sobria y apoyada en la tipografía más que en los iconos, indica la potencia máxima con su tipo de carga (🐢 lenta, 🔋 semirrápida, ⚡ rápida, 🚀 ultrarrápida), la distancia, los conectores (CCS2, Tipo 2, CHAdeMO…) con su potencia y si hay que llevar cable, el número de puntos, un indicador de margen (●●● alto, ●●○ medio, ●○○ bajo), el operador, la dirección, el horario, las formas de pago y los servicios cercanos. Los botones pasan de un modo a otro (gasolineras, todos los cargadores, carga rápida) sin repetir la búsqueda.

Pulsa **Ver más** para consultar otras tres opciones en el mismo mensaje o **Anterior** para retroceder una página. A partir de la tercera página aparece **⏮️** para volver directamente a los primeros resultados. La numeración continúa en los botones del mapa. Al cambiar de combustible o de tipo de carga vuelves a la primera página del nuevo modo.

**Autor:** Moisés Pita Merino.

## Ejecución y desarrollo

En Windows basta con abrir `run.bat`. El lanzador reutiliza [TinyASR](tinyasr/README.md) si ya está disponible o lo inicia en segundo plano. La instancia automática se cierra al terminar el último bot registrado. En otros sistemas, arranca TinyASR por separado. Envía una nota privada de hasta 30 segundos y 2 MiB. Puedes decir «gasolina noventa y cinco en Madrid», «diésel en Sevilla», «cargadores en Vigo», «carga rápida en Zaragoza» o solo la localidad para conservar tu selección. Usa frases breves. Para buscar desde tu posición exacta, comparte la ubicación. Si el servicio está apagado, siguen funcionando las consultas escritas y por ubicación.

La [guía de ejecución](EJECUCION.md) explica cómo compilar, configurar el token y arrancar el JAR con Java 25 o posterior en Windows, Linux y macOS. Para trabajar en el código, consulta la [guía de contribución](CONTRIBUTING.md). Los cambios de cada versión están en el [historial de cambios](CHANGELOG.md).

## Estructura del código

| Componente | Responsabilidad |
| --- | --- |
| `GasofaPpal` | Verifica la identidad del bot y conecta los servicios de datos con la recepción de mensajes. |
| `ServicioDatos` | Descarga y valida cada fuente oficial en segundo plano, publica los datos en memoria y conserva la última copia válida si la fuente falla. Se configura una vez por fuente: precios y puntos de recarga. |
| `Catalogo`, `Gasolinera`, `Combustible` | Interpretan los precios oficiales, calculan distancias y ordenan las gasolineras por precio. |
| `Cargadores`, `PuntoRecarga`, `Recarga` | Interpretan el XML oficial de puntos de recarga (DATEX II) y buscan los tres más cercanos, todos o solo de carga rápida. |
| `Margen` | Calcula, con los datos oficiales, cuánto margen ofrece un punto de recarga si alguno falla o está ocupado. |
| `Modo` | Lo que busca el usuario: un carburante o puntos de recarga. Es la preferencia que se recuerda y la que cambian los botones. |
| `Toponimos`, `IndiceLugares`, `Lugar`, `Geo` | Búsqueda por municipio o código postal con tolerancia a erratas, elección del lugar entre ambas fuentes y cálculos de distancia. |
| `Formato` | Presenta las fichas en HTML de Telegram y traduce los códigos oficiales (conectores, pagos, horarios) a lenguaje claro. |
| `Voz`, `Consulta` | Descargan y transcriben las notas con TinyASR local e interpretan las consultas de voz y texto con las mismas reglas. |
| `Ayuda`, `Listados` | Construyen la guía, los selectores de lugar y las páginas de resultados con sus botones. |
| `CheapGasofaBot` | Interpreta los mensajes, atiende varios chats en paralelo (cada uno en orden), recuerda la búsqueda asociada a cada teclado y envía el mapa elegido. |

## Cómo busca

El bot compara gasóleo A por defecto. Con una ubicación, empieza en 2,5 km en línea recta y amplía a 5, 10, 20 y 50 km hasta encontrar al menos tres estaciones con precio. Dentro de ese radio muestra las tres más baratas y desempata por distancia. Si hay menos de tres en 50 km, muestra las disponibles.

Al pedir más opciones, el bot continúa con las estaciones restantes del radio inicial y amplía por franjas hasta 50 km. Ordena cada página por precio y calcula las diferencias respecto a la más barata de esa página. Si buscas por nombre o código postal, primero verás las estaciones de esa zona. Cuando se acaben, **Ver alrededores** permite consultar otras estaciones hasta 50 km del centro estimado, sin repetir las de la zona.

Las consultas de texto y voz comparten un índice de localidades y municipios que se actualiza con los catálogos de precios y cargadores. Aceptan mayúsculas, tildes y guiones, y los nombres escritos de la forma habitual aunque la fuente los publique de otra: «A Coruña» o «Coruña» por «Coruña (A)», «Alicante» o «Alacant» por «Alicante/Alacant». Los códigos postales se buscan siempre de forma exacta.

Puedes escribir «Torrejón» o decir «diésel en Torrejón». Si varios nombres coinciden o empiezan por esas palabras, el bot ofrece botones con la provincia y, para las localidades, su municipio. Hay ocho opciones por página. La selección se mantiene al cambiar de carburante o pasar a cargadores.

Si no hay coincidencia literal, el bot compara el sonido aproximado y la distancia de edición de los nombres. Puede reconocer palabras separadas por error y confusiones como «Muy trago del Lozoya». Si hay una sola coincidencia dentro del margen, muestra el lugar elegido. Si hay empate, pide elegir. Solo se ofrecen lugares presentes en las fuentes disponibles.

El catálogo del Ministerio se descarga al arrancar y cada 10 minutos, en segundo plano. Las consultas se resuelven en memoria. Las conversaciones de distintos usuarios se atienden en paralelo, y los mensajes de un mismo chat, en orden.

### Puntos de recarga

Los cargadores eléctricos están mucho más dispersos que las gasolineras, así que no se usan radios fijos: el bot muestra siempre los tres puntos más cercanos que cumplan el filtro, estén a la distancia que estén. Si el tercero está a más de 5 km, el listado avisa de que ha ampliado la búsqueda. Con `/cargarapida` solo cuentan los puntos con algún conector de 50 kW o más, y también se muestran tres.

Muchos sitios oficiales se llaman con un código interno del operador. En ese caso el bot muestra el nombre del lugar que aparece en la dirección (por ejemplo «Repsol») o, si no lo hay, el del operador.

Por texto, el lugar se sitúa con sus gasolineras o, si no tiene ninguna, con sus propios puntos de recarga. Así se encuentran los cargadores más cercanos a cualquier pueblo, tenga o no alguno. Se prefieren las gasolineras porque la fuente de puntos de recarga asigna algunos a un municipio equivocado. Un nombre exacto siempre gana a uno parecido, venga de la fuente que venga. El listado indica el lugar elegido con su provincia («Alrededor de Abejar (Soria)») y avisa si ha corregido una errata. Si hay varios municipios con el mismo nombre, puedes elegir con los botones o enviar el código postal.

#### Margen de cada punto

Los datos públicos no dicen si un cargador funciona ahora mismo. El margen resume las señales oficiales que reducen el riesgo de un viaje en balde:

| Señal | Suma |
| --- | --- |
| 2 o 3 puntos de carga / 4 o más (en `/cargarapida`, solo los de 50 kW o más) | 1 / 2 |
| Pago con tarjeta bancaria (sin app ni registro) | 1 |
| Abierto 24 h todos los días | 1 |
| Registro actualizado por el operador en los últimos 24 meses | 1 |

Con 3 o más el margen es alto (●●●), con 2 es medio (●●○) y con menos, bajo (●○○). Si el registro no se actualiza desde hace más de dos años, la ficha indica el año. En carga rápida, la ficha distingue los puntos que sirven del total («1 punto rápido de 4»), porque uno lento no es alternativa si el rápido está ocupado. Con los datos actuales, el 37 % de los puntos tiene margen alto, el 40 % medio y el 22 % bajo. El estado en tiempo real existe en el sistema del Ministerio (Mapa REVE), pero todavía no se publica como datos abiertos en el Punto de Acceso Nacional; el servicio de descargas está preparado para añadirlo cuando se publique.

Los datos proceden del conjunto oficial [Puntos de recarga eléctrica para vehículos](https://nap.dgt.es/dataset/puntos-de-recarga-electrica-para-vehiculos) del Punto de Acceso Nacional (DGT, con datos del Ministerio para la Transición Ecológica, licencia CC BY). Se publica una vez al día y el bot lo consulta cada 6 horas; el servidor lo envía comprimido (menos de 3 MB en lugar de unos 85 MB) y la última copia válida se guarda así, en `electrolineras.xml.gz`. Los datos oficiales aún no incluyen precios ni disponibilidad en tiempo real, por lo que el listado recuerda consultarlos en la app del operador. Unos 12 000 puntos se leen en menos de un segundo y ocupan unos 15 MB de memoria; cada búsqueda tarda unos 0,15 ms.

### Caídas de las fuentes oficiales

Si el Ministerio no responde, el bot sigue usando la última copia válida, también después de reiniciarse, porque se guarda en `descarga.json`. Reintenta enseguida (1, 2, 4 y 8 minutos) y, cuando los precios tienen más de dos horas, lo indica en el listado. Descarta las respuestas incompletas (menos de la mitad de estaciones), las que traen datos más antiguos que los vigentes, las que pierden la fecha de publicación y las que traen una fecha futura. Si arranca sin datos, puede responder a los comandos de ayuda mientras espera la descarga. [Servicio oficial de carburantes](https://energia.serviciosmin.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/)

## Menú de BotFather

Pega estas líneas en `/setcommands` para tu bot:

```text
start - Buscar por voz, texto o ubicación
help - Guía de voz, gasolineras, cargadores y resultados
diesel - Buscar gasóleo A
gasolina95 - Buscar gasolina 95 E5
gasolina98 - Buscar gasolina 98 E5
cargadores - Puntos de recarga eléctrica más cercanos
cargarapida - Puntos de carga rápida (50 kW o más) más cercanos
```

Puedes escribir `/gasolina95 28013` o `/cargarapida Zaragoza`, o elegir el modo en el menú y después compartir la ubicación. La preferencia se guarda en memoria por usuario y chat hasta reiniciar el bot o superar las 10 000 preferencias recientes.

## Licencia

Copyright © 2026 Moisés Pita Merino. [Licencia MIT](LICENSE).
