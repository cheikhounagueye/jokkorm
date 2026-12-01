package com.jokkorm.application.physical;

import com.jokkorm.application.audit.AuditChainService;
import com.jokkorm.commons.tenancy.TenantContext;
import com.jokkorm.commons.tenancy.TenantId;
import com.jokkorm.domain.audit.AuditTargetType;
import com.jokkorm.domain.physical.BoxStage;
import com.jokkorm.domain.physical.MagasinFollowUpQueries;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.BoxPage;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.BoxSort;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.BoxStatus;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.Gesture;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.GestureKind;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.StageCount;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.Untraced;
import com.jokkorm.domain.physical.PhysicalContainer;
import com.jokkorm.domain.physical.PhysicalContainerRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Suivi du magasin (étude du 26 novembre 2026, lot S1) : où en sont les boîtes, ce qui reste à faire,
 * qui a fait quoi. Lecture seule : tout vient de ce qui est déjà enregistré.
 *
 * <p>Le retard en zone tampon se compte comme l'alerte des 14 jours (pattern 12, règle 4) : depuis
 * l'entrée dans la zone (création, arrivée ou retrait, le plus récent), même seuil réglable.
 */
@Service
public class MagasinFollowUpService {

    static final int TO_FINISH_LIMIT = 300;
    static final int MAX_GESTURES = 1000;
    static final int MAX_PAGE = 200;

    /** Une boîte à terminer, avec ce qu'il reste à faire. */
    public record Pending(BoxStatus box, boolean overdue, String nextAction) {}

    /** Le tableau de bord : compteurs par état, et la liste à terminer. */
    public record Summary(long thresholdDays, long total, List<StageCount> stages, List<Pending> toFinish,
                          boolean truncated) {}

    /** Une boîte : son état, sa frise de vie, et l'état de sa chaîne d'audit. */
    public record BoxView(BoxStatus box, boolean overdue, String nextAction, Instant createdAt,
                          List<Gesture> gestures, boolean chainIntact) {}

    private final MagasinFollowUpQueries queries;
    private final PhysicalContainerRepository containers;
    private final AuditChainService audit;
    private final Clock clock;
    private final long alertDays;

    public MagasinFollowUpService(
        MagasinFollowUpQueries queries,
        PhysicalContainerRepository containers,
        AuditChainService audit,
        Clock clock,
        @Value("${jokkorm.physical.buffer-zone-alert-days:14}") long alertDays) {
        this.queries = queries;
        this.containers = containers;
        this.audit = audit;
        this.clock = clock;
        this.alertDays = Math.max(0, alertDays);
    }

    @Transactional(readOnly = true)
    public Summary summary() {
        TenantId tenant = TenantContext.current();
        Instant now = clock.instant();
        Instant threshold = threshold(now);
        List<StageCount> stages = List.copyOf(queries.countByStage(tenant, threshold, now).values());
        long total = stages.stream().mapToLong(StageCount::count).sum();
        List<BoxStatus> boxes = queries.toFinish(tenant, now, TO_FINISH_LIMIT + 1);
        List<Pending> pending = new ArrayList<>();
        for (BoxStatus b : boxes.subList(0, Math.min(boxes.size(), TO_FINISH_LIMIT))) {
            pending.add(new Pending(b, overdue(b, threshold, now), nextAction(b, overdue(b, threshold, now))));
        }
        return new Summary(alertDays, total, stages, pending, boxes.size() > TO_FINISH_LIMIT);
    }

    /** Les boîtes d'un état (une tuile du parcours), page par page, avec ce qu'il reste à faire. */
    public record StageList(BoxStage stage, long total, int offset, List<Pending> boxes) {}

    @Transactional(readOnly = true)
    public StageList boxes(BoxStage stage, String query, BoxSort sort, boolean descending, int offset, int limit) {
        TenantId tenant = TenantContext.current();
        Instant now = clock.instant();
        Instant threshold = threshold(now);
        int from = Math.max(0, offset);
        BoxPage page = queries.byStage(tenant, stage, query, sort, descending, from,
            Math.max(1, Math.min(limit, MAX_PAGE)));
        List<Pending> boxes = new ArrayList<>(page.boxes().size());
        for (BoxStatus b : page.boxes()) {
            boolean late = overdue(b, threshold, now);
            boxes.add(new Pending(b, late, nextAction(b, late)));
        }
        return new StageList(stage, page.total(), from, boxes);
    }

    /** Journal des gestes, le plus récent d'abord. {@code actor} null = tout le monde. */
    @Transactional(readOnly = true)
    public List<Gesture> journal(Instant since, String actor, int limit) {
        String who = actor == null || actor.isBlank() ? null : actor.strip();
        return queries.gestures(TenantContext.current(), since, who, null, clamp(limit));
    }

    @Transactional(readOnly = true)
    public BoxView box(UUID containerId) {
        TenantId tenant = TenantContext.current();
        PhysicalContainer c = containers.findById(tenant, containerId)
            .orElseThrow(() -> new PhysicalContainerNotFoundException("Boîte introuvable dans cet espace : " + containerId));
        BoxStatus status = queries.status(tenant, containerId)
            .orElseThrow(() -> new PhysicalContainerNotFoundException("Boîte introuvable dans cet espace : " + containerId));
        Instant now = clock.instant();
        boolean late = overdue(status, threshold(now), now);
        List<Gesture> gestures = collapseReprints(queries.gestures(tenant, null, null, containerId, MAX_GESTURES));
        // Une boîte créée seule n'a pas de trace de création : on la date d'après la boîte elle-même.
        if (gestures.stream().noneMatch(g -> g.kind() == GestureKind.CREATED)) {
            gestures.add(new Gesture(c.createdAt(), null, GestureKind.CREATED, c.id(), c.barcode(),
                c.label(), null, null, 0, List.of(), null));
        }
        // Des dossiers sans geste d'entrée : la frise le dit, pour que son compte égale celui de la boîte.
        // Date inconnue : juste au-dessus de la création, le seul point sûr.
        Untraced untraced = queries.untraced(tenant, containerId);
        if (untraced.count() > 0) {
            int created = 0;
            while (created < gestures.size() && gestures.get(created).kind() != GestureKind.CREATED) created++;
            gestures.add(created, new Gesture(null, null, GestureKind.UNTRACED, c.id(), c.barcode(), c.label(),
                null, null, untraced.count(), untraced.cotes(), null));
        }
        boolean intact = audit.verifyChain(tenant, AuditTargetType.CONTAINER, containerId) < 0;
        return new BoxView(status, late, nextAction(status, late), c.createdAt(), gestures, intact);
    }

    /**
     * Impressions du lot à la suite l'une de l'autre : une seule ligne dans la frise, à la date de la
     * <b>première</b> (c'est elle qui dit depuis quand la boîte a son étiquette), avec le nombre de
     * réimpressions qui ont suivi. Chaque impression reste dans la chaîne d'audit du lot.
     * La liste reçue est du plus récent au plus ancien.
     */
    static List<Gesture> collapseReprints(List<Gesture> gestures) {
        List<Gesture> out = new ArrayList<>();
        int i = 0;
        while (i < gestures.size()) {
            Gesture g = gestures.get(i);
            int j = i + 1;
            while (g.kind() == GestureKind.BATCH_PRINTED && j < gestures.size()
                && gestures.get(j).kind() == GestureKind.BATCH_PRINTED) {
                j++;
            }
            int reprints = j - i - 1;
            if (reprints == 0) {
                out.add(g);
            } else {
                Gesture first = gestures.get(j - 1);
                String then = "puis " + reprints + " réimpression" + (reprints > 1 ? "s" : "") + " "
                    + span(Duration.between(first.at(), g.at()));
                String detail = first.detail() == null ? capitalize(then) : first.detail() + " ; " + then;
                out.add(new Gesture(first.at(), first.actor(), first.kind(), first.containerId(), first.barcode(),
                    first.label(), first.fromPath(), first.toPath(), first.recordCount(), first.cotes(), detail));
            }
            i = j;
        }
        return out;
    }

    /** « dans la même minute », « en 2 min », « en 5 h », « sur 3 jours ». */
    static String span(Duration d) {
        long minutes = d.toMinutes();
        if (minutes < 1) return "dans la même minute";
        if (minutes < 60) return "en " + minutes + " min";
        long hours = d.toHours();
        if (hours < 48) return "en " + hours + " h";
        return "sur " + d.toDays() + " jours";
    }

    private Instant threshold(Instant now) {
        return now.minus(Duration.ofDays(alertDays));
    }

    private static int clamp(int limit) {
        return Math.max(1, Math.min(limit, MAX_GESTURES));
    }

    static boolean overdue(BoxStatus b, Instant threshold, Instant now) {
        return switch (b.stage()) {
            case REMOVED, ARRIVED, IN_PREPARATION -> b.since() != null && b.since().isBefore(threshold);
            case ON_LOAN -> b.loanDue() != null && b.loanDue().isBefore(now);
            default -> false;
        };
    }

    /** Ce qu'il reste à faire, dit de la même façon à l'écran et sur le téléphone. */
    static String nextAction(BoxStatus b, boolean overdue) {
        String place = "la placer : la boîte, puis l'emplacement (2 scans)";
        return switch (b.stage()) {
            case ARRIVED -> b.recordCount() == 0
                ? "Mettre ses dossiers en boîte (À conditionner), puis " + place + "."
                : capitalize(place) + ".";
            case IN_PREPARATION -> "Finir la mise en boîte, puis " + place + ".";
            case REMOVED -> capitalize(place) + ".";
            case ON_LOAN -> overdue
                ? "Retour dépassé : relancer " + (b.loanBorrower() == null ? "l'emprunteur" : b.loanBorrower()) + "."
                : "Chez " + (b.loanBorrower() == null ? "l'emprunteur" : b.loanBorrower()) + " ; rien à faire avant le retour.";
            case LABELLED -> "Rien : en stock ou chez le service versant.";
            case SHELVED, DESTROYED -> null;
        };
    }

    private static String capitalize(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
