package es.horamenos.planning;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.DefaultResourceLoader;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static es.horamenos.planning.PlanningModels.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Regression matrix for the joint-trip rules applied to passenger routes. */
@SpringBootTest(properties = {
    "app.persistence=file",
    "transport.catalog.csv=classpath:test-services.csv",
    "transport.catalog.source=Pruebas automatizadas",
    "transport.catalog.flights-csv="
})
class PassengerCoordinationMatrixTest {

    @Test
    void checksOriginsDestinationsWindowsIslandCountsAndPassengerRestrictions() throws Exception {
        var catalog = new TransportCatalog(new DefaultResourceLoader(),
            "classpath:test-services.csv", "Pruebas automatizadas");
        var planner = new Planner(catalog);
        var cases = new ArrayList<PlanRequest>();
        var windows = List.of(
            new LocalDate[]{LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 11)},
            new LocalDate[]{LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 13)},
            new LocalDate[]{LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 16)}
        );
        var origins = List.of(Island.TENERIFE, Island.GRAN_CANARIA, Island.FUERTEVENTURA);
        var destinations = List.of(Island.GRAN_CANARIA, Island.TENERIFE, Island.FUERTEVENTURA);
        for (int i = 0; i < origins.size(); i++) {
            for (var window : windows) {
                var visits = List.of(new Visit((origins.get(i) == Island.TENERIFE
                    ? Island.GRAN_CANARIA : Island.TENERIFE), 1));
                var ferryFlight = List.of(new PassengerConstraint("ferry", Set.of(Mode.FERRY)),
                    new PassengerConstraint("flight", Set.of(Mode.FLIGHT)));
                cases.add(new PlanRequest(window[0], window[1], origins.get(i), destinations.get(i),
                    visits, Set.of(Mode.FERRY, Mode.FLIGHT), null, ferryFlight));
                var flexibleFerry = List.of(new PassengerConstraint("both", Set.of(Mode.FERRY, Mode.FLIGHT)),
                    new PassengerConstraint("ferry", Set.of(Mode.FERRY)));
                cases.add(new PlanRequest(window[0], window[1], origins.get(i), destinations.get(i),
                    visits, Set.of(Mode.FERRY, Mode.FLIGHT), null, flexibleFerry));
            }
        }

        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            for (var request : cases) {
                var result = planner.plan(request);
                assertThat(result.status()).isIn(Status.SOLUTION_FOUND, Status.NO_SOLUTION, Status.TIME_LIMIT);
                for (var alternative : result.alternatives()) assertJointAlternative(alternative, request);
            }
        });
        assertThat(cases).hasSize(18);
    }

    @Test
    void checksRepresentativeCasesAgainstTheProductionCatalog() throws Exception {
        var catalog = new TransportCatalog(new DefaultResourceLoader(),
            "classpath:ferries-canarias.csv", "Ferries de prueba", "",
            "classpath:flights-canarias.csv", "Vuelos de prueba", "", "", "");
        var planner = new Planner(catalog);
        var requests = List.of(
            request(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 14), Island.TENERIFE, Island.TENERIFE,
                List.of(new Visit(Island.GRAN_CANARIA, 1)), Set.of(Mode.FERRY, Mode.FLIGHT)),
            request(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 18), Island.GRAN_CANARIA, Island.GRAN_CANARIA,
                List.of(new Visit(Island.FUERTEVENTURA, 2), new Visit(Island.LANZAROTE, 2)), Set.of(Mode.FERRY, Mode.FLIGHT)),
            request(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 20), Island.TENERIFE, Island.TENERIFE,
                List.of(new Visit(Island.LA_PALMA, 2), new Visit(Island.EL_HIERRO, 2)), Set.of(Mode.FERRY, Mode.FLIGHT))
        );
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            for (var request : requests) {
                var result = planner.plan(request);
                assertThat(result.status()).isIn(Status.SOLUTION_FOUND, Status.NO_SOLUTION, Status.TIME_LIMIT);
                for (var alternative : result.alternatives()) assertJointAlternative(alternative, request);
            }
        });
    }

    private PlanRequest request(LocalDate start, LocalDate end, Island origin, Island destination,
                                List<Visit> visits, Set<Mode> modes) {
        return new PlanRequest(start, end, origin, destination, visits, modes, null,
            List.of(new PassengerConstraint("ferry", Set.of(Mode.FERRY)),
                new PassengerConstraint("flight", Set.of(Mode.FLIGHT))));
    }

    private void assertJointAlternative(Alternative alternative, PlanRequest request) {
        var routes = alternative.passengerRoutes();
        if (routes.size() < 2) return;
        var requested = request.visits().stream().map(Visit::island).distinct().toList();
        var referenceArrivals = arrivals(routes.getFirst().legs(), request);
        var referenceNights = nights(routes.getFirst().legs(), request);
        var referenceOrder = order(routes.getFirst().legs(), requested);
        for (var island : requested) {
            assertThat(referenceArrivals).as("arrival for %s", island).containsKey(island);
            assertThat(referenceNights.getOrDefault(island, 0L)).isGreaterThanOrEqualTo(
                request.visits().stream().filter(v -> v.island() == island).findFirst().orElseThrow().nights());
        }
        for (int i = 1; i < routes.size(); i++) {
            var route = routes.get(i);
            var arrivals = arrivals(route.legs(), request);
            var stayNights = nights(route.legs(), request);
            assertThat(order(route.legs(), requested)).isEqualTo(referenceOrder);
            for (var island : requested) {
                var dayDifference = Math.abs(ChronoUnit.DAYS.between(
                    referenceArrivals.get(island).toLocalDate(), arrivals.get(island).toLocalDate()));
                assertThat(dayDifference).as("arrival difference for %s", island).isLessThanOrEqualTo(1);
                if (island != request.origin() && island != request.destination()) {
                    assertThat(stayNights.get(island)).isEqualTo(referenceNights.get(island));
                }
            }
        }
    }

    private Map<Island, LocalDateTime> arrivals(List<Service> legs, PlanRequest request) {
        var result = new EnumMap<Island, LocalDateTime>(Island.class);
        for (var leg : legs) if (request.visits().stream().anyMatch(v -> v.island() == leg.destination()))
            result.putIfAbsent(leg.destination(), leg.arrival());
        return result;
    }

    private Map<Island, Long> nights(List<Service> legs, PlanRequest request) {
        var result = new EnumMap<Island, Long>(Island.class);
        var current = request.origin();
        var start = LocalDateTime.of(request.startDate(), java.time.LocalTime.MIN);
        for (var leg : legs) {
            result.merge(current, Math.max(0, ChronoUnit.DAYS.between(start.toLocalDate(), leg.departure().toLocalDate())), Long::sum);
            current = leg.destination();
            start = leg.arrival();
        }
        result.merge(current, Math.max(0, ChronoUnit.DAYS.between(start.toLocalDate(), request.endDate().plusDays(1))), Long::sum);
        return result;
    }

    private List<Island> order(List<Service> legs, List<Island> requested) {
        var result = new ArrayList<Island>();
        for (var leg : legs) if (requested.contains(leg.destination()) && !result.contains(leg.destination())) result.add(leg.destination());
        return result;
    }
}
