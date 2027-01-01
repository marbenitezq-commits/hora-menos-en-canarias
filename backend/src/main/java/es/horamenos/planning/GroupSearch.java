package es.horamenos.planning;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static es.horamenos.planning.PlanningModels.*;

/**
 * Búsqueda conjunta del itinerario de un grupo por programación dinámica.
 *
 * <p>El viaje se divide en etapas (de una isla de estancia a la siguiente).
 * Como cada estancia dura al menos una noche, lo que ocurra después solo
 * depende de las islas ya visitadas, de la isla actual y del día en que ha
 * llegado cada pasajero. Para cada una de esas situaciones basta con guardar
 * las mejores formas de alcanzarla, en lugar de enumerar viajes completos.
 *
 * <p>Los pasajeros con las mismas restricciones forman una sola clase: que
 * viajen juntos nunca es peor, porque comparten la ruta más corta y no se
 * esperan entre ellos.
 */
final class GroupSearch {
    /** Pasajeros intercambiables entre sí. */
    record Traveller(Set<Mode> modes, Mode preferredMode, Integer maxConnections, int count) {}

    static final class TimeLimitReached extends RuntimeException {
        TimeLimitReached() { super(null, null, false, false); }
    }

    private static final int LABELS_PER_STATE = 12;
    private static final int CHOICES_PER_ARRIVAL = 6;
    private static final int PARTIAL_CHOICES = 400;
    /** Con tres o más clases, opciones que se amplían por cada combinación parcial. */
    private static final int OPTIONS_PER_PARTIAL = 8;
    private static final int WIDE_PARTIALS = 100;
    private static final int MAX_LEGS_PER_STAGE = 8;
    private static final int PREFERENCE_PENALTY = 60;
    /** Separa el coste principal (puntuación) del desempate (duración total). */
    private static final long PRIMARY = 1L << 28;
    private static final int DAY = 24 * 60;
    /** Llegar a una estancia más tarde o dejarla más temprano la acorta demasiado. */
    private static final int LATE_ARRIVAL = 17 * 60;
    private static final int EARLY_DEPARTURE = 10 * 60;
    /** Con todo lo demás igual, se propone el viaje que empieza antes. */
    private static final int DAY_DELAY = 200;

    private final PlanRequest request;
    private final List<Traveller> travellers;
    private final TransferRules transfers;
    private final int maxExtraNights;
    private final Integer arrivalMargin;
    private final int maxDayGap;
    private final long deadline;
    private final int people;
    private final int lastDay;
    private final LocalDateTime epoch;
    private final Island[] visitIslands;
    private final int[] visitNights;
    private final Map<Mode, Map<Island, List<List<Leg>>>> departures = new EnumMap<>(Mode.class);
    private final Map<List<Object>, List<Path>> pathCache = new HashMap<>();
    private final Map<List<Object>, List<Stage>> stageCache = new HashMap<>();

    private record Leg(Service service, int departure, int arrival) {}
    private record Path(List<Service> legs, int departure, int arrival, long cost) {}
    private record Stage(int[] arrivals, List<Path> paths, long cost) {}
    /** latestArrival solo se rellena cuando el grupo no llega el mismo día. */
    private record State(int visited, Island island, List<Integer> days, List<Integer> connections, int latestArrival) {}
    private record Label(long cost, Label previous, Stage stage) {}

    GroupSearch(List<Service> services, PlanRequest request, List<Traveller> travellers, TransferRules transfers,
                int maxExtraNights, Integer arrivalMargin, int maxDayGap, long deadline) {
        this.request = request;
        this.travellers = travellers;
        this.transfers = transfers;
        this.maxExtraNights = maxExtraNights;
        this.arrivalMargin = arrivalMargin;
        this.maxDayGap = maxDayGap;
        this.deadline = deadline;
        this.people = travellers.stream().mapToInt(Traveller::count).sum();
        this.lastDay = (int) ChronoUnit.DAYS.between(request.startDate(), request.endDate());
        this.epoch = request.startDate().atStartOfDay();
        this.visitIslands = request.visits().stream().map(Visit::island).toArray(Island[]::new);
        this.visitNights = request.visits().stream().mapToInt(Visit::nights).toArray();
        for (var service : services) {
            int departure = minutes(service.departure());
            int arrival = minutes(service.arrival());
            int day = Math.floorDiv(departure, DAY);
            if (day < 0 || day > lastDay || Math.floorDiv(arrival, DAY) > lastDay) continue;
            var byDay = departures.computeIfAbsent(service.mode(), ignored -> new EnumMap<>(Island.class))
                .computeIfAbsent(service.origin(), ignored -> {
                    var days = new ArrayList<List<Leg>>();
                    for (int i = 0; i <= lastDay; i++) days.add(new ArrayList<>());
                    return days;
                });
            byDay.get(day).add(new Leg(service, departure, arrival));
        }
    }

    /** Devuelve, de mejor a peor, los trayectos de cada clase de pasajero. */
    List<List<List<Service>>> search() {
        int everything = (1 << visitIslands.length) - 1;
        int destinationVisit = indexOf(request.destination());
        var finished = new ArrayList<Label>();
        var layer = new LinkedHashMap<State, List<Label>>();
        startStates(layer);
        for (int depth = 0; depth <= visitIslands.length + 1 && !layer.isEmpty(); depth++) {
            var next = new LinkedHashMap<State, List<Label>>();
            for (var entry : layer.entrySet()) {
                checkTime();
                var state = entry.getKey();
                var labels = entry.getValue();
                boolean lastPending = Integer.bitCount(everything & ~state.visited()) == 1;
                if (state.visited() == everything) {
                    advance(state, labels, request.destination(), -1, next, finished);
                    continue;
                }
                for (int visit = 0; visit < visitIslands.length; visit++) {
                    if ((state.visited() & (1 << visit)) != 0) continue;
                    // La isla final se deja siempre para el final del viaje.
                    if (visit == destinationVisit && !lastPending) continue;
                    if (visitIslands[visit] != state.island()) {
                        advance(state, labels, visitIslands[visit], visit, next, finished);
                    }
                }
            }
            layer = next;
        }
        finished.sort(Comparator.comparingLong(Label::cost));
        return finished.stream().limit(LABELS_PER_STATE * 3L).map(this::routes).toList();
    }

    /** Las fechas de salida posibles, tras las noches pedidas en la isla de origen si las hay. */
    private void startStates(Map<State, List<Label>> states) {
        int originVisit = indexOf(request.origin());
        for (int day = 0; day <= lastDay; day++) {
            var none = Arrays.asList(new Integer[travellers.size()]);
            java.util.Collections.fill(none, 0);
            for (var days : dayVectors(day)) {
                var start = List.of(new Label(0, null, null));
                states.put(new State(0, request.origin(), days, none, 0), start);
                if (originVisit >= 0 && days.stream().allMatch(value -> value >= visitNights[originVisit])
                    && days.stream().allMatch(value -> value <= (long) visitNights[originVisit] + maxExtraNights)) {
                    states.put(new State(1 << originVisit, request.origin(), days, none, 0), start);
                }
            }
        }
    }

    private List<List<Integer>> dayVectors(int first) {
        List<List<Integer>> vectors = List.of(List.of());
        for (int i = 0; i < travellers.size(); i++) {
            var extended = new ArrayList<List<Integer>>();
            for (var vector : vectors) for (int day = first; day <= Math.min(lastDay, first + maxDayGap); day++) {
                var copy = new ArrayList<>(vector);
                copy.add(day);
                extended.add(List.copyOf(copy));
            }
            vectors = extended;
        }
        return vectors.stream().filter(vector -> vector.contains(first)).toList();
    }

    /** Lleva al grupo hasta la siguiente isla; visit es -1 en el trayecto de vuelta. */
    private void advance(State state, List<Label> labels, Island target, int visit,
                         Map<State, List<Label>> next, List<Label> finished) {
        if (state.island() == target) return;
        int visited = visit < 0 ? state.visited() : state.visited() | (1 << visit);
        boolean ends = visit < 0 || target == request.destination() && visited == (1 << visitIslands.length) - 1;
        // En el primer trayecto y en el último cuenta también la duración total.
        boolean first = labels.getFirst().stage() == null;
        for (var stage : stages(state, target, first, ends)) {
            var connections = new ArrayList<Integer>();
            boolean allowed = true;
            for (int i = 0; i < travellers.size(); i++) {
                var limit = travellers.get(i).maxConnections();
                int used = limit == null ? 0 : state.connections().get(i) + stage.paths().get(i).legs().size() - 1;
                allowed &= limit == null || used <= limit;
                connections.add(used);
            }
            if (!allowed) continue;
            long cost = stage.cost();
            if (ends) {
                if (visit >= 0) {
                    int needed = visitNights[visit];
                    if (Arrays.stream(stage.arrivals()).anyMatch(arrival -> arrival / DAY + needed > lastDay)) continue;
                }
                for (var label : labels) insert(finished, new Label(label.cost() + cost, label, stage), LABELS_PER_STATE * 3);
                continue;
            }
            int minimum = visitNights[visit];
            int latestDay = Arrays.stream(stage.arrivals()).max().orElse(0) / DAY;
            int earliestDay = Arrays.stream(stage.arrivals()).min().orElse(0) / DAY;
            for (int nights = minimum; nights <= (long) minimum + maxExtraNights && latestDay + nights <= lastDay; nights++) {
                var days = new ArrayList<Integer>();
                for (int arrival : stage.arrivals()) days.add(arrival / DAY + nights);
                // Si unos llegan antes, deben seguir allí cuando lleguen los demás.
                if (latestDay > earliestDay + nights) continue;
                int latest = latestDay == earliestDay + nights ? Arrays.stream(stage.arrivals()).max().orElse(0) : 0;
                var bucket = next.computeIfAbsent(new State(visited, target, days, connections, latest), ignored -> new ArrayList<>());
                for (var label : labels) {
                    if (!insert(bucket, new Label(label.cost() + cost, label, stage), LABELS_PER_STATE)) break;
                }
            }
        }
    }

    /** Inserta en orden y descarta lo que sobra. Devuelve false si ya no cabía. */
    private static boolean insert(List<Label> labels, Label candidate, int limit) {
        if (labels.size() >= limit && candidate.cost() >= labels.getLast().cost()) return false;
        int position = labels.size();
        while (position > 0 && labels.get(position - 1).cost() > candidate.cost()) position--;
        labels.add(position, candidate);
        if (labels.size() > limit) labels.removeLast();
        return true;
    }

    /** Combinaciones de trayectos del grupo entre dos islas, con su coste de coordinación. */
    private List<Stage> stages(State state, Island target, boolean first, boolean ends) {
        List<Object> key = List.of(state.island(), target, state.days(), state.latestArrival(), state.connections(),
            first, ends);
        var cached = stageCache.get(key);
        if (cached != null) return cached;
        checkTime();

        record Partial(List<Path> paths, long cost, int earliest, int latest) {
            long total(int people) { return cost + (long) people * (latest - earliest) * PRIMARY; }
        }
        List<Partial> partials = List.of(new Partial(List.of(), 0, Integer.MAX_VALUE, Integer.MIN_VALUE));
        for (int i = 0; i < travellers.size(); i++) {
            var traveller = travellers.get(i);
            int remainingConnections = traveller.maxConnections() == null ? -1
                : traveller.maxConnections() - state.connections().get(i);
            var options = paths(traveller, state.island(), target, state.days().get(i), state.latestArrival(),
                remainingConnections);
            var extended = new ArrayList<Partial>();
            boolean wide = partials.size() > WIDE_PARTIALS;
            for (var partial : partials) for (var option : wide ? closest(partial.earliest(), partial.latest(),
                options, traveller.count()) : options) {
                int earliest = Math.min(partial.earliest(), option.arrival());
                int latest = Math.max(partial.latest(), option.arrival());
                if (arrivalMargin != null && latest - earliest > arrivalMargin) continue;
                var paths = new ArrayList<>(partial.paths());
                paths.add(option);
                extended.add(new Partial(paths, partial.cost() + traveller.count() * option.cost() * PRIMARY, earliest, latest));
            }
            extended.sort(Comparator.comparingLong(partial -> partial.total(people)));
            partials = extended.size() > PARTIAL_CHOICES ? extended.subList(0, PARTIAL_CHOICES) : extended;
        }
        var ranked = partials.stream()
            .map(partial -> new Stage(partial.paths().stream().mapToInt(Path::arrival).toArray(), partial.paths(),
                partial.total(people) + tieBreak(partial.paths(), first, ends)))
            .sorted(Comparator.comparingLong(Stage::cost)).toList();
        // Solo importa el día de llegada: por cada uno bastan las mejores opciones.
        var perArrival = new HashMap<List<Object>, Integer>();
        var result = new ArrayList<Stage>();
        for (var stage : ranked) {
            var arrivals = stage.arrivals();
            var group = new ArrayList<Object>();
            boolean sameDay = Arrays.stream(arrivals).max().orElse(0) / DAY == Arrays.stream(arrivals).min().orElse(0) / DAY;
            for (int i = 0; i < arrivals.length; i++) {
                group.add(sameDay ? arrivals[i] / DAY : arrivals[i]);
                if (travellers.get(i).maxConnections() != null) group.add(-stage.paths().get(i).legs().size());
            }
            if (perArrival.merge(group, 1, Integer::sum) > CHOICES_PER_ARRIVAL) continue;
            result.add(stage);
        }
        stageCache.put(key, result);
        return result;
    }

    /** Los trayectos que menos encarecen a un grupo parcial ya formado. */
    private List<Path> closest(int earliest, int latest, List<Path> options, int count) {
        if (options.size() <= OPTIONS_PER_PARTIAL) return options;
        return options.stream().sorted(Comparator.comparingLong(option -> count * option.cost()
            + (long) people * (Math.max(latest, option.arrival()) - Math.min(earliest, option.arrival()))))
            .limit(OPTIONS_PER_PARTIAL).toList();
    }

    /**
     * Entre viajes con la misma puntuación se prefiere el más corto y, dentro
     * de él, el que no llega de noche para volver a salir de madrugada.
     */
    private static long tieBreak(List<Path> paths, boolean first, boolean ends) {
        long value = 0;
        for (var path : paths) {
            if (first) value += (long) path.departure() / DAY * DAY_DELAY - path.departure();
            else value += 2L * Math.max(0, EARLY_DEPARTURE - path.departure() % DAY);
            if (ends) value += path.arrival();
            else value += 2L * Math.max(0, path.arrival() % DAY - LATE_ARRIVAL);
        }
        return value;
    }

    /** Mismo criterio de desempate, sobre un itinerario ya montado. */
    static long tieBreak(List<Service> legs, java.time.LocalDate start) {
        long value = 0;
        for (int i = 0; i < legs.size(); i++) {
            var leg = legs.get(i);
            boolean startsStage = i > 0 && leg.departure().toLocalDate().isAfter(legs.get(i - 1).arrival().toLocalDate());
            if (startsStage) {
                value += 2L * Math.max(0, EARLY_DEPARTURE - minuteOfDay(leg.departure()));
                value += 2L * Math.max(0, minuteOfDay(legs.get(i - 1).arrival()) - LATE_ARRIVAL);
            }
        }
        if (!legs.isEmpty()) {
            value += ChronoUnit.MINUTES.between(legs.getFirst().departure(), legs.getLast().arrival())
                + ChronoUnit.DAYS.between(start, legs.getFirst().departure().toLocalDate()) * DAY_DELAY;
        }
        return value;
    }

    private static int minuteOfDay(LocalDateTime time) { return time.getHour() * 60 + time.getMinute(); }

    /**
     * Trayectos enlazados que salen ese día. Para cada hora de llegada se
     * conserva el de menor coste, por lo que el número de transbordos posibles
     * no multiplica el tiempo de cálculo.
     */
    private List<Path> paths(Traveller traveller, Island from, Island target, int day, int notBefore,
                             int remainingConnections) {
        if (day > lastDay) return List.of();
        List<Object> key = List.of(traveller.modes(), traveller.preferredMode() == null ? "" : traveller.preferredMode(),
            from, target, day, notBefore, remainingConnections);
        var cached = pathCache.get(key);
        if (cached != null) return cached;
        int maxLegs = remainingConnections < 0 ? MAX_LEGS_PER_STAGE : Math.min(MAX_LEGS_PER_STAGE, remainingConnections + 1);
        var byArrival = new LinkedHashMap<Integer, Path>();
        var current = new ArrayList<Path>();
        for (var leg : legs(traveller, from, day)) {
            if (leg.departure() >= notBefore) current.add(new Path(List.of(leg.service()), leg.departure(), leg.arrival(), cost(traveller, leg)));
        }
        // Mejor coste para llegar con cada servicio; evita reexplorar enlaces peores.
        var reached = new HashMap<String, Path>();
        for (int legs = 1; legs <= maxLegs && !current.isEmpty(); legs++) {
            var following = new LinkedHashMap<String, Path>();
            for (var path : current) {
                var last = path.legs().getLast();
                if (last.destination() == target) {
                    var key2 = remainingConnections < 0 ? path.arrival() : path.arrival() * 16 + legs;
                    byArrival.merge(key2, path, GroupSearch::better);
                    continue;
                }
                if (last.destination() == from || legs == maxLegs) continue;
                int arrivalDay = path.arrival() / DAY;
                for (int departureDay = path.departure() / DAY; departureDay <= arrivalDay; departureDay++) {
                    for (var leg : legs(traveller, last.destination(), departureDay)) {
                        if (leg.departure() < path.arrival() + transfers.minutesBetween(last, leg.service())) continue;
                        long total = path.cost() + cost(traveller, leg);
                        var known = reached.get(leg.service().id());
                        if (known != null && known.cost() <= total && remainingConnections < 0
                            && !(known.cost() == total && path.departure() > known.departure())) continue;
                        var combined = new ArrayList<>(path.legs());
                        combined.add(leg.service());
                        var candidate = new Path(List.copyOf(combined), path.departure(), leg.arrival(), total);
                        reached.put(leg.service().id(), candidate);
                        following.merge(leg.service().id(), candidate, GroupSearch::better);
                    }
                }
            }
            current = new ArrayList<>(following.values());
        }
        var result = List.copyOf(byArrival.values());
        pathCache.put(key, result);
        return result;
    }

    private static Path better(Path one, Path other) {
        if (one.cost() != other.cost()) return one.cost() < other.cost() ? one : other;
        return other.departure() > one.departure() ? other : one;
    }

    private List<Leg> legs(Traveller traveller, Island island, int day) {
        if (day > lastDay) return List.of();
        var result = new ArrayList<Leg>();
        for (var mode : traveller.modes()) {
            var byDay = departures.getOrDefault(mode, Map.of()).get(island);
            if (byDay != null) result.addAll(byDay.get(day));
        }
        return result;
    }

    private static long cost(Traveller traveller, Leg leg) {
        boolean penalised = traveller.preferredMode() != null && leg.service().mode() != traveller.preferredMode();
        return leg.arrival() - leg.departure() + (penalised ? PREFERENCE_PENALTY : 0);
    }

    private List<List<Service>> routes(Label label) {
        var routes = new ArrayList<List<Service>>();
        for (int i = 0; i < travellers.size(); i++) routes.add(new ArrayList<>());
        for (var current = label; current.stage() != null; current = current.previous()) {
            for (int i = 0; i < routes.size(); i++) routes.get(i).addAll(0, current.stage().paths().get(i).legs());
        }
        return routes;
    }

    private int indexOf(Island island) {
        for (int i = 0; i < visitIslands.length; i++) if (visitIslands[i] == island) return i;
        return -1;
    }

    private int minutes(LocalDateTime time) { return (int) ChronoUnit.MINUTES.between(epoch, time); }

    private void checkTime() { if (System.nanoTime() >= deadline) throw new TimeLimitReached(); }
}
