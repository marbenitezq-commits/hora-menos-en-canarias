package es.horamenos.planning;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

public final class PlanningModels {
    private PlanningModels() {}

    public enum Mode { FERRY, FLIGHT }

    public enum Island {
        TENERIFE("Tenerife"),
        GRAN_CANARIA("Gran Canaria"),
        LA_GOMERA("La Gomera"),
        LA_PALMA("La Palma"),
        EL_HIERRO("El Hierro"),
        FUERTEVENTURA("Fuerteventura"),
        LANZAROTE("Lanzarote"),
        LA_GRACIOSA("La Graciosa");

        private final String label;

        Island(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record IslandOption(Island id, String name) {}

    public record Visit(Island island, int nights) {}

    public record PlanRequest(LocalDate startDate, LocalDate endDate, Island origin,
                              Island destination, List<Visit> visits, Set<Mode> allowedModes,
                              Mode preferredMode, List<PassengerConstraint> passengerConstraints) {
        public PlanRequest(LocalDate startDate, LocalDate endDate, Island origin,
                           Island destination, List<Visit> visits, Set<Mode> allowedModes,
                           Mode preferredMode) {
            this(startDate, endDate, origin, destination, visits, allowedModes, preferredMode, List.of());
        }
    }

    public record PassengerConstraint(String id, String alias, String email, Set<Mode> allowedModes,
                                      boolean vehicleRequired, Integer maxConnections,
                                      Integer maxArrivalDifferenceMinutes, Mode preferredMode,
                                      Integer stayToleranceNights) {
        public PassengerConstraint(String id, Set<Mode> allowedModes) {
            this(id, id, "", allowedModes, false, null, null, null, null);
        }
        public PassengerConstraint {
            alias = alias == null ? "" : alias;
            email = email == null ? "" : email;
            allowedModes = allowedModes == null ? Set.of() : Set.copyOf(allowedModes);
        }
    }

    public record Service(String id, Island origin, Island destination, String departureTerminal,
                          String arrivalTerminal, Mode mode, LocalDateTime departure,
                          LocalDateTime arrival, String operator, String source) {
        public Service(String id, Island origin, Island destination, String departureTerminal,
                       String arrivalTerminal, Mode mode, LocalDateTime departure,
                       LocalDateTime arrival, String operator) {
            this(id, origin, destination, departureTerminal, arrivalTerminal, mode, departure, arrival, operator, null);
        }
    }

    public record Catalog(List<IslandOption> islands, LocalDate validFrom, LocalDate validUntil,
                          String timeZone, String source, LocalDate obtainedAt) {
        public Catalog(List<IslandOption> islands, LocalDate validFrom, LocalDate validUntil,
                       String timeZone, String source) {
            this(islands, validFrom, validUntil, timeZone, source, LocalDate.now());
        }
    }

    public record PassengerRoute(String passengerId, List<Service> legs) {}

    public record Alternative(List<Service> legs, long transportMinutes, long score,
                              long nonPreferredLegs, List<PassengerRoute> passengerRoutes,
                              long arrivalSpreadMinutes, double estimatedEmissionsKg,
                              String emissionsBasis) {
        public Alternative(List<Service> legs, long transportMinutes, long score,
                           long nonPreferredLegs) {
            this(legs, transportMinutes, score, nonPreferredLegs, List.of(), 0, estimateEmissions(legs),
                "Estimación orientativa por duración y medio; no sustituye datos oficiales del operador.");
        }
        public Alternative(List<Service> legs, long transportMinutes, long score,
                           long nonPreferredLegs, List<PassengerRoute> passengerRoutes,
                           long arrivalSpreadMinutes) {
            this(legs, transportMinutes, score, nonPreferredLegs, passengerRoutes, arrivalSpreadMinutes,
                estimateEmissions(legs), "Estimación orientativa por duración y medio; no sustituye datos oficiales del operador.");
        }
        private static double estimateEmissions(List<Service> legs) {
            if (legs == null) return 0;
            return Math.round(legs.stream().mapToDouble(leg -> {
                double factor = leg.mode() == Mode.FLIGHT ? 18.0 : 8.0;
                return java.time.Duration.between(leg.departure(), leg.arrival()).toMinutes() / 60.0 * factor;
            }).sum() * 100.0) / 100.0;
        }
    }

    public enum Status { SOLUTION_FOUND, NO_SOLUTION, TIME_LIMIT, CATALOG_UNAVAILABLE }

    public record PlanResult(Status status, List<Alternative> alternatives) {}
}
