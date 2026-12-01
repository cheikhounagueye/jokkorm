package com.jokkorm.adapter.in.web.physical;

import com.jokkorm.application.physical.MagasinFollowUpService;
import com.jokkorm.commons.role.RoleContext;
import com.jokkorm.commons.role.UserRole;
import com.jokkorm.domain.physical.BoxStage;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.BoxSort;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.Gesture;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Suivi du magasin (étude du 26 novembre 2026, lot S1) : lecture seule, réservée au personnel des
 * archives (les codes-barres ne se montrent pas au demandeur, pattern 08).
 */
@RestController
@RequestMapping("/api/v1/physical/magasin")
@Tag(name = "Suivi du magasin", description = "États des boîtes, boîtes à terminer, journal des gestes, frise d'une boîte.")
public class MagasinFollowUpController {

    private final MagasinFollowUpService followUp;

    public MagasinFollowUpController(MagasinFollowUpService followUp) {
        this.followUp = followUp;
    }

    @GetMapping("/follow-up")
    @Operation(
        summary = "Où en sont les boîtes : compteurs par état et liste à terminer.",
        description = "États calculés (DESTROYED, ON_LOAN, SHELVED, REMOVED, ARRIVED, IN_PREPARATION, LABELLED), "
            + "testés dans cet ordre : la somme des compteurs fait le total. À terminer : boîtes retirées, arrivées, "
            + "en préparation, et prêts en retard, la plus ancienne d'abord, avec la prochaine action. Retard en zone "
            + "tampon : même calcul et même seuil que l'alerte des 14 jours.")
    public MagasinFollowUpService.Summary summary() {
        requireStaff();
        return followUp.summary();
    }

    @GetMapping("/boxes")
    @Operation(
        summary = "Les boîtes d'un état (une tuile du parcours), page par page.",
        description = "stage = DESTROYED, ON_LOAN, SHELVED, REMOVED, ARRIVED, IN_PREPARATION ou LABELLED (même calcul que "
            + "les compteurs). q cherche dans le code, le libellé, l'adresse, l'emprunteur et la personne. sort = BOX, "
            + "SINCE, BY, WHERE ou RECORDS (desc=true pour l'ordre inverse), sur toute la liste ; sans sort : rangées "
            + "par adresse, prêts par retour prévu, zone tampon la plus ancienne d'abord. limit ≤ 200.")
    public MagasinFollowUpService.StageList boxes(
        @RequestParam BoxStage stage,
        @RequestParam(required = false) String q,
        @RequestParam(required = false) BoxSort sort,
        @RequestParam(defaultValue = "false") boolean desc,
        @RequestParam(defaultValue = "0") int offset,
        @RequestParam(defaultValue = "50") int limit) {
        requireStaff();
        return followUp.boxes(stage, q, sort, desc, offset, limit);
    }

    @GetMapping("/journal")
    @Operation(
        summary = "Journal des gestes, le plus récent d'abord.",
        description = "Arrivées, placements, déplacements, retraits, changements de format, dossiers mis en boîte ou "
            + "transférés (regroupés par minute et par personne), prêts. Lu dans la chaîne d'audit et le journal des "
            + "mouvements. actor = une seule personne ; limit ≤ 1000.")
    public List<Gesture> journal(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant since,
        @RequestParam(required = false) String actor,
        @RequestParam(defaultValue = "300") int limit) {
        requireStaff();
        return followUp.journal(since, actor, limit);
    }

    @GetMapping("/containers/{id}/follow-up")
    @Operation(
        summary = "Une boîte : son état, la prochaine action et sa frise de vie.",
        description = "Frise : création (et lot), arrivée, placements, retraits, dossiers entrés et sortis, prêts. "
            + "chainIntact = la chaîne d'audit de la boîte est vérifiée intacte.")
    public MagasinFollowUpService.BoxView box(@PathVariable UUID id) {
        requireStaff();
        return followUp.box(id);
    }

    private static void requireStaff() {
        RoleContext.requireAny(UserRole.ARCHIVIST, UserRole.ARCHIVES_HEAD, UserRole.AUDITOR);
    }
}
