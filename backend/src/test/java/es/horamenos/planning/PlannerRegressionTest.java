package es.horamenos.planning;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static es.horamenos.planning.PlanningModels.*;
import static es.horamenos.planning.PlanningModels.Island.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Casos del informe de pruebas de horamenos.es, con los horarios publicados. */
class PlannerRegressionTest {
    private static final Set<Mode> BOTH = Set.of(Mode.FERRY, Mode.FLIGHT);
    private static final Set<Mode> FERRY = Set.of(Mode.FERRY);
    private static final Set<Mode> FLIGHT = Set.of(Mode.FLIGHT);
    private static Planner planner;

    @BeforeAll
    static void loadPublishedCatalog() throws Exception {
        planner = new Planner(new TransportCatalog(new DefaultResourceLoader(),
            "classpath:ferries-canarias.csv", "Ferries de referencia", "",
            "classpath:flights-canarias.csv", "Vuelos de referencia", "", "", ""));
    }

    @Test
    void severalIslandsWithSpareDaysAnswerQuickly() {
        assertThat(best(TENERIFE, "2027-02-01", "2027-02-08", List.of(BOTH),
            new Visit(GRAN_CANARIA, 2), new Visit(FUERTEVENTURA, 1)).score()).isLessThanOrEqualTo(260);
        assertThat(best(TENERIFE, "2027-02-01", "2027-02-06", List.of(BOTH),
            new Visit(GRAN_CANARIA, 1), new Visit(LANZAROTE, 1), new Visit(LA_PALMA, 1)).score()).isLessThanOrEqualTo(440);
        assertThat(best(TENERIFE, "2027-01-02", "2027-02-01", List.of(BOTH),
            new Visit(GRAN_CANARIA, 2)).score()).isEqualTo(160);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5})
    void equalPassengersTravelAsWellAsOne(int passengers) {
        var group = Collections.nCopies(passengers, BOTH);
        assertThat(best(TENERIFE, "2027-02-01", "2027-02-03", group, new Visit(LA_PALMA, 2)).score()).isEqualTo(180);
        assertThat(best(TENERIFE, "2027-02-01", "2027-02-03", group, new Visit(LANZAROTE, 2)).score()).isEqualTo(180);
        assertThat(best(LANZAROTE, "2027-02-01", "2027-02-03", group, new Visit(EL_HIERRO, 2)).score()).isEqualTo(360);
    }

    @Test
    void findsTheBestTripForMixedGroupsAndForFiveIslands() {
        assertThat(best(TENERIFE, "2027-02-01", "2027-02-05", List.of(FERRY, FLIGHT, BOTH),
            new Visit(GRAN_CANARIA, 2), new Visit(LANZAROTE, 2)).score()).isLessThanOrEqualTo(466);
        assertThat(best(TENERIFE, "2027-02-01", "2027-02-11", List.of(BOTH),
            new Visit(GRAN_CANARIA, 2), new Visit(LA_GOMERA, 2), new Visit(LA_PALMA, 2),
            new Visit(EL_HIERRO, 2), new Visit(LANZAROTE, 2)).score()).isLessThanOrEqualTo(720);
        assertThat(best(LA_PALMA, "2027-02-03", "2027-02-05", List.of(FERRY, FLIGHT),
            new Visit(EL_HIERRO, 2)).score()).isLessThanOrEqualTo(587);
    }

    @Test
    void widerDateRangesNeverMakeTheTripWorse() {
        for (var end : List.of("2027-02-04", "2027-02-06", "2027-02-12")) {
            assertThat(best(LANZAROTE, "2027-02-01", end, List.of(FERRY, FLIGHT),
                new Visit(FUERTEVENTURA, 2), new Visit(GRAN_CANARIA, 1)).score()).isLessThanOrEqualTo(430);
        }
        for (var end : List.of("2027-02-03", "2027-02-08")) {
            assertThat(best(LANZAROTE, "2027-02-01", end, List.of(FERRY, FLIGHT),
                new Visit(FUERTEVENTURA, 2)).score()).isLessThanOrEqualTo(250);
        }
    }

    @Test
    void differentPassengersVisitingSixIslandsStayWithinTheTimeLimit() {
        assertThat(best(TENERIFE, "2027-01-10", "2027-02-10", List.of(FERRY, FLIGHT, BOTH),
            new Visit(GRAN_CANARIA, 1), new Visit(LA_GOMERA, 1), new Visit(LA_PALMA, 1),
            new Visit(LANZAROTE, 1), new Visit(FUERTEVENTURA, 1), new Visit(EL_HIERRO, 1)).passengerRoutes()).hasSize(3);
    }

    @Test
    void zeroToleranceKeepsExactlyTheRequestedNights() {
        var passenger = new PassengerConstraint("solo", "solo", "", BOTH, false, null, null, null, 0);
        var result = planner.plan(request(TENERIFE, "2027-02-01", "2027-02-08", List.of(passenger), null,
            new Visit(GRAN_CANARIA, 2)));
        assertThat(result.alternatives()).isNotEmpty().allSatisfy(alternative -> {
            var legs = alternative.legs();
            assertThat(ChronoUnit.DAYS.between(legs.getFirst().arrival().toLocalDate(),
                legs.getLast().departure().toLocalDate())).isEqualTo(2);
        });
    }

    @Test
    void preferredModeIsRecommendedFirst() {
        var passengers = List.of(new PassengerConstraint("solo", BOTH));
        var result = planner.plan(request(TENERIFE, "2027-02-01", "2027-02-03", passengers, Mode.FLIGHT,
            new Visit(GRAN_CANARIA, 2)));
        assertThat(result.alternatives().getFirst().legs()).allMatch(leg -> leg.mode() == Mode.FLIGHT);
    }

    @Test
    void doesNotArriveAtNightToLeaveAtDawnWhenThereAreSpareDays() {
        var legs = best(TENERIFE, "2027-02-01", "2027-02-06", List.of(FERRY), new Visit(GRAN_CANARIA, 1)).legs();
        assertThat(Duration.between(legs.getFirst().arrival(), legs.getLast().departure())).isGreaterThan(Duration.ofHours(16));
    }

    private Alternative best(Island home, String start, String end, List<Set<Mode>> group, Visit... visits) {
        var passengers = new ArrayList<PassengerConstraint>();
        for (var modes : group) passengers.add(new PassengerConstraint("p" + passengers.size(), modes));
        var result = assertTimeoutPreemptively(Duration.ofSeconds(20),
            () -> planner.plan(request(home, start, end, passengers, null, visits)));
        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives()).extracting(Alternative::score).isSorted();
        return result.alternatives().getFirst();
    }

    private PlanRequest request(Island home, String start, String end, List<PassengerConstraint> passengers,
                                Mode preferred, Visit... visits) {
        return new PlanRequest(LocalDate.parse(start), LocalDate.parse(end), home, home, List.of(visits), BOTH, preferred, passengers);
    }
}
