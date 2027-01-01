package es.horamenos.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static es.horamenos.planning.PlanningModels.Island;

@RestController
@RequestMapping("/api/weather")
public class WeatherController {
    private static final ZoneId CANARY_ZONE = ZoneId.of("Atlantic/Canary");
    // Puntos de referencia costeros próximos a los puertos/aeropuertos usados
    // por el planificador; evitamos representar la altitud del centro de la isla.
    private static final Map<Island, Coordinates> COORDINATES = Map.of(
        Island.TENERIFE, new Coordinates(28.4636, -16.2518),
        Island.GRAN_CANARIA, new Coordinates(28.1000, -15.4134),
        Island.LA_GOMERA, new Coordinates(28.1027, -17.1116),
        Island.LA_PALMA, new Coordinates(28.6835, -17.7642),
        Island.EL_HIERRO, new Coordinates(27.8061, -17.9158),
        Island.FUERTEVENTURA, new Coordinates(28.5004, -13.8627),
        Island.LANZAROTE, new Coordinates(28.9630, -13.5477),
        Island.LA_GRACIOSA, new Coordinates(29.2319, -13.5038)
    );

    private final ObjectMapper mapper;
    private HttpClient httpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }

    public WeatherController(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @GetMapping
    public WeatherResponse forecast(@RequestParam String island, @RequestParam LocalDate date) {
        final Island requested;
        try {
            requested = Island.valueOf(island);
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Isla no válida.");
        }
        var coordinates = COORDINATES.get(requested);
        var today = LocalDate.now(CANARY_ZONE);
        if (date.isBefore(today) || date.isAfter(today.plusDays(15))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "La previsión disponible cubre desde hoy hasta 16 días.");
        }

        String url = "https://api.open-meteo.com/v1/forecast?latitude=" + coordinates.latitude()
            + "&longitude=" + coordinates.longitude()
            + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,wind_speed_10m_max"
            + "&timezone=Atlantic%2FCanary&start_date=" + date + "&end_date=" + date;
        try {
            var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .header("User-Agent", "HoraMenosEnCanarias/0.1 (TFG)")
                .GET()
                .build();
            var response = httpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "El servicio meteorológico no está disponible.");
            }
            JsonNode daily = mapper.readTree(response.body()).path("daily");
            return new WeatherResponse(requested.name(), requested.label(), date,
                value(daily, "temperature_2m_max"), value(daily, "temperature_2m_min"),
                integerValue(daily, "weather_code"), integerValue(daily, "precipitation_probability_max"),
                value(daily, "wind_speed_10m_max"), "Open-Meteo");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo consultar la previsión.");
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo consultar la previsión.");
        }
    }

    private static Double value(JsonNode daily, String key) {
        JsonNode value = daily.path(key).path(0);
        return value.isNumber() ? value.doubleValue() : null;
    }

    private static Integer integerValue(JsonNode daily, String key) {
        JsonNode value = daily.path(key).path(0);
        return value.isNumber() ? value.intValue() : null;
    }

    private record Coordinates(double latitude, double longitude) {}

    public record WeatherResponse(String island, String islandName, LocalDate date,
                                   Double temperatureMax, Double temperatureMin,
                                   Integer weatherCode, Integer precipitationProbability,
                                   Double windSpeedMax, String source) {}
}
