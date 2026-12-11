package gasofa.bot;

/**
 * Lo que busca el usuario en cada momento: un carburante ({@link Combustible}) o puntos de recarga
 * eléctrica ({@link Recarga}). Es la preferencia que se guarda por usuario y la que cambian los
 * botones del selector de cada listado.
 *
 * <p>Para añadir un nuevo tipo de búsqueda basta con crear otro tipo que implemente esta interfaz y
 * tratarlo en {@link CheapGasofaBot}; el compilador avisa de los {@code switch} que faltan por
 * completar al ser una interfaz sellada.
 *
 * @author Moisés Pita Merino
 */
sealed interface Modo permits Combustible, Recarga {
    /** Nombre legible para el usuario, por ejemplo «Gasolina 95 E5» o «cargadores eléctricos». */
    String etiqueta();
}
