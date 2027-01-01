package es.horamenos.planning;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;

import static es.horamenos.planning.PlanningModels.*;

@Component
public class TransportCatalog {
    private static final String HEADER = "id,origin,destination,departureTerminal,arrivalTerminal,mode,departure,arrival,operator";
    private static final DateTimeFormatter GTFS_DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private final ResourceLoader resources;
    private final String csv;
    private final String source;
    private final String gtfsUrl;
    private final String flightsCsv;
    private final String flightsSource;
    private final String fallbackCsv;
    private final String fallbackSource;
    private final String cacheCsv;
    private volatile List<Service> services;
    private volatile Catalog metadata;

    public TransportCatalog(ResourceLoader resources, String csv, String source) throws IOException {
        this(resources, csv, source, "", "", "", "", "", "");
    }

    @Autowired
    public TransportCatalog(ResourceLoader resources, @Value("${transport.catalog.csv:}") String csv,
                            @Value("${transport.catalog.source:}") String source,
                            @Value("${transport.catalog.gtfs-url:}") String gtfsUrl,
                            @Value("${transport.catalog.flights-csv:}") String flightsCsv,
                            @Value("${transport.catalog.flights-source:}") String flightsSource,
                            @Value("${transport.catalog.fallback-csv:classpath:ferries-canarias.csv}") String fallbackCsv,
                            @Value("${transport.catalog.fallback-source:GTFS-cache}") String fallbackSource,
                            @Value("${transport.catalog.cache-csv:data/ferries-canarias-cache.csv}") String cacheCsv) throws IOException {
        this.resources = resources;
        this.csv = csv;
        this.source = source;
        this.gtfsUrl = gtfsUrl;
        this.flightsCsv = flightsCsv;
        this.flightsSource = flightsSource;
        this.fallbackCsv = fallbackCsv;
        this.fallbackSource = fallbackSource;
        this.cacheCsv = cacheCsv;
        reloadCatalog();
    }

    /**
     * Recarga el catálogo una vez al día. Si la fuente remota falla, se
     * conserva el catálogo que ya estaba funcionando.
     */
    @Scheduled(cron = "${transport.catalog.refresh-cron:0 0 3 * * *}", zone = "Europe/Madrid")
    public synchronized void refreshDaily() {
        try {
            reloadCatalog();
        } catch (IOException error) {
            System.err.println("No se pudo actualizar el catálogo de transporte; se conserva el anterior: " + error.getMessage());
        }
    }

    private void reloadCatalog() throws IOException {
        var islands = Arrays.stream(Island.values()).map(i -> new IslandOption(i, i.label())).toList();
        Loaded loaded;
        List<Service> combined = new ArrayList<>();
        Loaded base;
        String baseSource;
        if (!csv.isBlank()) { base = loadCsv(resources, csv, source); baseSource = source; }
        else if (!gtfsUrl.isBlank()) {
            try {
                base = loadGtfs(gtfsUrl);
                // Un feed GTFS sin servicios de ferri no es utilizable para el
                // planificador aunque la descarga haya terminado correctamente.
                // En ese caso usamos el catálogo local completo como respaldo.
                if (base.entries().stream().noneMatch(service -> service.mode() == Mode.FERRY)) {
                    var cached = cachePath();
                    if (cached != null && Files.exists(cached)) {
                        base = loadCsv(resources, cached.toUri().toString(), fallbackSource);
                        baseSource = fallbackSource;
                    } else if (!fallbackCsv.isBlank()) {
                        base = loadCsv(resources, fallbackCsv, fallbackSource);
                        baseSource = fallbackSource;
                    } else {
                        baseSource = gtfsUrl;
                    }
                } else {
                    persistFerryCache(base.entries());
                    baseSource = gtfsUrl;
                }
            } catch (IOException remoteFailure) {
                var cached = cachePath();
                if (cached != null && Files.exists(cached)) {
                    base = loadCsv(resources, cached.toUri().toString(), fallbackSource);
                    baseSource = fallbackSource;
                } else {
                    if (fallbackCsv.isBlank()) throw remoteFailure;
                    base = loadCsv(resources, fallbackCsv, fallbackSource);
                    baseSource = fallbackSource;
                }
            }
        } else { base = new Loaded(List.of()); baseSource = null; }
        combined.addAll(base.entries());
        if (!flightsCsv.isBlank()) combined.addAll(loadCsv(resources, flightsCsv, flightsSource).entries());
        loaded = new Loaded(combined);
        services = List.copyOf(loaded.entries());
        String catalogSource = baseSource;
        if (!flightsSource.isBlank()) catalogSource = catalogSource == null || catalogSource.isBlank()
            ? flightsSource : catalogSource + " + " + flightsSource;
        metadata = new Catalog(islands, loaded.from(), loaded.until(), "Atlantic/Canary", catalogSource);
    }

    private Path cachePath() {
        return cacheCsv == null || cacheCsv.isBlank() ? null : Path.of(cacheCsv).toAbsolutePath();
    }

    private void persistFerryCache(List<Service> entries) {
        var target = cachePath();
        if (target == null) return;
        try {
            var parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            var temporary = target.resolveSibling(target.getFileName() + ".tmp");
            var csv = new StringBuilder(HEADER).append(System.lineSeparator());
            entries.stream().filter(service -> service.mode() == Mode.FERRY).forEach(service -> csv
                .append(service.id()).append(',')
                .append(service.origin()).append(',')
                .append(service.destination()).append(',')
                .append(service.departureTerminal()).append(',')
                .append(service.arrivalTerminal()).append(',')
                .append(service.mode()).append(',')
                .append(service.departure()).append(',')
                .append(service.arrival()).append(',')
                .append(service.operator()).append(System.lineSeparator()));
            Files.writeString(temporary, csv.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            System.err.println("No se pudo guardar la caché del catálogo de ferris: " + error.getMessage());
        }
    }

    public Catalog metadata() { return metadata; }
    public List<Service> services() { return services; }

    private static Loaded loadCsv(ResourceLoader resources, String csv, String source) throws IOException {
        if (source.isBlank()) throw new IOException("Indica la procedencia de los horarios en transport.catalog.source.");
        List<Service> entries = new ArrayList<>(); var ids = new HashSet<String>();
        try (var reader = new BufferedReader(new InputStreamReader(resources.getResource(csv).getInputStream(), StandardCharsets.UTF_8))) {
            var header = reader.readLine();
            if (header != null) header = header.replace("\uFEFF", "");
            if (!HEADER.equals(header)) throw new IOException("La cabecera del CSV de transporte no coincide con el formato requerido.");
            String line; int row = 1;
            while ((line = reader.readLine()) != null) {
                row++; String[] c = line.split(",", -1);
                if (c.length != 9 || Arrays.stream(c).anyMatch(String::isBlank) || !ids.add(c[0])) throw new IOException("Fila inválida en el catálogo: " + row);
                entries.add(service(c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8], source));
            }
        }
        return new Loaded(entries);
    }

    private static Loaded loadGtfs(String url) throws IOException {
        try {
            var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", "HoraMenosEnCanarias/0.1 (TFG)").GET().build();
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() / 100 != 2) throw new IOException("El feed GTFS respondió HTTP " + response.statusCode());
            Map<String, List<String[]>> tables = new HashMap<>();
            try (var zip = new ZipInputStream(new ByteArrayInputStream(response.body()))) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) if (!entry.isDirectory()) {
                    var lines = new BufferedReader(new InputStreamReader(zip, StandardCharsets.UTF_8)).lines().toList();
                    if (!lines.isEmpty()) tables.put(entry.getName(), lines.stream().skip(1).map(s -> s.split(",", -1)).toList());
                }
            }
            return convertGtfs(tables, url);
        } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException("Consulta GTFS interrumpida", error); }
    }

    private static Loaded convertGtfs(Map<String, List<String[]>> t, String source) throws IOException {
        Map<String, String> stopNames = new HashMap<>(); Map<String, Island> stopIslands = new HashMap<>();
        for (var r : t.getOrDefault("stops.txt", List.of())) if (r.length >= 2) {
            // GTFS: stop_id está en la primera columna y stop_name en la segunda.
            // El catálogo interno necesita conservar ambos asociados al mismo id.
            var island = islandFor(r[1]);
            if (island != null) { stopNames.put(r[0], r[1]); stopIslands.put(r[0], island); }
        }
        Map<String, String> trips = new HashMap<>();
        for (var r : t.getOrDefault("trips.txt", List.of())) if (r.length >= 6) {
            // Este feed ordena trips.txt como route_id,service_id,headsign,
            // direction_id,shape_id,trip_id.
            trips.put(r[5], r[1]);
        }
        Map<String, List<StopTime>> times = new HashMap<>();
        for (var r : t.getOrDefault("stop_times.txt", List.of())) if (r.length >= 5) times.computeIfAbsent(r[0], k -> new ArrayList<>()).add(new StopTime(r[1], r[2], r[3], Integer.parseInt(r[4])));
        Map<String, List<Calendar>> calendars = new HashMap<>();
        // El feed utilizado por Transitous ordena calendar.txt como
        // lunes..domingo,start_date,end_date,service_id.
        for (var r : t.getOrDefault("calendar.txt", List.of())) if (r.length >= 10) calendars.computeIfAbsent(r[9], k -> new ArrayList<>()).add(new Calendar(r));
        List<Service> entries = new ArrayList<>();
        for (var trip : times.entrySet()) {
            var serviceId = trips.get(trip.getKey()); if (serviceId == null) continue;
            var ordered = trip.getValue().stream().sorted(Comparator.comparingInt(StopTime::sequence)).toList();
            for (var cal : calendars.getOrDefault(serviceId, List.of())) for (LocalDate date = cal.start; !date.isAfter(cal.end); date = date.plusDays(1)) if (cal.active(date.getDayOfWeek())) {
                for (int i = 0; i + 1 < ordered.size(); i++) {
                    var a = ordered.get(i); var b = ordered.get(i + 1); var from = stopIslands.get(a.stopId); var to = stopIslands.get(b.stopId);
                    if (from == null || to == null || from == to) continue;
                    var departure = LocalDateTime.of(date, gtfsTime(a.departure)); var arrival = LocalDateTime.of(date, gtfsTime(b.arrival)); if (arrival.isBefore(departure)) arrival = arrival.plusDays(1);
                    entries.add(new Service("FO-" + trip.getKey() + "-" + date + "-" + i, from, to, stopNames.get(a.stopId), stopNames.get(b.stopId), Mode.FERRY, departure, arrival, "Fred. Olsen Express", "GTFS: " + source));
                }
            }
        }
        return new Loaded(entries);
    }

    private static Island islandFor(String n) {
        if (n.contains("Tenerife") || n.contains("Cristianos")) return Island.TENERIFE;
        if (n.contains("Agaete") || n.contains("Las Palmas")) return Island.GRAN_CANARIA;
        if (n.contains("Arrecife") || n.contains("Playa Blanca")) return Island.LANZAROTE;
        if (n.contains("Corralejo") || n.contains("Morro Jable")) return Island.FUERTEVENTURA;
        if (n.contains("La Palma")) return Island.LA_PALMA;
        if (n.contains("Gomera") || n.contains("Santiago") || n.contains("Valle Gran Rey")) return Island.LA_GOMERA;
        if (n.contains("Valverde")) return Island.EL_HIERRO;
        return null;
    }
    private static LocalTime gtfsTime(String v) { var p = v.split(":"); return LocalTime.of(Integer.parseInt(p[0]) % 24, Integer.parseInt(p[1]), Integer.parseInt(p[2])); }
    private static Service service(String id, String o, String d, String dt, String at, String m, String dep, String arr, String op, String source) {
        var start = LocalDateTime.parse(dep); var end = LocalDateTime.parse(arr); return new Service(id, Island.valueOf(o), Island.valueOf(d), dt, at, Mode.valueOf(m), start, end, op, source);
    }
    private record StopTime(String arrival, String departure, String stopId, int sequence) {}
    private record Calendar(LocalDate start, LocalDate end, Set<DayOfWeek> days) {
        Calendar(String[] r) {
            // Este feed usa: lunes...domingo,start_date,end_date,service_id.
            this(LocalDate.parse(r[7], GTFS_DATE), LocalDate.parse(r[8], GTFS_DATE),
                java.util.stream.IntStream.range(0, 7)
                    .filter(i -> "1".equals(r[i]))
                    .mapToObj(i -> DayOfWeek.of(i + 1))
                    .collect(java.util.stream.Collectors.toSet()));
        }
        boolean active(DayOfWeek day) { return days.contains(day); }
    }
    private record Loaded(List<Service> entries) {
        LocalDate from() { return entries.stream().map(s -> s.departure().toLocalDate()).min(LocalDate::compareTo).orElse(null); }
        LocalDate until() { return entries.stream().map(s -> s.arrival().toLocalDate()).max(LocalDate::compareTo).orElse(null); }
    }
}
