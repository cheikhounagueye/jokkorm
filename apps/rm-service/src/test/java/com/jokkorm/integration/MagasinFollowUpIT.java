package com.jokkorm.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.jokkorm.application.loan.MarkLoanOutUseCase;
import com.jokkorm.application.loan.RequestLoanUseCase;
import com.jokkorm.application.physical.CreatePhysicalContainerUseCase;
import com.jokkorm.application.physical.CreateStorageLocationUseCase;
import com.jokkorm.application.physical.MagasinFollowUpService;
import com.jokkorm.application.physical.MagasinFollowUpService.Pending;
import com.jokkorm.application.physical.PlaceContainerUseCase;
import com.jokkorm.application.physical.ReceiveContainerUseCase;
import com.jokkorm.application.physical.RemoveContainerFromShelfUseCase;
import com.jokkorm.application.physical.SetStorageLengthUseCase;
import com.jokkorm.application.record.ConditionRecordsUseCase;
import com.jokkorm.boot.Application;
import com.jokkorm.commons.role.RoleContext;
import com.jokkorm.commons.role.UserRole;
import com.jokkorm.commons.tenancy.TenantContext;
import com.jokkorm.commons.tenancy.TenantId;
import com.jokkorm.domain.physical.BoxStage;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.BoxSort;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.Gesture;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.GestureKind;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.StageCount;
import com.jokkorm.domain.physical.PhysicalContainer;
import com.jokkorm.domain.physical.PhysicalContainerRepository;
import com.jokkorm.domain.physical.StorageLocation;
import com.jokkorm.domain.physical.StorageLocationKind;
import com.jokkorm.domain.record.Cote;
import com.jokkorm.domain.record.PhysicalArchiveRecord;
import com.jokkorm.domain.record.PhysicalArchiveRecordRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Suivi du magasin (étude du 26 novembre 2026, lot S1) contre un vrai Postgres : un espace où chaque
 * état de boîte est présent, construit par les vrais gestes.
 */
@SpringBootTest(classes = Application.class)
@Testcontainers
@ActiveProfiles("test")
class MagasinFollowUpIT {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> PG =
        new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("jokkorm_it")
            .withUsername("jokkorm")
            .withPassword("jokkorm")
            .withReuse(true);

    @DynamicPropertySource
    static void registerPgProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.autoconfigure.exclude",
            () -> "org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration");
        registry.add("jokkorm.security.enabled", () -> "false");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired CreateStorageLocationUseCase createLocation;
    @Autowired SetStorageLengthUseCase setLength;
    @Autowired CreatePhysicalContainerUseCase createBox;
    @Autowired PlaceContainerUseCase place;
    @Autowired ReceiveContainerUseCase receive;
    @Autowired RemoveContainerFromShelfUseCase remove;
    @Autowired RequestLoanUseCase requestLoan;
    @Autowired MarkLoanOutUseCase markOut;
    @Autowired ConditionRecordsUseCase condition;
    @Autowired PhysicalArchiveRecordRepository records;
    @Autowired PhysicalContainerRepository containers;
    @Autowired MagasinFollowUpService followUp;

    private TenantId tenant;
    private List<StorageLocation> positions;
    private int boxes;

    @BeforeEach
    void setUp() {
        tenant = TenantId.of("suivi-" + UUID.randomUUID().toString().substring(0, 8));
        jdbc.update("INSERT INTO tenant (id, display_name) VALUES (?, ?)", tenant.value(), "IT " + tenant.value());
        RoleContext.set(Set.of(UserRole.ARCHIVIST));
        positions = as(() -> {
            StorageLocation site = createLocation.createSite("DKR", "Dakar");
            StorageLocation room = createLocation.createChild(site.id(), StorageLocationKind.STOREHOUSE, "SALLE", "Salle IT");
            StorageLocation shelf = createLocation.createChild(room.id(), StorageLocationKind.SHELF, "T01", null);
            setLength.execute(shelf.id(), 1000, "it");
            List<StorageLocation> out = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                StorageLocation rack = createLocation.createChild(shelf.id(), StorageLocationKind.RACK, "" + i, null);
                out.add(createLocation.createChild(rack.id(), StorageLocationKind.POSITION, "01", null));
            }
            return out;
        });
    }

    @AfterEach
    void tearDown() {
        RoleContext.clear();
    }

    private <T> T as(Callable<T> body) {
        return TenantContext.callWithUnchecked(tenant, body);
    }

    private PhysicalContainer box() {
        String label = "Boîte suivi n° " + (++boxes);
        return as(() -> createBox.execute(label, null, null));
    }

    /** Huit boîtes, une par état (deux arrivées : l'une retirée puis pointée de nouveau). */
    private record Scene(PhysicalContainer labelled, PhysicalContainer arrived, PhysicalContainer shelved,
                         PhysicalContainer removed, PhysicalContainer reReceived, PhysicalContainer prep,
                         PhysicalContainer loaned, PhysicalContainer destroyed) {}

    private Scene scene() {
        PhysicalContainer labelled = box();
        PhysicalContainer arrived = box();
        as(() -> receive.execute(arrived.barcode(), "awa"));
        PhysicalContainer shelved = box();
        as(() -> place.execute(shelved.id(), positions.get(0).id(), "it"));
        PhysicalContainer removed = box();
        as(() -> place.execute(removed.id(), positions.get(1).id(), "it"));
        as(() -> remove.execute(removed.id(), positions.get(1).id(), "moussa"));
        PhysicalContainer reReceived = box();
        as(() -> place.execute(reReceived.id(), positions.get(2).id(), "it"));
        as(() -> remove.execute(reReceived.id(), positions.get(2).id(), "it"));
        as(() -> receive.execute(reReceived.barcode(), "it"));
        PhysicalContainer prep = box();
        for (String c : List.of("SUIVI/A/" + boxes, "SUIVI/B/" + boxes)) {
            as(() -> records.save(PhysicalArchiveRecord.register(tenant, Cote.of(c), Instant.now())));
        }
        as(() -> condition.execute(prep.barcode(), List.of("SUIVI/A/" + boxes, "SUIVI/B/" + boxes), "fatou"));
        PhysicalContainer loaned = box();
        as(() -> place.execute(loaned.id(), positions.get(3).id(), "it"));
        var loan = as(() -> requestLoan.execute(loaned.id(), "Awa Diop", "DRH", "Audit",
            Instant.now().plus(Duration.ofDays(7)), "it"));
        as(() -> markOut.execute(loan.id(), "it"));
        PhysicalContainer destroyed = box();
        as(() -> {
            PhysicalContainer d = containers.findById(tenant, destroyed.id()).orElseThrow();
            d.destroy(Instant.now());
            return containers.save(d);
        });
        return new Scene(labelled, arrived, shelved, removed, reReceived, prep, loaned, destroyed);
    }

    private static Map<UUID, Pending> byBox(List<Pending> pending) {
        return pending.stream().collect(Collectors.toMap(p -> p.box().id(), Function.identity()));
    }

    @Test
    @DisplayName("Chaque boîte a un seul état ; la somme des compteurs fait le total ; « à terminer » liste les bonnes boîtes")
    void stagesAndToFinish() {
        Scene s = scene();
        MagasinFollowUpService.Summary sum = as(() -> followUp.summary());

        Map<BoxStage, Long> counts = sum.stages().stream()
            .collect(Collectors.toMap(StageCount::stage, StageCount::count));
        assertThat(counts).containsEntry(BoxStage.LABELLED, 1L).containsEntry(BoxStage.ARRIVED, 2L)
            .containsEntry(BoxStage.SHELVED, 1L).containsEntry(BoxStage.REMOVED, 1L)
            .containsEntry(BoxStage.IN_PREPARATION, 1L).containsEntry(BoxStage.ON_LOAN, 1L)
            .containsEntry(BoxStage.DESTROYED, 1L);
        assertThat(sum.total()).isEqualTo(8).isEqualTo(boxes);

        Map<UUID, Pending> pending = byBox(sum.toFinish());
        assertThat(pending.keySet()).containsExactlyInAnyOrder(
            s.arrived().id(), s.reReceived().id(), s.removed().id(), s.prep().id());

        Pending removed = pending.get(s.removed().id());
        assertThat(removed.box().stage()).isEqualTo(BoxStage.REMOVED);
        assertThat(removed.box().by()).isEqualTo("moussa");
        assertThat(removed.box().fromPath()).endsWith("T01/2/01");
        assertThat(pending.get(s.reReceived().id()).box().stage()).isEqualTo(BoxStage.ARRIVED);
        assertThat(pending.get(s.arrived().id()).box().by()).isEqualTo("awa");
        assertThat(pending.get(s.arrived().id()).nextAction()).startsWith("Mettre ses dossiers en boîte");
        Pending prep = pending.get(s.prep().id());
        assertThat(prep.box().by()).isEqualTo("fatou");
        assertThat(prep.box().recordCount()).isEqualTo(2);
        assertThat(prep.nextAction()).startsWith("Finir la mise en boîte");
        assertThat(sum.toFinish()).noneMatch(Pending::overdue);
    }

    @Test
    @DisplayName("Retards : zone tampon au-delà de 14 jours (même calcul que l'alerte), prêt dont le retour est passé")
    void overdue() {
        Scene s = scene();
        Instant old = Instant.now().minus(Duration.ofDays(20));
        jdbc.update("UPDATE physical_container SET created_at = ?, received_at = ? WHERE id = ?",
            java.sql.Timestamp.from(old), java.sql.Timestamp.from(old), s.arrived().id());
        jdbc.update("UPDATE physical_loan SET expected_return_at = ? WHERE container_id = ?",
            java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(1))), s.loaned().id());

        MagasinFollowUpService.Summary sum = as(() -> followUp.summary());
        Map<BoxStage, StageCount> counts = sum.stages().stream()
            .collect(Collectors.toMap(StageCount::stage, Function.identity()));
        assertThat(counts.get(BoxStage.ARRIVED).overdue()).isEqualTo(1);
        assertThat(counts.get(BoxStage.ON_LOAN).overdue()).isEqualTo(1);

        Map<UUID, Pending> pending = byBox(sum.toFinish());
        assertThat(pending.get(s.arrived().id()).overdue()).isTrue();
        assertThat(pending.get(s.loaned().id()).overdue()).isTrue();
        assertThat(pending.get(s.loaned().id()).nextAction()).contains("relancer Awa Diop");
        // La plus ancienne en haut.
        assertThat(sum.toFinish().get(0).box().id()).isEqualTo(s.arrived().id());
    }

    @Test
    @DisplayName("Journal : les gestes de tout le monde ou d'une personne ; les dossiers mis en boîte sont regroupés")
    void journal() {
        Scene s = scene();
        Instant since = Instant.now().minus(Duration.ofHours(1));

        List<Gesture> moussa = as(() -> followUp.journal(since, "moussa", 100));
        assertThat(moussa).singleElement().satisfies(g -> {
            assertThat(g.kind()).isEqualTo(GestureKind.REMOVED);
            assertThat(g.containerId()).isEqualTo(s.removed().id());
            assertThat(g.fromPath()).endsWith("T01/2/01");
        });

        List<Gesture> all = as(() -> followUp.journal(since, null, 100));
        assertThat(all).filteredOn(g -> g.kind() == GestureKind.FILLED).singleElement().satisfies(g -> {
            assertThat(g.containerId()).isEqualTo(s.prep().id());
            assertThat(g.recordCount()).isEqualTo(2);
            assertThat(g.cotes()).hasSize(2);
            assertThat(g.actor()).isEqualTo("fatou");
        });
        assertThat(all).extracting(Gesture::kind).contains(GestureKind.RECEIVED, GestureKind.PLACED,
            GestureKind.REMOVED, GestureKind.LOAN_REQUESTED, GestureKind.LOAN_OUT);
        for (int i = 1; i < all.size(); i++) {
            assertThat(all.get(i - 1).at()).isAfterOrEqualTo(all.get(i).at());
        }
        assertThat(as(() -> followUp.journal(Instant.now().plusSeconds(60), null, 100))).isEmpty();
    }

    @Test
    @DisplayName("Frise d'une boîte : du plus récent à la création, prêts compris, chaîne d'audit intacte")
    void boxTimeline() {
        Scene s = scene();
        var view = as(() -> followUp.box(s.reReceived().id()));
        assertThat(view.box().stage()).isEqualTo(BoxStage.ARRIVED);
        assertThat(view.gestures()).extracting(Gesture::kind).containsExactly(
            GestureKind.RECEIVED, GestureKind.REMOVED, GestureKind.PLACED, GestureKind.CREATED);
        assertThat(view.chainIntact()).isTrue();

        var loaned = as(() -> followUp.box(s.loaned().id()));
        assertThat(loaned.box().stage()).isEqualTo(BoxStage.ON_LOAN);
        assertThat(loaned.box().loanBorrower()).isEqualTo("Awa Diop");
        assertThat(loaned.gestures()).extracting(Gesture::kind)
            .containsSubsequence(GestureKind.LOAN_OUT, GestureKind.LOAN_REQUESTED, GestureKind.PLACED);
        assertThat(loaned.gestures()).filteredOn(g -> g.kind() == GestureKind.LOAN_OUT)
            .extracting(Gesture::detail).containsExactly("Awa Diop");

        var prep = as(() -> followUp.box(s.prep().id()));
        assertThat(prep.gestures()).extracting(Gesture::kind).containsExactly(GestureKind.FILLED, GestureKind.CREATED);
    }

    @Test
    @DisplayName("Chaque tuile montre ses boîtes : autant que son compteur, avec l'adresse, la recherche et les pages")
    void boxesByStage() {
        Scene s = scene();
        Map<BoxStage, Long> counts = as(() -> followUp.summary()).stages().stream()
            .collect(Collectors.toMap(StageCount::stage, StageCount::count));
        for (BoxStage stage : BoxStage.values()) {
            var list = as(() -> followUp.boxes(stage, null, null, false, 0, 50));
            assertThat(list.total()).as(stage.name()).isEqualTo(counts.get(stage));
            assertThat(list.boxes()).as(stage.name()).hasSize(counts.get(stage).intValue())
                .allSatisfy(p -> assertThat(p.box().stage()).isEqualTo(stage));
        }

        var shelved = as(() -> followUp.boxes(BoxStage.SHELVED, null, null, false, 0, 50)).boxes();
        assertThat(shelved).extracting(p -> p.box().id()).containsExactly(s.shelved().id());
        assertThat(shelved.get(0).box().positionPath()).endsWith("T01/1/01");
        assertThat(shelved.get(0).box().by()).isEqualTo("it");
        assertThat(shelved.get(0).nextAction()).isNull();

        var loaned = as(() -> followUp.boxes(BoxStage.ON_LOAN, "awa", null, false, 0, 50)).boxes();
        assertThat(loaned).extracting(p -> p.box().id()).containsExactly(s.loaned().id());
        assertThat(loaned.get(0).box().loanBorrower()).isEqualTo("Awa Diop");
        assertThat(as(() -> followUp.boxes(BoxStage.SHELVED, "T01/1", null, false, 0, 50)).total()).isEqualTo(1);
        assertThat(as(() -> followUp.boxes(BoxStage.SHELVED, "introuvable", null, false, 0, 50)).boxes()).isEmpty();
        assertThat(as(() -> followUp.boxes(BoxStage.SHELVED, "100%_", null, false, 0, 50)).boxes()).isEmpty();

        var first = as(() -> followUp.boxes(BoxStage.ARRIVED, null, null, false, 0, 1));
        var second = as(() -> followUp.boxes(BoxStage.ARRIVED, null, null, false, 1, 1));
        assertThat(first.total()).isEqualTo(2);
        assertThat(first.boxes()).hasSize(1);
        assertThat(second.boxes()).hasSize(1);
        assertThat(List.of(first.boxes().get(0).box().id(), second.boxes().get(0).box().id()))
            .containsExactlyInAnyOrder(s.arrived().id(), s.reReceived().id());

        // Tri sur toute la liste, dans les deux sens ; la personne se cherche aussi.
        Function<MagasinFollowUpService.StageList, List<UUID>> ids =
            l -> l.boxes().stream().map(p -> p.box().id()).toList();
        assertThat(ids.apply(as(() -> followUp.boxes(BoxStage.ARRIVED, null, BoxSort.BY, false, 0, 50))))
            .containsExactly(s.arrived().id(), s.reReceived().id());                     // « awa » avant « it »
        assertThat(ids.apply(as(() -> followUp.boxes(BoxStage.ARRIVED, null, BoxSort.BY, true, 0, 1))))
            .containsExactly(s.reReceived().id());
        assertThat(ids.apply(as(() -> followUp.boxes(BoxStage.ARRIVED, null, BoxSort.BOX, true, 0, 50))))
            .containsExactly(s.reReceived().id(), s.arrived().id());                     // n° 5 avant n° 2
        assertThat(ids.apply(as(() -> followUp.boxes(BoxStage.ARRIVED, "awa", null, false, 0, 50))))
            .containsExactly(s.arrived().id());
        assertThat(as(() -> followUp.boxes(BoxStage.REMOVED, null, BoxSort.WHERE, false, 0, 50)).boxes())
            .extracting(p -> p.box().fromPath()).allSatisfy(f -> assertThat(f).endsWith("T01/2/01"));
        assertThat(as(() -> followUp.boxes(BoxStage.SHELVED, "T01 · 1 · 01", BoxSort.RECORDS, true, 0, 50)).total())
            .isEqualTo(1);
    }

    @Test
    @DisplayName("Frise : un dossier mis dans la boîte sans mouvement (données reprises) est dit, pour que les comptes concordent")
    void untracedRecords() {
        Scene s = scene();
        String cote = "SUIVI/REPRIS/1";
        as(() -> records.save(PhysicalArchiveRecord.register(tenant, Cote.of(cote), Instant.now())));
        jdbc.update("UPDATE physical_archive_record SET container_id = ? WHERE tenant_id = ? AND cote = ?",
            s.prep().id(), tenant.value(), cote);

        var prep = as(() -> followUp.box(s.prep().id()));
        assertThat(prep.box().recordCount()).isEqualTo(3);
        assertThat(prep.gestures()).extracting(Gesture::kind)
            .containsExactly(GestureKind.FILLED, GestureKind.UNTRACED, GestureKind.CREATED);
        Gesture untraced = prep.gestures().get(1);
        assertThat(untraced.at()).isNull();
        assertThat(untraced.recordCount()).isEqualTo(1);
        assertThat(untraced.cotes()).containsExactly(cote);
        assertThat(prep.gestures().stream().mapToInt(Gesture::recordCount).sum()).isEqualTo(3);

        // Une boîte dont tous les dossiers sont entrés par un geste n'a pas cette ligne.
        var arrived = as(() -> followUp.box(s.arrived().id()));
        assertThat(arrived.gestures()).extracting(Gesture::kind).doesNotContain(GestureKind.UNTRACED);
    }
}
