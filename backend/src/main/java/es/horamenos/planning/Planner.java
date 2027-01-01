package es.horamenos.planning;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.LinkedHashMap;

import static es.horamenos.planning.PlanningModels.*;

@Service
public class Planner {
    private static final ZoneId CANARY_ZONE = ZoneId.of("Atlantic/Canary");
    private static final int LIMIT = 3;
    private static final int PREFERENCE_PENALTY = 60;
    // Límite interno, muy por debajo de los 60 s que espera la web: siempre
    // se responde con lo mejor encontrado o con un TIME_LIMIT controlado.
    private static final long GROUP_TIME_BUDGET = Duration.ofSeconds(12).toNanos();
    /** Tiempo adicional para mejorar un viaje que ya tiene solución. */
    private static final long REFINEMENT_BUDGET = Duration.ofSeconds(4).toNanos();
    private final TransferRules transfers;
    private final boolean rejectPastDates;
    private final TransportCatalog catalog;

    @org.springframework.beans.factory.annotation.Autowired
    public Planner(TransportCatalog catalog,
                   @Value("${transport.transfer.mode-change-minutes:120}") int modeChangeBufferMinutes,
                   @Value("${transport.transfer.same-mode-minutes:20}") int sameModeTransferMinutes,
                   @Value("${transport.planner.reject-past-dates:false}") boolean rejectPastDates) {
        this.catalog = catalog;
        this.transfers = new TransferRules(Math.max(0, modeChangeBufferMinutes), Math.max(0, sameModeTransferMinutes));
        this.rejectPastDates = rejectPastDates;
    }

    public Planner(TransportCatalog catalog) {
        this(catalog, 120, 20, false);
    }

    public PlanResult plan(PlanRequest request) {
        validate(request);
        if (catalog.services().isEmpty()) {
            return new PlanResult(Status.CATALOG_UNAVAILABLE, List.of());
        }
        if (request.passengerConstraints() != null && !request.passengerConstraints().isEmpty()) {
            return planForPassengers(request);
        }
        // Un viaje guardado sin pasajeros se calcula como el de una sola persona.
        var solo = planForPassengers(new PlanRequest(request.startDate(), request.endDate(), request.origin(),
            request.destination(), request.visits(), request.allowedModes(), request.preferredMode(),
            List.of(new PassengerConstraint("viajero", request.allowedModes()))));
        return new PlanResult(solo.status(), solo.alternatives().stream().map(alternative -> new Alternative(
            alternative.legs(), alternative.transportMinutes(), alternative.score(), alternative.nonPreferredLegs())).toList());
    }

    private PlanResult planForPassengers(PlanRequest request) {
        var passengers = request.passengerConstraints();
        var travellerOf = new ArrayList<GroupSearch.Traveller>();
        for (var passenger : passengers) travellerOf.add(traveller(passenger, request));
        // Los pasajeros con las mismas restricciones comparten la búsqueda.
        var groups = new LinkedHashMap<GroupSearch.Traveller, Integer>();
        travellerOf.forEach(traveller -> groups.merge(traveller, 1, Integer::sum));
        var kinds = List.copyOf(groups.keySet());
        var travellers = kinds.stream().map(kind -> new GroupSearch.Traveller(
            kind.modes(), kind.preferredMode(), kind.maxConnections(), groups.get(kind))).toList();

        if (request.origin() == request.destination()
            && request.visits().stream().allMatch(visit -> visit.island() == request.origin())) {
            return stayWithoutTransport(request);
        }

        // Las noches indicadas son un mínimo. Sin tolerancia explícita se pueden
        // ampliar con los días libres; si alguien la fija, manda la más estricta.
        int extraNights = passengers.stream().map(PassengerConstraint::stayToleranceNights)
            .filter(Objects::nonNull).min(Integer::compareTo).orElse(availableSlackNights(request));
        Integer margin = passengers.stream().map(PassengerConstraint::maxArrivalDifferenceMinutes)
            .filter(Objects::nonNull).min(Integer::compareTo).orElse(null);
        var services = catalog.services().stream()
            .filter(service -> !service.departure().isBefore(earliestDeparture(request.startDate()))).toList();
        long deadline = System.nanoTime() + GROUP_TIME_BUDGET;

        var found = new LinkedHashMap<String, Alternative>();
        boolean completed = true;
        try {
            // Primero se busca que todos salgan el mismo día. Después se prueba si
            // compensa un día de diferencia y, solo si aún no hay ningún viaje
            // posible, se separa más al grupo.
            for (int dayGap : travellers.size() == 1 ? new int[]{0} : new int[]{0, 1, 3}) {
                if (dayGap > 1 && !found.isEmpty()) break;
                long limit = found.isEmpty() ? deadline : Math.min(deadline, System.nanoTime() + REFINEMENT_BUDGET);
                for (var variant : modeVariants(travellers)) {
                    var search = new GroupSearch(services, request, variant, transfers, extraNights, margin,
                        dayGap, limit);
                    for (var routes : search.search()) {
                        var passengerRoutes = new ArrayList<PassengerRoute>();
                        for (int i = 0; i < passengers.size(); i++) {
                            passengerRoutes.add(new PassengerRoute(passengers.get(i).id(),
                                routes.get(kinds.indexOf(travellerOf.get(i)))));
                        }
                        var alternative = coordinatedAlternative(passengerRoutes, travellerOf, request);
                        if (isValidForGroup(alternative, request)) {
                            found.putIfAbsent(itineraryKey(alternative), alternative);
                        }
                    }
                }
            }
        } catch (GroupSearch.TimeLimitReached limit) {
            completed = false;
        }
        if (found.isEmpty()) {
            return new PlanResult(completed ? Status.NO_SOLUTION : Status.TIME_LIMIT, List.of());
        }
        var ranked = found.values().stream().sorted(groupOrder(request.startDate())).toList();
        return new PlanResult(Status.SOLUTION_FOUND, withDifferentModes(ranked, request.startDate()));
    }

    private static GroupSearch.Traveller traveller(PassengerConstraint passenger, PlanRequest request) {
        if (passenger.allowedModes().isEmpty()) {
            throw new InvalidPlan("passengers", "Cada pasajero debe tener al menos un medio permitido.");
        }
        var modes = passenger.vehicleRequired()
            ? passenger.allowedModes().stream().filter(mode -> mode == Mode.FERRY).collect(java.util.stream.Collectors.toSet())
            : passenger.allowedModes();
        if (modes.isEmpty()) throw new InvalidPlan("passengers", "Un pasajero que transporta un vehículo necesita un ferry permitido.");
        var preferred = passenger.preferredMode() != null ? passenger.preferredMode() : request.preferredMode();
        // Con un único medio no hay nada que preferir ni que penalizar.
        if (modes.size() == 1 || preferred != null && !modes.contains(preferred)) preferred = null;
        return new GroupSearch.Traveller(modes, preferred, passenger.maxConnections(), 1);
    }

    /**
     * La búsqueda con todos los medios y, además, las que fijan un único medio
     * a quien admite varios. Así siempre se pueden comparar ferri y avión y
     * permitir más medios nunca empeora el resultado.
     */
    private static List<List<GroupSearch.Traveller>> modeVariants(List<GroupSearch.Traveller> travellers) {
        List<List<GroupSearch.Traveller>> variants = List.of(List.of());
        for (var traveller : travellers) {
            var options = new ArrayList<GroupSearch.Traveller>();
            options.add(traveller);
            if (traveller.modes().size() > 1) {
                traveller.modes().stream().sorted().forEach(mode -> options.add(new GroupSearch.Traveller(
                    java.util.Set.of(mode), traveller.preferredMode(), traveller.maxConnections(), traveller.count())));
            }
            var extended = new ArrayList<List<GroupSearch.Traveller>>();
            for (var variant : variants) for (var option : options) {
                var copy = new ArrayList<>(variant);
                copy.add(option);
                extended.add(List.copyOf(copy));
            }
            variants = extended;
        }
        return variants.size() > 9 ? variants.subList(0, 9) : variants;
    }

    private PlanResult stayWithoutTransport(PlanRequest request) {
        var routes = request.passengerConstraints().stream()
            .map(passenger -> new PassengerRoute(passenger.id(), List.<PlanningModels.Service>of())).toList();
        return new PlanResult(Status.SOLUTION_FOUND, List.of(new Alternative(List.of(), 0, 0, 0, routes, 0, 0,
            "Estimación orientativa para el grupo completo.")));
    }

    private boolean isValidForGroup(Alternative alternative, PlanRequest request) {
        var routes = alternative.passengerRoutes();
        return minimumIslandStayDurations(routes, request)
            && sameIslandStayDurations(routes, request)
            && sameIslandStayOverlap(routes, request)
            && sameRequestedVisitOrder(routes, request)
            && withinArrivalMargin(alternative, request.passengerConstraints());
    }

    private static Comparator<Alternative> groupOrder(LocalDate start) {
        return Comparator.comparingLong(Alternative::score)
            .thenComparingLong(alternative -> alternative.passengerRoutes().stream()
                .mapToLong(route -> GroupSearch.tieBreak(route.legs(), start)).sum())
            .thenComparingLong(Alternative::arrivalSpreadMinutes)
            .thenComparingLong(Alternative::transportMinutes);
    }

    private static String itineraryKey(Alternative alternative) {
        return alternative.passengerRoutes().stream()
            .map(route -> route.legs().stream()
                .map(service -> service.origin() + "-" + service.destination() + ":" + service.mode()
                    + ":" + service.departure() + ":" + service.arrival())
                .toList())
            .toList().toString();
    }

    /** Las mejores alternativas, dando paso a combinaciones de medios distintas. */
    private static List<Alternative> withDifferentModes(List<Alternative> ranked, LocalDate start) {
        var selected = new ArrayList<Alternative>();
        var signatures = new java.util.HashSet<String>();
        for (var alternative : ranked) {
            var signature = alternative.passengerRoutes().stream()
                .map(route -> route.legs().stream().map(service -> service.mode().name()).distinct().sorted().toList().toString())
                .toList().toString();
            if (selected.size() < LIMIT && signatures.add(signature)) selected.add(alternative);
        }
        for (var alternative : ranked) {
            if (selected.size() >= LIMIT) break;
            if (!selected.contains(alternative)) selected.add(alternative);
        }
        selected.sort(groupOrder(start));
        return List.copyOf(selected);
    }

    private int availableSlackNights(PlanRequest request) {
        long minimum = request.visits().stream().mapToLong(Visit::nights).sum();
        long interval = ChronoUnit.DAYS.between(request.startDate(), request.endDate());
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, interval - minimum));
    }

    private boolean withinArrivalMargin(Alternative alternative, List<PassengerConstraint> passengers) {
        Integer margin = passengers.stream().map(PassengerConstraint::maxArrivalDifferenceMinutes)
            .filter(Objects::nonNull).min(Integer::compareTo).orElse(null);
        return margin == null || alternative.arrivalSpreadMinutes() <= margin;
    }

    /** Puntúa un viaje de grupo: transporte medio más las esperas entre llegadas. */
    private Alternative coordinatedAlternative(List<PassengerRoute> routes, List<GroupSearch.Traveller> travellers,
                                               PlanRequest request) {
        var timelines = routes.stream().map(route -> stageArrivals(route.legs(), request)).toList();
        long coordination = islandCoordinationPenalty(routes, request) + stayDurationDifferencePenalty(routes, request);
        long maxStageSpread = spread(routes.stream().filter(route -> !route.legs().isEmpty())
            .map(route -> route.legs().getLast().arrival()).toList());
        for (var stage : timelines.getFirst().keySet()) {
            var arrivals = timelines.stream().map(timeline -> timeline.get(stage)).filter(Objects::nonNull).toList();
            if (arrivals.size() < timelines.size()) {
                coordination += 24 * 60L;
                continue;
            }
            long stageSpread = spread(arrivals);
            coordination += stageSpread;
            maxStageSpread = Math.max(maxStageSpread, stageSpread);
        }
        long totalTransport = routes.stream().flatMap(route -> route.legs().stream())
            .mapToLong(service -> Duration.between(service.departure(), service.arrival()).toMinutes()).sum();
        long transport = totalTransport / routes.size();
        long nonPreferred = 0;
        for (int i = 0; i < routes.size(); i++) {
            var preferred = travellers.get(i).preferredMode();
            if (preferred != null) nonPreferred += routes.get(i).legs().stream().filter(leg -> leg.mode() != preferred).count();
        }
        return new Alternative(routes.getFirst().legs(), transport,
            transport + coordination + nonPreferred * PREFERENCE_PENALTY / routes.size(), nonPreferred,
            List.copyOf(routes), maxStageSpread, estimateEmissions(routes),
            "Estimación orientativa para el grupo completo.");
    }

    private static long spread(List<LocalDateTime> times) {
        if (times.isEmpty()) return 0;
        return Duration.between(java.util.Collections.min(times), java.util.Collections.max(times)).toMinutes();
    }

    private long islandCoordinationPenalty(List<PassengerRoute> routes, PlanRequest request) {
        if (routes.size() < 2) return 0;
        var stays = routes.stream().map(route -> islandStays(route.legs(), request)).toList();
        var islands = EnumSet.of(request.origin(), request.destination());
        request.visits().stream().map(Visit::island).forEach(islands::add);
        long penalty = 0;
        for (var island : islands) {
            var first = stays.getFirst().getOrDefault(island, List.of());
            for (int passenger = 1; passenger < stays.size(); passenger++) {
                var other = stays.get(passenger).getOrDefault(island, List.of());
                boolean shared = first.stream().anyMatch(left -> other.stream().anyMatch(right -> overlaps(left, right)));
                if (!shared) {
                    penalty += 12 * 60L;
                }
            }
        }
        return penalty;
    }

    private long stayDurationDifferencePenalty(List<PassengerRoute> routes, PlanRequest request) {
        if (routes.size() < 2) return 0;
        var islands = request.visits().stream().map(Visit::island).distinct().toList();
        var counts = routes.stream().map(route -> islandNightCounts(route.legs(), request)).toList();
        long penalty = 0;
        for (var island : islands) {
            var values = counts.stream().map(map -> map.getOrDefault(island, 0L)).toList();
            var min = values.stream().mapToLong(Long::longValue).min().orElse(0);
            var max = values.stream().mapToLong(Long::longValue).max().orElse(0);
            penalty += (max - min) * 10_000L;
        }
        return penalty;
    }

    private boolean sameIslandStayDurations(List<PassengerRoute> routes, PlanRequest request) {
        if (routes == null || routes.size() < 2) return true;
        var requested = request.visits().stream().map(Visit::island).distinct().toList();
        if (request.destination() != request.origin() && !requested.contains(request.destination())) {
            requested = new ArrayList<>(requested);
            requested.add(request.destination());
        }
        if (requested.isEmpty()) return true;
        var reference = islandNightCounts(routes.getFirst().legs(), request);
        for (var island : requested) {
            // At the final island there is no following connection that can
            // define the departure day. One passenger may therefore arrive
            // earlier and wait there; the shared-stay check below still
            // requires both passengers to be together before the trip ends.
            if ((island == request.destination() || island == request.origin())
                && request.destination() != request.origin()) continue;
            if (!reference.containsKey(island)) return false;
        }
        for (int i = 1; i < routes.size(); i++) {
            var current = islandNightCounts(routes.get(i).legs(), request);
            for (var island : requested) {
                if ((island == request.destination() || island == request.origin())
                    && request.destination() != request.origin()) continue;
                // Todos los pasajeros comparten la misma estancia. La
                // tolerancia solo amplía el mínimo solicitado, no permite
                // que cada pasajero permanezca un número distinto de noches.
                if (!current.containsKey(island) || !reference.get(island).equals(current.get(island))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The configured nights are lower bounds; connection waits may extend them. */
    private boolean minimumIslandStayDurations(List<PassengerRoute> routes, PlanRequest request) {
        if (routes == null || routes.isEmpty()) return true;
        for (var route : routes) {
            var counts = islandNightCounts(route.legs(), request);
            for (var visit : request.visits()) {
                if (counts.getOrDefault(visit.island(), 0L) < visit.nights()) return false;
            }
        }
        return true;
    }

    /** The group must share every requested island for at least one instant. */
    private boolean sameIslandStayOverlap(List<PassengerRoute> routes, PlanRequest request) {
        if (routes == null || routes.size() < 2) return true;
        var islands = request.visits().stream().map(Visit::island)
            .collect(java.util.stream.Collectors.toCollection(() -> EnumSet.noneOf(Island.class)));
        islands.add(request.origin());
        islands.add(request.destination());
        var stays = routes.stream().map(route -> islandStays(route.legs(), request)).toList();
        for (var island : islands) {
            for (int i = 1; i < stays.size(); i++) {
                var otherStays = stays.get(i);
                boolean overlap = stays.getFirst().getOrDefault(island, List.of()).stream()
                    .anyMatch(left -> otherStays.getOrDefault(island, List.of()).stream()
                        .anyMatch(right -> overlaps(left, right)));
                if (!overlap) return false;
            }
        }
        return true;
    }

    /** Todo el grupo se aloja en las mismas islas y en el mismo orden. */
    private boolean sameRequestedVisitOrder(List<PassengerRoute> routes, PlanRequest request) {
        return routes.stream().map(route -> List.copyOf(stageArrivals(route.legs(), request).keySet()))
            .distinct().count() <= 1;
    }

    private Map<Island, Long> islandNightCounts(List<PlanningModels.Service> legs, PlanRequest request) {
        var counts = new LinkedHashMap<Island, Long>();
        for (var entry : islandStays(legs, request).entrySet()) {
            long nights = entry.getValue().stream()
                .mapToLong(stay -> Math.max(0, ChronoUnit.DAYS.between(
                    stay.start().toLocalDate(), stay.end().toLocalDate())))
                .sum();
            counts.put(entry.getKey(), nights);
        }
        return counts;
    }

    private Map<Island, List<Stay>> islandStays(List<PlanningModels.Service> legs, PlanRequest request) {
        var result = new LinkedHashMap<Island, List<Stay>>();
        var currentIsland = request.origin();
        var currentStart = LocalDateTime.of(request.startDate(), LocalTime.MIN);
        for (var leg : legs) {
            result.computeIfAbsent(currentIsland, ignored -> new ArrayList<>())
                .add(new Stay(currentStart, leg.departure()));
            currentIsland = leg.destination();
            currentStart = leg.arrival();
        }
        result.computeIfAbsent(currentIsland, ignored -> new ArrayList<>())
            .add(new Stay(currentStart, LocalDateTime.of(request.endDate().plusDays(1), LocalTime.MIN)));
        return result;
    }

    private boolean overlaps(Stay left, Stay right) {
        return !left.end().isBefore(right.start()) && !right.end().isBefore(left.start());
    }

    private record Stay(LocalDateTime start, LocalDateTime end) {}

    /**
     * Llegada a cada isla del viaje. Solo cuenta cuando el pasajero se queda a
     * dormir o termina allí: hacer escala en una isla no es visitarla.
     */
    private Map<Island, LocalDateTime> stageArrivals(List<PlanningModels.Service> legs, PlanRequest request) {
        var visited = request.visits().stream().map(Visit::island)
            .collect(java.util.stream.Collectors.toSet());
        var result = new LinkedHashMap<Island, LocalDateTime>();
        for (int i = 0; i + 1 < legs.size(); i++) {
            var leg = legs.get(i);
            boolean stays = legs.get(i + 1).departure().toLocalDate().isAfter(leg.arrival().toLocalDate());
            if (stays && visited.contains(leg.destination()) && leg.destination() != request.destination()) {
                result.putIfAbsent(leg.destination(), leg.arrival());
            }
        }
        if (!legs.isEmpty()) result.put(legs.getLast().destination(), legs.getLast().arrival());
        return result;
    }

    private void validate(PlanRequest request) {
        if (request.startDate() == null || request.endDate() == null
            || request.endDate().isBefore(request.startDate())) {
            throw new InvalidPlan("endDate", "Introduce un intervalo de fechas válido.");
        }
        if (request.origin() == null || request.destination() == null) {
            throw new InvalidPlan("origin", "Selecciona las islas de salida y llegada.");
        }
        LocalDate today = LocalDate.now(CANARY_ZONE);
        boolean historicalTestCatalog = catalog.metadata() != null && catalog.metadata().validUntil() != null
            && catalog.metadata().validUntil().isBefore(today);
        if (rejectPastDates && !historicalTestCatalog && request.startDate().isBefore(today)) {
            throw new InvalidPlan("startDate", "La fecha de inicio no puede estar en el pasado.");
        }
        if (request.visits() == null) {
            throw new InvalidPlan("visits", "Indica las islas de estancia que quieras visitar.");
        }
        var islands = EnumSet.noneOf(Island.class);
        long totalNights = 0;
        for (Visit visit : request.visits()) {
            if (visit == null || visit.island() == null || !islands.add(visit.island())) {
                throw new InvalidPlan("visits", "Las islas de estancia deben ser distintas entre sí.");
            }
            if (visit.nights() < 1) {
                throw new InvalidPlan("visits", "Cada estancia debe tener al menos una noche.");
            }
            totalNights += visit.nights();
        }
        if (request.origin() == request.destination() && request.visits().isEmpty()) {
            throw new InvalidPlan("visits", "Añade una estancia para planificar un viaje de ida y vuelta.");
        }
        if (ChronoUnit.DAYS.between(request.startDate(), request.endDate()) < totalNights) {
            throw new InvalidPlan("visits", "Las noches solicitadas superan el intervalo del viaje.");
        }
        if (request.allowedModes() == null || request.allowedModes().isEmpty()
            || request.allowedModes().stream().anyMatch(Objects::isNull)) {
            throw new InvalidPlan("allowedModes", "Selecciona al menos un medio de transporte.");
        }
        if (request.preferredMode() != null && !request.allowedModes().contains(request.preferredMode())) {
            throw new InvalidPlan("preferredMode", "El medio preferido debe estar permitido.");
        }
        if (request.passengerConstraints() != null) {
            for (var passenger : request.passengerConstraints()) {
                if (passenger == null) throw new InvalidPlan("passengers", "Los datos de los pasajeros no son válidos.");
                if (passenger.email() != null && !passenger.email().isBlank()
                    && !passenger.email().matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
                    throw new InvalidPlan("passengers", "Introduce un email válido para cada pasajero.");
                }
                if ((passenger.maxConnections() != null && passenger.maxConnections() < 0)
                    || (passenger.maxArrivalDifferenceMinutes() != null && passenger.maxArrivalDifferenceMinutes() < 0)
                    || (passenger.stayToleranceNights() != null && passenger.stayToleranceNights() < 0)) {
                    throw new InvalidPlan("passengers", "Las restricciones numéricas no pueden ser negativas.");
                }
            }
        }
    }

    private LocalDateTime earliestDeparture(LocalDate requestedDate) {
        if (!rejectPastDates) return requestedDate.atStartOfDay();
        LocalDate today = LocalDate.now(CANARY_ZONE);
        if (!requestedDate.equals(today)) return requestedDate.atStartOfDay();
        return ZonedDateTime.now(CANARY_ZONE).toLocalDateTime().minusMinutes(5);
    }

    private double estimateEmissions(List<PassengerRoute> routes) {
        double total = routes.stream().flatMap(route -> route.legs().stream()).mapToDouble(leg -> {
            double factor = leg.mode() == Mode.FLIGHT ? 18.0 : 8.0;
            return Duration.between(leg.departure(), leg.arrival()).toMinutes() / 60.0 * factor;
        }).sum();
        return Math.round(total * 100.0) / 100.0;
    }

    static final class InvalidPlan extends RuntimeException {
        private final String field;

        InvalidPlan(String field, String message) {
            super(message);
            this.field = field;
        }

        String field() {
            return field;
        }
    }
}
