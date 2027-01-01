package es.horamenos.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import static es.horamenos.planning.PlanningModels.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app.persistence=file",
    "transport.catalog.csv=classpath:test-services.csv",
    "transport.catalog.source=Pruebas automatizadas",
    "transport.catalog.flights-csv="
})
@AutoConfigureMockMvc
class PlanningTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Planner planner;
    @Autowired TransportCatalog catalog;

    @Test
    void catalogAndThreeOrderedAlternatives() throws Exception {
        mvc.perform(get("/api/planning/catalog"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeZone").value("Atlantic/Canary"))
            .andExpect(jsonPath("$.validFrom").value("2026-12-10"))
            .andExpect(jsonPath("$.example").doesNotExist());
        mvc.perform(post("/api/planning/plan").contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(testTrip())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SOLUTION_FOUND"))
            .andExpect(jsonPath("$.alternatives.length()").value(3))
            .andExpect(jsonPath("$.alternatives[0].legs[0].mode").value("FERRY"))
            .andExpect(jsonPath("$.alternatives[0].legs[1].departure").value("2026-12-11T09:10:00"))
            .andExpect(jsonPath("$.alternatives[0].score").value(190));
    }

    @Test
    void healthEndpointReportsTheServiceAsAvailable() throws Exception {
        mvc.perform(get("/api/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void findsTheVisitOrderAndRespectsExactNights() {
        var start = catalog.metadata().validFrom();
        var request = new PlanRequest(start, start.plusDays(3), Island.TENERIFE, Island.FUERTEVENTURA,
            List.of(new Visit(Island.GRAN_CANARIA, 2), new Visit(Island.LA_GOMERA, 1)),
            Set.of(Mode.FERRY, Mode.FLIGHT), null);
        var result = planner.plan(request);

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives().getFirst().legs()).extracting(PlanningModels.Service::destination)
            .containsExactly(Island.LA_GOMERA, Island.GRAN_CANARIA, Island.FUERTEVENTURA);
        assertThat(result.alternatives().getFirst().legs()).extracting(leg -> leg.departure().toLocalDate())
            .containsExactly(start, start.plusDays(1), start.plusDays(3));
    }

    @Test
    void includesADifferentFinalIslandAndKeepsItsFinalStay() {
        var start = catalog.metadata().validFrom();
        var request = new PlanRequest(start, start.plusDays(6), Island.TENERIFE, Island.FUERTEVENTURA,
            List.of(new Visit(Island.GRAN_CANARIA, 1), new Visit(Island.FUERTEVENTURA, 2)),
            Set.of(Mode.FERRY, Mode.FLIGHT), null);

        var result = planner.plan(request);

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        var route = result.alternatives().getFirst();
        assertThat(route.legs().getFirst().origin()).isEqualTo(Island.TENERIFE);
        assertThat(route.legs().getLast().destination()).isEqualTo(Island.FUERTEVENTURA);
        assertThat(route.legs()).extracting(Service::destination)
            .contains(Island.GRAN_CANARIA, Island.FUERTEVENTURA);
    }

    @Test
    void spendsOriginNightsBeforeTheFirstDeparture() {
        var start = catalog.metadata().validFrom();
        var request = new PlanRequest(start, start.plusDays(3), Island.TENERIFE, Island.GRAN_CANARIA,
            List.of(new Visit(Island.TENERIFE, 1)), Set.of(Mode.FERRY, Mode.FLIGHT), Mode.FERRY);

        var result = planner.plan(request);

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives().getFirst().legs().getFirst().departure().toLocalDate())
            .isEqualTo(start.plusDays(1));
    }

    @Test
    void returnsNoSolutionWhenARequiredLegUsesADisallowedMode() {
        var example = testTrip();
        var request = new PlanRequest(example.startDate(), example.endDate(), example.origin(), example.destination(),
            example.visits(), Set.of(Mode.FERRY), Mode.FERRY);
        assertThat(planner.plan(request)).isEqualTo(new PlanResult(Status.NO_SOLUTION, List.of()));
    }

    @Test
    void rejectsImpossibleStayWithAFieldSpecificError() throws Exception {
        var example = testTrip();
        var invalid = new PlanRequest(example.startDate(), example.endDate(), example.origin(), example.destination(),
            List.of(new Visit(Island.GRAN_CANARIA, 2)), example.allowedModes(), null, example.passengerConstraints());
        mvc.perform(post("/api/planning/plan").contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(invalid)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_PLAN"))
            .andExpect(jsonPath("$.field").value("visits"));
    }

    @Test
    void rejectsARequestWithoutPassengers() throws Exception {
        var trip = testTrip();
        var withoutPassengers = new PlanRequest(trip.startDate(), trip.endDate(), trip.origin(), trip.destination(),
            trip.visits(), trip.allowedModes(), trip.preferredMode());
        mvc.perform(post("/api/planning/plan").contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(withoutPassengers)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("passengers"));
    }

    @Test
    void explainsWhichFieldIsWrongWhenTheStartIslandIsEmpty() throws Exception {
        mvc.perform(post("/api/planning/plan").contentType(APPLICATION_JSON)
                .content("{\"origin\":\"\",\"destination\":\"TENERIFE\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("origin"))
            .andExpect(jsonPath("$.message").value("Selecciona la isla de inicio."));
    }

    @Test
    void emptyCatalogDoesNotSupplyRoutes() throws Exception {
        var empty = new TransportCatalog(new DefaultResourceLoader(), "", "");
        assertThat(new Planner(empty).plan(testTrip()))
            .isEqualTo(new PlanResult(Status.CATALOG_UNAVAILABLE, List.of()));
    }

    @Test
    void validatesARoundTripWithEveryOtherIslandAsAStay() throws Exception {
        var start = catalog.metadata().validFrom();
        var visits = java.util.Arrays.stream(Island.values())
            .filter(island -> island != Island.TENERIFE)
            .map(island -> new Visit(island, 1)).toList();
        var request = new PlanRequest(start, start.plusDays(visits.size()), Island.TENERIFE, Island.TENERIFE,
            visits, Set.of(Mode.FERRY, Mode.FLIGHT), null,
            List.of(new PassengerConstraint("solo", Set.of(Mode.FERRY, Mode.FLIGHT))));

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> mvc.perform(post("/api/planning/plan")
                .contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("NO_SOLUTION")));
    }

    @Test
    void plansAFullIslandSetWithinTheSearchBudget() throws Exception {
        var productionCatalog = new TransportCatalog(new DefaultResourceLoader(),
            "classpath:flights-canarias.csv", "Catálogo de vuelos de referencia");
        var fullPlanner = new Planner(productionCatalog);
        var visits = java.util.Arrays.stream(Island.values())
            .filter(island -> island != Island.TENERIFE && island != Island.LA_GRACIOSA)
            .map(island -> new Visit(island, 1)).toList();
        var request = new PlanRequest(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 19),
            Island.TENERIFE, Island.TENERIFE, visits, Set.of(Mode.FLIGHT), Mode.FLIGHT);

        var result = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> fullPlanner.plan(request));

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives()).isNotEmpty();
        assertThat(result.alternatives().getFirst().legs()).hasSizeGreaterThan(5);
    }

    @Test
    void onePassengerWithSeveralFreeDaysDoesNotRepeatTheWholeSearch() throws Exception {
        var productionCatalog = new TransportCatalog(new DefaultResourceLoader(),
            "classpath:ferries-canarias.csv", "Ferries de referencia", "",
            "classpath:flights-canarias.csv", "Vuelos de referencia", "", "", "");
        var longWindowPlanner = new Planner(productionCatalog);
        var request = new PlanRequest(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 28),
            Island.TENERIFE, Island.TENERIFE,
            List.of(new Visit(Island.GRAN_CANARIA, 2), new Visit(Island.FUERTEVENTURA, 1)),
            Set.of(Mode.FERRY, Mode.FLIGHT), null,
            List.of(new PassengerConstraint("solo", Set.of(Mode.FERRY, Mode.FLIGHT))));

        var result = assertTimeoutPreemptively(Duration.ofSeconds(12), () -> longWindowPlanner.plan(request));

        assertThat(result.status()).isNotEqualTo(Status.TIME_LIMIT);
        assertThat(result.alternatives()).isNotEmpty();
    }

    @Test
    void keepsAGroupAlternativeWhenFerryAndFlightCannotArriveTheSameDay() throws Exception {
        var productionCatalog = new TransportCatalog(new DefaultResourceLoader(),
            "classpath:ferries-canarias.csv", "Ferries de referencia", "",
            "classpath:flights-canarias.csv", "Vuelos de referencia", "", "", "");
        var groupPlanner = new Planner(productionCatalog);
        var request = new PlanRequest(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 17),
            Island.GRAN_CANARIA, Island.LA_PALMA,
            List.of(new Visit(Island.GRAN_CANARIA, 4), new Visit(Island.LA_PALMA, 2),
                new Visit(Island.EL_HIERRO, 2), new Visit(Island.LANZAROTE, 3)),
            Set.of(Mode.FERRY, Mode.FLIGHT), null,
            List.of(new PassengerConstraint("ferry", Set.of(Mode.FERRY)),
                new PassengerConstraint("flight", Set.of(Mode.FLIGHT))));

        var result = assertTimeoutPreemptively(Duration.ofSeconds(15), () -> groupPlanner.plan(request));

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives()).isNotEmpty();
        assertThat(result.alternatives().getFirst().passengerRoutes()).hasSize(2);
    }

    @Test
    void coordinatesPassengerThatAllowsBothModesWithFerryCompanion() {
        var start = LocalDate.of(2026, 12, 10);
        var request = new PlanRequest(start, start.plusDays(1), Island.TENERIFE, Island.GRAN_CANARIA,
            List.of(), Set.of(Mode.FERRY, Mode.FLIGHT), null,
            List.of(new PassengerConstraint("ferry", Set.of(Mode.FERRY)),
                new PassengerConstraint("flexible", Set.of(Mode.FERRY, Mode.FLIGHT))));

        var result = planner.plan(request);

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives()).isNotEmpty();
        assertThat(result.alternatives().stream().flatMap(alternative -> alternative.passengerRoutes().stream())
            .anyMatch(route -> route.passengerId().equals("flexible")
                && route.legs().stream().anyMatch(service -> service.mode() == Mode.FLIGHT))).isTrue();
    }

    @Test
    void acceptsMixedPassengerModesWhenSchedulesRequireDifferentVisitOrders() throws Exception {
        var mixedCatalog = new TransportCatalog(new DefaultResourceLoader(),
            "classpath:mixed-passenger-services.csv", "Catálogo mixto de regresión");
        var mixedPlanner = new Planner(mixedCatalog);
        var request = new PlanRequest(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 5),
            Island.GRAN_CANARIA, Island.GRAN_CANARIA,
            List.of(new Visit(Island.LANZAROTE, 1), new Visit(Island.FUERTEVENTURA, 1)),
            Set.of(Mode.FERRY, Mode.FLIGHT), null,
            List.of(new PassengerConstraint("ferry", Set.of(Mode.FERRY)),
                new PassengerConstraint("flight", Set.of(Mode.FLIGHT))));

        var result = mixedPlanner.plan(request);

        assertThat(result.status()).isEqualTo(Status.SOLUTION_FOUND);
        assertThat(result.alternatives()).hasSize(1);
        assertThat(result.alternatives().getFirst().passengerRoutes())
            .extracting(PassengerRoute::passengerId)
            .containsExactly("ferry", "flight");
    }

    private PlanRequest testTrip() {
        var start = LocalDate.of(2026, 12, 10);
        return new PlanRequest(start, start.plusDays(1), Island.TENERIFE, Island.LA_GOMERA,
            List.of(new Visit(Island.GRAN_CANARIA, 1)), Set.of(Mode.FERRY, Mode.FLIGHT), Mode.FERRY,
            List.of(new PassengerConstraint("solo", Set.of(Mode.FERRY, Mode.FLIGHT))));
    }
}
