package com.jokkorm.domain.physical;

import com.jokkorm.commons.tenancy.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Lectures du suivi du magasin (étude du 26 novembre 2026, lot S1) : l'état de chaque boîte et le
 * journal des gestes, lus dans ce qui est déjà enregistré (boîtes, prêts, chaîne d'audit, mouvements
 * des dossiers). Rien n'est écrit.
 */
public interface MagasinFollowUpQueries {

    /** Une boîte, son état et de quoi dire depuis quand, par qui, et d'où. */
    record BoxStatus(
        UUID id,
        String barcode,
        String label,
        ContainerState state,
        BoxStage stage,
        /** Entrée dans la zone tampon (création, arrivée ou retrait, le plus récent) ; pour un prêt, le retour prévu. */
        Instant since,
        /** Qui a fait le dernier geste qui l'a mise dans cet état, s'il est connu. */
        String by,
        /** Pour une boîte retirée : le chemin de l'emplacement quitté. */
        String fromPath,
        long recordCount,
        UUID positionId,
        String loanBorrower,
        Instant loanDue,
        /** Le chemin de sa place (rangée, ou gardée pendant un prêt). */
        String positionPath) {}

    /** Une page de boîtes d'un état, et combien il y en a en tout. */
    record BoxPage(long total, List<BoxStatus> boxes) {}

    /** Les colonnes d'une liste de boîtes qu'on peut trier. */
    enum BoxSort {
        /** Le libellé (ou le code). */
        BOX,
        /** Depuis quand ; pour un prêt, le retour prévu. */
        SINCE,
        /** Qui a fait le dernier geste. */
        BY,
        /** L'adresse ; pour un prêt, l'emprunteur ; pour une boîte retirée, la place quittée. */
        WHERE,
        /** Le nombre de dossiers. */
        RECORDS
    }

    /**
     * Les boîtes d'un état, page par page. {@code query} cherche dans le code, le libellé, l'adresse,
     * l'emprunteur et la personne (null = toutes). {@code sort} null = l'ordre propre à l'état : rangées
     * par adresse, prêts par retour prévu, zone tampon la plus ancienne d'abord, étiquetées par code,
     * détruites la plus récente d'abord.
     */
    BoxPage byStage(TenantId tenant, BoxStage stage, String query, BoxSort sort, boolean descending,
                    int offset, int limit);

    /** Compteur d'un état : total, et combien sont en retard. */
    record StageCount(BoxStage stage, long count, long overdue) {}

    /**
     * Compteurs par état. {@code bufferThreshold} : une boîte en zone tampon entrée avant est en retard ;
     * {@code now} : un prêt dont le retour prévu est passé est en retard.
     */
    Map<BoxStage, StageCount> countByStage(TenantId tenant, Instant bufferThreshold, Instant now);

    /** Les boîtes à terminer (retirées, arrivées, en préparation) et les prêts en retard, la plus ancienne d'abord. */
    List<BoxStatus> toFinish(TenantId tenant, Instant now, int limit);

    /** L'état d'une boîte. */
    Optional<BoxStatus> status(TenantId tenant, UUID containerId);

    /** Ce qu'un geste a fait à une boîte. */
    enum GestureKind {
        CREATED, BATCH_PRINTED, RECEIVED, PLACED, MOVED, REMOVED, FORMAT_CHANGED,
        /** Des dossiers mis dans la boîte (premier rangement), regroupés par minute et par personne. */
        FILLED,
        /** Des dossiers transférés dans la boîte depuis une autre. */
        TRANSFERRED_IN,
        /** Des dossiers transférés hors de la boîte (vu depuis la boîte d'origine). */
        TRANSFERRED_OUT,
        LOAN_REQUESTED, LOAN_OUT, LOAN_RETURNED, LOAN_CANCELLED,
        /**
         * Frise d'une boîte seulement : des dossiers sont dans la boîte sans aucun mouvement qui les y fasse
         * entrer (données reprises ou mises en boîte hors de JokkoRM). Date et auteur inconnus.
         */
        UNTRACED
    }

    /** Les dossiers d'une boîte entrés sans trace : combien, et leurs premières cotes. */
    record Untraced(int count, List<String> cotes) {}

    /**
     * Un geste du journal. {@code fromPath}/{@code toPath} : chemins d'emplacement ; pour un transfert de
     * dossiers, {@code fromPath} porte le code de la boîte d'origine (ou d'arrivée, vu de l'origine).
     */
    record Gesture(
        Instant at,
        String actor,
        GestureKind kind,
        UUID containerId,
        String barcode,
        String label,
        String fromPath,
        String toPath,
        int recordCount,
        List<String> cotes,
        String detail) {}

    /**
     * Journal des gestes, le plus récent d'abord.
     *
     * @param since   gestes à partir de cet instant (null = depuis toujours)
     * @param actor   seulement ceux de cette personne (null = tous)
     * @param containerId seulement ceux de cette boîte (null = toutes) ; avec une boîte, le journal
     *                comprend aussi sa création, son lot et les dossiers qui en sont sortis
     */
    List<Gesture> gestures(TenantId tenant, Instant since, String actor, UUID containerId, int limit);

    /** Les dossiers présents dans la boîte qu'aucun mouvement n'y a fait entrer. */
    Untraced untraced(TenantId tenant, UUID containerId);
}
