package com.jokkorm.application.physical;

import static org.assertj.core.api.Assertions.assertThat;

import com.jokkorm.domain.physical.MagasinFollowUpQueries.Gesture;
import com.jokkorm.domain.physical.MagasinFollowUpQueries.GestureKind;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MagasinFollowUpServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-24T23:27:43Z");

    private static Gesture g(GestureKind kind, Instant at, String actor, String detail) {
        return new Gesture(at, actor, kind, null, null, null, null, null, 0, List.of(), detail);
    }

    @Test
    @DisplayName("Impressions à la suite : une ligne à la date de la première, avec le nombre de réimpressions")
    void reprintsKeepTheFirst() {
        List<Gesture> newestFirst = List.of(
            g(GestureKind.RECEIVED, T0.plus(Duration.ofDays(2)), "bamba", null),
            g(GestureKind.BATCH_PRINTED, T0.plusSeconds(86), "test", "Les 20 boîtes du lot"),
            g(GestureKind.BATCH_PRINTED, T0.plusSeconds(13), "test", "Les 20 boîtes du lot"),
            g(GestureKind.BATCH_PRINTED, T0, "archiviste", "Les 20 boîtes du lot"),
            g(GestureKind.REMOVED, T0.minusSeconds(300), "bamba", null));

        List<Gesture> out = MagasinFollowUpService.collapseReprints(newestFirst);

        assertThat(out).extracting(Gesture::kind).containsExactly(
            GestureKind.RECEIVED, GestureKind.BATCH_PRINTED, GestureKind.REMOVED);
        Gesture printed = out.get(1);
        assertThat(printed.at()).isEqualTo(T0);
        assertThat(printed.actor()).isEqualTo("archiviste");
        assertThat(printed.detail()).isEqualTo("Les 20 boîtes du lot ; puis 2 réimpressions en 1 min");
    }

    @Test
    @DisplayName("Une impression seule reste telle quelle ; des impressions séparées par un geste ne se regroupent pas")
    void singlePrintsUntouched() {
        List<Gesture> newestFirst = List.of(
            g(GestureKind.BATCH_PRINTED, T0.plus(Duration.ofDays(3)), "a", "Les 20 boîtes du lot"),
            g(GestureKind.PLACED, T0.plus(Duration.ofDays(1)), "b", null),
            g(GestureKind.BATCH_PRINTED, T0, "c", "Les 20 boîtes du lot"));

        assertThat(MagasinFollowUpService.collapseReprints(newestFirst)).isEqualTo(newestFirst);
    }

    @Test
    @DisplayName("Durée des réimpressions dite simplement")
    void span() {
        assertThat(MagasinFollowUpService.span(Duration.ofSeconds(20))).isEqualTo("dans la même minute");
        assertThat(MagasinFollowUpService.span(Duration.ofMinutes(2))).isEqualTo("en 2 min");
        assertThat(MagasinFollowUpService.span(Duration.ofHours(5))).isEqualTo("en 5 h");
        assertThat(MagasinFollowUpService.span(Duration.ofDays(3))).isEqualTo("sur 3 jours");
    }
}
