package com.jokkorm.domain.physical;

/**
 * Où en est une boîte dans le parcours du magasin (étude du 26 novembre 2026, décision T1).
 *
 * <p>Calculé à partir de ce qui est déjà en base, jamais stocké. Les états sont testés dans l'ordre de
 * cette énumération et le premier qui convient l'emporte : chaque boîte en a un seul, et la somme des
 * compteurs fait le total des boîtes (invariant 1 du pattern 06).
 *
 * <p>L'état « hors rayon, place gardée » (décision T3) viendra avec le motif au retrait.
 */
public enum BoxStage {
    /** Boîte éliminée : son code n'est jamais réutilisé. */
    DESTROYED,
    /** Prêt sorti, en cours ou en retard : le fantôme garde sa place. */
    ON_LOAN,
    /** Posée sur un emplacement. */
    SHELVED,
    /** Retirée de sa tablette, pas pointée depuis : sa place est libérée. */
    REMOVED,
    /** Arrivée pointée, sans emplacement : à ranger. */
    ARRIVED,
    /** Des dossiers mis en boîte ici, jamais pointée ni rangée. */
    IN_PREPARATION,
    /** Créée et étiquetée, vide, jamais pointée : en stock ou chez le service versant. */
    LABELLED;

    /** États qui demandent une action en magasin (la liste « À terminer »), hors prêts en retard. */
    public boolean toFinish() {
        return this == REMOVED || this == ARRIVED || this == IN_PREPARATION;
    }
}
