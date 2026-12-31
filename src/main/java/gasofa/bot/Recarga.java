package gasofa.bot;

/**
 * Modos de búsqueda de puntos de recarga eléctrica.
 *
 * @author Moisés Pita Merino
 */
enum Recarga implements Modo {
    /** Cualquier punto de recarga, sea cual sea su potencia. */
    TODAS("cargadores eléctricos"),
    /** Solo puntos con al menos {@value #POTENCIA_RAPIDA_KW} kW, para recargar en minutos. */
    RAPIDA("carga rápida (50 kW o más)");

    /**
     * Potencia mínima de un punto de carga rápida. Es el umbral habitual del sector y el que usa la
     * normativa europea (AFIR) para la recarga rápida en corriente continua.
     */
    static final double POTENCIA_RAPIDA_KW = 50;

    private final String etiqueta;

    /** Define la etiqueta que identifica este filtro de recarga. */
    Recarga(String etiqueta) {
        this.etiqueta = etiqueta;
    }

    @Override
    public String etiqueta() {
        return etiqueta;
    }

    /** Indica si un punto con esa potencia máxima cumple este modo. */
    boolean admite(double potenciaMaxKw) {
        return this == TODAS || potenciaMaxKw >= POTENCIA_RAPIDA_KW;
    }
}
