package gasofa.bot;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

/**
 * Prepara los mensajes HTML y teclados de Telegram sin enviarlos. Cada pulsación consulta los
 * catálogos vigentes. El bot solo necesita guardar el origen, el modo y la página de cada listado.
 */
final class Listados {
    static final int LUGARES_POR_PAGINA = 8;
    /** Antigüedad a partir de la cual se avisa de que los precios no son recientes (se renuevan cada pocos minutos). */
    private static final Duration PRECIOS_ANTIGUOS = Duration.ofHours(2);
    /** Antigüedad a partir de la cual se avisa de que los puntos de recarga no son recientes (se publican a diario). */
    private static final Duration CARGADORES_ANTIGUOS = Duration.ofDays(3);
    /** Distancia a partir de la cual el listado de cargadores avisa de que ha ampliado la búsqueda. */
    private static final double RADIO_CERCANO_KM = 5;

    static final String PREFIJO_MODO = "modo:";
    static final String PREFIJO_MODO_ANTIGUO = "fuel:";
    static final String PREFIJO_UBICACION = "ubic:";
    static final String PREFIJO_CARGADOR = "carg:";
    /** Comandos de modo, en el orden en que aparecen en los selectores de los listados. */
    private static final Map<String, Modo> COMANDOS = new LinkedHashMap<>();
    /** Comando de cada modo, para construir los botones. */
    private static final Map<Modo, String> COMANDO_DE = new HashMap<>();
    static {
        COMANDOS.put("/diesel", Combustible.DIESEL);
        COMANDOS.put("/gasolina95", Combustible.GASOLINA95);
        COMANDOS.put("/gasolina98", Combustible.GASOLINA98);
        COMANDOS.put("/cargadores", Recarga.TODAS);
        COMANDOS.put("/cargarapida", Recarga.RAPIDA);
        COMANDOS.forEach((comando, modo) -> COMANDO_DE.put(modo, comando));
    }

    /** Origen de la búsqueda. La posición solo existe al compartir coordenadas desde Telegram. */
    record Busqueda(String lugar, Geo.Coordenadas posicion, Toponimos.Opcion seleccion) {}

    /**
     * Reúne texto y teclado de una misma búsqueda para enviarlos o editarlos juntos.
     */
    record Listado(String texto, InlineKeyboardMarkup teclado) {}

    private final Supplier<ServicioDatos.Estado<Catalogo>> precios;
    private final Supplier<ServicioDatos.Estado<Cargadores>> cargadores;
    private final Clock reloj;

    /** Inyecta los catálogos y el reloj para poder probar los avisos sin depender de la red. */
    Listados(Supplier<ServicioDatos.Estado<Catalogo>> precios,
             Supplier<ServicioDatos.Estado<Cargadores>> cargadores, Clock reloj) {
        this.precios = precios;
        this.cargadores = cargadores;
        this.reloj = reloj;
    }

    /** Comparte el vocabulario de comandos con el intérprete de mensajes y pulsaciones. */
    static Modo modo(String comando) {
        return COMANDOS.get(comando);
    }

    /** Construye el listado del modo pedido. Requiere que sus datos estén disponibles. */
    Listado crear(Busqueda busqueda, Modo modo, int pagina, String clave) {
        return switch (modo) {
            case Combustible tipo -> listadoGasolineras(busqueda, tipo, clave, pagina);
            case Recarga tipo -> listadoCargadores(busqueda, tipo, clave, pagina);
        };
    }

    /** Respeta la elección de municipio al cambiar de catálogo o buscar en los alrededores. */
    private static Lugar situar(Busqueda busqueda, Cargadores datos, Catalogo catalogo) {
        return busqueda.seleccion() == null ? Lugar.resolver(busqueda.lugar(), datos, catalogo)
                : Lugar.seleccionado(busqueda.seleccion(), datos, catalogo,
                        IndiceLugares.nombra(busqueda.seleccion().nombre(), IndiceLugares.normalizar(busqueda.lugar())));
    }

    /** Las páginas empiezan en cero. En la segunda, Anterior ya lleva al inicio. */
    private static void navegacion(List<InlineKeyboardRow> filas, String clave, int pagina, String siguiente) {
        var fila = new InlineKeyboardRow();
        String prefijo = "ver:" + clave + ":";
        if (pagina > 0) fila.add(botonNavegacion("⬅️ Anterior", prefijo + (pagina - 1)));
        if (pagina >= 2) fila.add(botonNavegacion("⏮️", prefijo + "0"));
        if (siguiente != null) fila.add(botonNavegacion(siguiente, prefijo + (pagina + 1)));
        if (!fila.isEmpty()) filas.add(fila);
    }

    /** Aplica el mismo estilo a los controles de avance y retroceso. */
    private static InlineKeyboardButton botonNavegacion(String texto, String datos) {
        return InlineKeyboardButton.builder().text(texto).style(Formato.BOTON_NAVEGACION).callbackData(datos).build();
    }

    /** La numeración continúa al pasar del municipio a los alrededores. */
    private record PaginaGasolineras(List<Catalogo.Resultado> resultados, int anteriores,
                                     boolean local, boolean hayMas, boolean hayAlrededores) {}

    /** Consulta un resultado adicional para decidir si ofrecer otra página. */
    private PaginaGasolineras seleccionar(Catalogo catalogo, Busqueda busqueda, Combustible tipo, int pagina) {
        int tamano = Catalogo.MAX_RESULTADOS;
        boolean porTexto = busqueda.posicion() == null;
        var locales = porTexto ? catalogo.todasPorLugar(busqueda.lugar(), tipo, busqueda.seleccion())
                : List.<Catalogo.Resultado>of();
        // La última página local nunca se rellena con resultados de otros municipios.
        int paginasLocales = porTexto ? Math.max(1, Math.ceilDiv(locales.size(), tamano)) : 0;
        boolean local = pagina < paginasLocales;
        int inicio = (local ? pagina : pagina - paginasLocales) * tamano;
        var cercanas = List.<Catalogo.Resultado>of();
        if (!porTexto) {
            cercanas = catalogo.alternativas(busqueda.posicion().latitud(), busqueda.posicion().longitud(),
                    tipo, Set.of(), inicio + tamano + 1);
        } else if (pagina >= paginasLocales - 1) {
            var lugar = situar(busqueda, cargadores.get().datos(), catalogo);
            if (lugar != null) {
                var ids = new HashSet<String>();
                for (var r : locales) ids.add(r.estacion().id());
                cercanas = catalogo.alternativas(lugar.centro().latitud(), lugar.centro().longitud(), tipo, ids,
                        local ? 1 : inicio + tamano + 1);
            }
        }
        var grupo = local ? locales : cercanas;
        int fin = Math.min(inicio + tamano, grupo.size());
        var resultados = grupo.subList(Math.min(inicio, fin), fin).stream().sorted(Catalogo.porPrecio(tipo)).toList();
        int anteriores = inicio + (local ? 0 : locales.size());
        return new PaginaGasolineras(resultados, anteriores, local, fin < grupo.size(), local && !cercanas.isEmpty());
    }

    /**
     * Listado de las gasolineras más baratas: una primera fila con los otros carburantes, una fila
     * «Obtener ubicación» por estación (numerada igual que en el texto) y una última fila para pasar
     * a los cargadores eléctricos. Los selectores siguen disponibles aunque no haya resultados.
     */
    private Listado listadoGasolineras(Busqueda busqueda, Combustible tipo, String clave, int pagina) {
        var estado = precios.get();
        var catalogo = estado.datos();
        var seleccion = seleccionar(catalogo, busqueda, tipo, pagina);
        var resultados = seleccion.resultados();
        boolean local = seleccion.local();
        boolean porTexto = busqueda.posicion() == null;
        String criterio = pagina == 0 ? "Por precio" : "Precios comparados en esta página";
        if (!local) criterio += " · Distancias en línea recta";
        var texto = Formato.cabecera("⛽ <b>" + tipo.nombre + "</b>", criterio, pagina);
        if (busqueda.seleccion() != null)
            texto.append("\n📍 ").append(Formato.html(busqueda.seleccion().etiqueta()));
        else if (porTexto) texto.append("\n📍 ").append(Formato.html(busqueda.lugar()));
        if (!local && porTexto) texto.append("\n<i>Alrededores del centro estimado de la zona.</i>");
        if (!estado.aviso().isEmpty()) texto.append("\n⚠️ <i>").append(Formato.html(estado.aviso())).append("</i>");
        var filas = new ArrayList<InlineKeyboardRow>();
        BigDecimal masBarato = resultados.isEmpty() ? null : resultados.getFirst().estacion().precios().get(tipo);
        for (var resultado : resultados) {
            int numero = seleccion.anteriores() + filas.size() + 1;
            texto.append("\n\n").append(Formato.fichaGasolinera(numero, resultado, tipo, masBarato));
            filas.add(new InlineKeyboardRow(botonMapa(numero, PREFIJO_UBICACION + resultado.estacion().id())));
        }
        if (resultados.isEmpty()) {
            texto.append("\n\n").append(Formato.aviso("🔍", local
                    ? "No he encontrado precios en esa zona" : "No he encontrado precios en 50 km",
                    seleccion.hayAlrededores() ? "Pulsa «Ver alrededores» para ampliar la búsqueda."
                            : "Prueba con otro combustible o cambia de zona."));
        }
        texto.append("\n\n<i>Ministerio · ")
                .append(catalogo.fecha.isBlank() ? "fecha desconocida" : Formato.html(catalogo.fecha)).append("</i>");
        avisoAntiguedad(texto, catalogo.publicado(), PRECIOS_ANTIGUOS, "Precios");

        var otrosCarburantes = new InlineKeyboardRow();
        var electricos = new InlineKeyboardRow();
        COMANDOS.forEach((comando, alternativa) -> {
            switch (alternativa) {
                case Combustible c when c != tipo -> otrosCarburantes.add(botonModo("⛽ " + c.nombre, clave, comando));
                case Recarga r -> electricos.add(botonModo(r == Recarga.TODAS ? "🔌 Cargadores eléctricos" : "⚡ Carga rápida", clave, comando));
                default -> { }
            }
        });
        filas.addFirst(otrosCarburantes);
        navegacion(filas, clave, pagina, seleccion.hayMas() ? "Ver más ➡️"
                : seleccion.hayAlrededores() ? "📍 Ver alrededores" : null);
        filas.add(electricos);
        return new Listado(texto.toString(), InlineKeyboardMarkup.builder().keyboard(filas).build());
    }

    /**
     * Listado de los puntos de recarga más cercanos: siempre los tres más próximos que cumplan el
     * modo, a la distancia que haga falta, avisando si se ha ampliado la búsqueda. La primera fila
     * alterna entre todos los cargadores y solo carga rápida; la última vuelve a las gasolineras.
     *
     * <p>En las búsquedas por texto, el lugar se sitúa con sus gasolineras o, si no tiene
     * ninguna, con sus propios puntos de recarga (véase {@link Lugar#resolver}).
     * El listado indica el lugar y su provincia, y avisa si ha supuesto una errata.
     */
    private Listado listadoCargadores(Busqueda busqueda, Recarga modo, String clave, int pagina) {
        var estado = cargadores.get();
        var datos = estado.datos();
        boolean porTexto = busqueda.posicion() == null;
        var lugar = porTexto ? situar(busqueda, datos, precios.get().datos()) : null;
        var origen = !porTexto ? busqueda.posicion()
                : lugar == null ? null : lugar.centro();
        int inicio = pagina * Cargadores.MAX_RESULTADOS;
        int fin = inicio + Cargadores.MAX_RESULTADOS;
        var candidatos = origen == null ? List.<Cargadores.Resultado>of()
                : datos.cercanos(origen.latitud(), origen.longitud(), modo, fin + 1);
        var resultados = candidatos.subList(Math.min(inicio, candidatos.size()), Math.min(fin, candidatos.size()));

        var texto = Formato.cabecera(modo == Recarga.RAPIDA
                ? "⚡ <b>Carga rápida · 50 kW o más</b>"
                : "🔌 <b>Cargadores eléctricos</b>", "Por distancia en línea recta", pagina);
        if (!estado.aviso().isEmpty()) texto.append("\n⚠️ <i>").append(Formato.html(estado.aviso())).append("</i>");
        if (lugar != null) {
            texto.append("\n📍 <i>").append(lugar.corrige(busqueda.lugar())
                            ? "No encuentro «" + Formato.html(busqueda.lugar()) + "». Te muestro los alrededores de "
                            : "Alrededor de ")
                    .append(Formato.html(lugar.descripcion())).append("</i>");
        }
        if (pagina == 0 && !resultados.isEmpty() && resultados.getLast().distanciaKm() > RADIO_CERCANO_KM) {
            texto.append("\n<i>Búsqueda ampliada hasta ")
                    .append(Formato.km(resultados.getLast().distanciaKm())).append(".</i>");
        }
        var filas = new ArrayList<InlineKeyboardRow>();
        for (var resultado : resultados) {
            int numero = inicio + filas.size() + 1;
            texto.append("\n\n").append(Formato.fichaCargador(numero, resultado, modo));
            filas.add(new InlineKeyboardRow(botonMapa(numero, PREFIJO_CARGADOR + resultado.punto().id())));
        }
        if (origen == null) {
            texto.append("\n\n").append(Formato.aviso("🔍", "No encuentro ese lugar",
                    "Prueba con el municipio o el código postal, o comparte tu ubicación."));
        } else if (resultados.isEmpty()) {
            texto.append("\n\n").append(Formato.aviso("🔍", "Sin puntos de recarga para este modo",
                    modo == Recarga.RAPIDA ? "Pulsa «Todos los cargadores» para quitar el filtro."
                            : "Vuelve a intentarlo cuando se actualicen los datos oficiales."));
        }
        texto.append("\n\n<i>MITERD · ")
                .append(datos.fecha().isBlank() ? "fecha desconocida" : Formato.html(datos.fecha())).append("</i>");
        avisoAntiguedad(texto, datos.publicado(), CARGADORES_ANTIGUOS, "Datos");
        texto.append("\n<i>Consulta precios y disponibilidad en la app del operador.</i>");

        var alternar = new InlineKeyboardRow(modo == Recarga.RAPIDA
                ? botonModo("🔌 Todos los cargadores", clave, COMANDO_DE.get(Recarga.TODAS))
                : botonModo("⚡ Solo carga rápida", clave, COMANDO_DE.get(Recarga.RAPIDA)));
        var gasolineras = new InlineKeyboardRow();
        COMANDOS.forEach((comando, alternativa) -> {
            if (alternativa instanceof Combustible c) gasolineras.add(botonModo("⛽ " + c.nombre, clave, comando));
        });
        filas.addFirst(alternar);
        navegacion(filas, clave, pagina, candidatos.size() > fin ? "Ver más ➡️" : null);
        filas.add(gasolineras);
        return new Listado(texto.toString(), InlineKeyboardMarkup.builder().keyboard(filas).build());
    }

    /** Si los datos superan la antigüedad indicada, añade un aviso con su edad real. */
    private void avisoAntiguedad(StringBuilder texto, Instant publicado, Duration umbral, String que) {
        if (publicado == null) return;
        var antiguedad = Duration.between(publicado, reloj.instant());
        if (antiguedad.compareTo(umbral) > 0) {
            texto.append("\n⚠️ <i>").append(que).append(" de hace ").append(Formato.duracion(antiguedad))
                    .append(": los más recientes disponibles.</i>");
        }
    }

    /** Conserva la clave de la búsqueda y elige el color según el nuevo modo. */
    private static InlineKeyboardButton botonModo(String texto, String clave, String comando) {
        String estilo = COMANDOS.get(comando) instanceof Combustible ? Formato.BOTON_COMBUSTIBLE : Formato.BOTON_RECARGA;
        return InlineKeyboardButton.builder().text(texto).style(estilo)
                .callbackData(PREFIJO_MODO + clave + ":" + comando).build();
    }

    /** Vincula el número visible de la ficha con el identificador de su ubicación. */
    private static InlineKeyboardButton botonMapa(int numero, String datos) {
        return InlineKeyboardButton.builder().text("🗺️ " + numero + " · Obtener ubicación").callbackData(datos).build();
    }

    /** Ofrece los homónimos por páginas sin incluir los nombres en el identificador de Telegram. */
    static Listado lugares(String consulta, List<Toponimos.Opcion> opciones, String clave, int inicio) {
        var filas = new ArrayList<InlineKeyboardRow>();
        int total = opciones.size();
        int fin = Math.min(inicio + LUGARES_POR_PAGINA, total);
        for (int i = inicio; i < fin; i++) {
            filas.add(new InlineKeyboardRow(InlineKeyboardButton.builder().text(opciones.get(i).etiqueta())
                    .callbackData("lugar:" + clave + ":" + i).build()));
        }
        var navegacion = new InlineKeyboardRow();
        if (inicio > 0) navegacion.add(botonNavegacion("⬅️ Anterior", "pagina:" + clave + ":" + (inicio - LUGARES_POR_PAGINA)));
        if (fin < total) navegacion.add(botonNavegacion("Siguiente ➡️", "pagina:" + clave + ":" + fin));
        if (!navegacion.isEmpty()) filas.add(navegacion);
        String texto = "📍 <b>¿Qué lugar buscas?</b>\n<i>Coincidencias para «" + Formato.html(consulta) + "»</i>"
                + (total > LUGARES_POR_PAGINA ? "\nOpciones <b>" + (inicio + 1) + "–" + fin + "</b> de " + total : "");
        return new Listado(texto, InlineKeyboardMarkup.builder().keyboard(filas).build());
    }
}
