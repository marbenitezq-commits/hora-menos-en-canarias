package es.horamenos.auth;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import es.horamenos.planning.Planner;
import es.horamenos.planning.PlanningModels;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final PrivateDataStore store;
    private final ObjectMapper mapper;
    private final Planner planner;
    private final String googleClientId;
    public AuthController(PrivateDataStore store, ObjectMapper mapper, Planner planner,
                          @Value("${app.google.client-id:}") String googleClientId) {
        this.store = store; this.mapper = mapper; this.planner = planner;
        this.googleClientId = googleClientId == null ? "" : googleClientId.trim();
    }

    @PostMapping("/auth/register")
    public RegistrationResponse register(@RequestBody Credentials credentials) {
        validate(credentials);
        if (credentials.fullName() == null || credentials.fullName().trim().length() < 2) {
            throw new ApiException("Introduce tu nombre completo.");
        }
        try {
            store.register(credentials.email(), credentials.password(), credentials.fullName(), credentials.phone());
            return new RegistrationResponse("Cuenta creada correctamente. Ya puedes iniciar sesión.");
        } catch (IllegalArgumentException error) {
            throw new ApiException(error.getMessage());
        }
    }

    @PostMapping("/auth/google")
    public AuthResponse google(@RequestBody GoogleCredentials credentials) {
        if (credentials == null || credentials.idToken() == null || credentials.idToken().isBlank()) {
            throw new ApiException("No se recibió la credencial de Google.");
        }
        var identity = verifyGoogle(credentials.idToken());
        return response(store.googleUser(identity.email(), identity.fullName()));
    }

    /**
     * Recupera el acceso sin enviar correos: Google confirma que la persona es
     * la dueña de la dirección y entonces puede elegir otra contraseña.
     */
    @PostMapping("/auth/google/password")
    public AuthResponse resetPassword(@RequestBody GooglePasswordReset reset) {
        if (googleClientId.isBlank()) throw new ApiException("La recuperación de contraseña no está configurada en este servidor.");
        if (reset == null || reset.idToken() == null || reset.idToken().isBlank()) {
            throw new ApiException("No se recibió la credencial de Google.");
        }
        if (reset.newPassword() == null || reset.newPassword().length() < 6) {
            throw new ApiException("La nueva contraseña debe tener al menos 6 caracteres.");
        }
        var user = store.resetPassword(verifyGoogle(reset.idToken()).email(), reset.newPassword());
        if (user == null) throw new ApiException("No hay ninguna cuenta con ese correo de Google.");
        return response(user);
    }

    /** Protegido para poder probar los flujos sin llamar a Google. */
    protected GoogleIdentity verifyGoogle(String idToken) {
        try {
            var request = HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/tokeninfo?id_token="
                + URLEncoder.encode(idToken, StandardCharsets.UTF_8))).GET().build();
            var httpResponse = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (httpResponse.statusCode() != 200) throw new ApiException("La credencial de Google no es válida.");
            var json = mapper.readTree(httpResponse.body());
            String email = json.path("email").asText("");
            if (!json.path("email_verified").asBoolean(false) || email.isBlank()) throw new ApiException("Google no ha verificado este correo.");
            // Una credencial emitida para otra aplicación no sirve para entrar aquí.
            if (!googleClientId.isBlank() && !googleClientId.equals(json.path("aud").asText(""))) {
                throw new ApiException("La credencial de Google no es válida.");
            }
            return new GoogleIdentity(email, json.path("name").asText(""));
        } catch (ApiException error) { throw error; }
        catch (Exception error) { throw new ApiException("No se pudo validar la cuenta de Google."); }
    }

    @PostMapping("/auth/login")
    public AuthResponse login(@RequestBody Credentials credentials) {
        validate(credentials);
        var user = store.authenticate(credentials.email(), credentials.password());
        if (user == null) {
            throw new ApiException("Email o contraseña incorrectos.");
        }
        return response(user);
    }

    @GetMapping("/auth/me")
    public AuthResponse me(@RequestHeader(value = "Authorization", required = false) String authorization) {
        var email = store.emailFrom(authorization);
        if (email == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Necesitas iniciar sesión.");
        }
        return response(store.user(email));
    }

    @PutMapping("/auth/me")
    public AuthResponse updateProfile(@RequestHeader(value = "Authorization", required = false) String authorization,
                                      @RequestBody ProfileUpdate profile) {
        String email = required(authorization);
        if (profile.newPassword() != null && !profile.newPassword().isBlank() && profile.newPassword().length() < 6) {
            throw new ApiException("La nueva contraseña debe tener al menos 6 caracteres.");
        }
        var user = store.updateProfile(email, profile.fullName(), profile.phone(), profile.currentPassword(), profile.newPassword());
        if (user == null) throw new ApiException("La contraseña actual no es correcta.");
        return response(user);
    }

    @PostMapping("/trips")
    public PrivateDataStore.Trip add(@RequestHeader(value = "Authorization", required = false) String authorization,
                                    @RequestBody TripRequest trip) {
        var email = required(authorization);
        return store.addTrip(email, trip.name(), trip.shared(), trip.request(), trip.route());
    }

    @PostMapping("/trips/anonymous")
    public PrivateDataStore.Trip addAnonymous(@RequestHeader(value = "Authorization", required = false) String authorization,
                                              @RequestBody TripRequest trip) {
        // The endpoint name is kept for backwards compatibility, but saving a
        // trip always requires an authenticated account. An email entered in a
        // form is not proof of ownership and must never grant access to data.
        return add(authorization, trip);
    }

    @PutMapping("/trips/{id}")
    public PrivateDataStore.Trip update(@RequestHeader(value = "Authorization", required = false) String authorization,
                                        @PathVariable String id, @RequestBody TripRequest trip) {
        var email = required(authorization);
        var updated = store.updateTrip(email, id, trip.name(), trip.shared(), trip.request(), trip.route());
        if (updated == null) throw new ApiException("No puedes modificar este viaje.");
        return updated;
    }

    @GetMapping("/trips")
    public java.util.List<PrivateDataStore.Trip> list(
        @RequestHeader(value = "Authorization", required = false) String authorization) {
        return store.tripsFor(required(authorization));
    }

    @GetMapping("/invitations")
    public java.util.List<JsonNode> invitations(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return store.invitationsFor(required(authorization));
    }

    @GetMapping("/trips/{id}")
    public PrivateDataStore.Trip get(@RequestHeader(value = "Authorization", required = false) String authorization,
                                     @PathVariable String id) {
        var trip = store.visibleTrip(required(authorization), id);
        if (trip == null) throw new ApiException("No tienes permiso para consultar este viaje.");
        return trip;
    }

    @PostMapping("/trips/{id}/participants")
    public PrivateDataStore.Trip addParticipant(@RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable String id, @RequestBody JsonNode participant) {
        if (participant != null && participant.isObject()) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) participant).put("role", "PARTICIPANT");
            // El planificador identifica cada ruta por este valor: no puede faltar.
            if (participant.path("id").asText("").isBlank()) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) participant).put("id",
                    participant.path("alias").asText("") + "::" + java.util.UUID.randomUUID());
            }
            ((com.fasterxml.jackson.databind.node.ObjectNode) participant).put("invitationStatus",
                participant.path("email").asText("").isBlank() ? "ACCEPTED" : "PENDING");
        }
        var trip = store.addParticipant(required(authorization), id, participant);
        if (trip == null) throw new ApiException("Solo la persona organizadora puede añadir participantes.");
        return trip;
    }

    @PostMapping("/invitations/{participantId}/accept")
    public PrivateDataStore.Trip acceptInvitation(@RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable String participantId) {
        var trip = store.updateInvitationStatus(required(authorization), participantId, "ACCEPTED");
        if (trip == null) throw new ApiException("La invitación no existe o no corresponde a tu cuenta.");
        return trip;
    }

    @PostMapping("/invitations/{participantId}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void rejectInvitation(@RequestHeader(value = "Authorization", required = false) String authorization,
                                 @PathVariable String participantId) {
        if (store.updateInvitationStatus(required(authorization), participantId, "REJECTED") == null) {
            throw new ApiException("La invitación no existe o no corresponde a tu cuenta.");
        }
    }

    @PutMapping("/trips/{id}/participants/{participantId}")
    public PrivateDataStore.Trip updateParticipant(@RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable String id, @PathVariable String participantId,
                                                   @RequestBody JsonNode participant) {
        var trip = store.updateParticipant(required(authorization), id, participantId, participant);
        if (trip == null) throw new ApiException("No puedes modificar este participante.");
        return trip;
    }

    @PutMapping("/participants/{participantId}")
    public PrivateDataStore.Trip updateOwnParticipant(@RequestHeader(value = "Authorization", required = false) String authorization,
                                                      @PathVariable String participantId,
                                                      @RequestBody JsonNode participant) {
        var trip = store.updateParticipantForAccount(required(authorization), participantId, participant);
        if (trip == null) throw new ApiException("No puedes modificar este participante.");
        return trip;
    }

    @PostMapping("/trips/{id}/validate")
    public ValidationResponse validateTrip(@RequestHeader(value = "Authorization", required = false) String authorization,
                                           @PathVariable String id) {
        var trip = store.visibleTrip(required(authorization), id);
        if (trip == null) throw new ApiException("No tienes permiso para validar este viaje.");
        try {
            var request = mapper.treeToValue(trip.request(), PlanningModels.PlanRequest.class);
            var result = planner.plan(request);
            return new ValidationResponse(result.status().name(), result.status() == PlanningModels.Status.SOLUTION_FOUND,
                result.alternatives().size(), result.status() == PlanningModels.Status.NO_SOLUTION ? "No hay una combinación compatible." : "Configuración válida.");
        } catch (Exception error) {
            return new ValidationResponse("INVALID", false, 0, error.getMessage() == null ? "La configuración no es válida." : error.getMessage());
        }
    }

    @PostMapping("/trips/{id}/plan")
    public PlanningModels.PlanResult planTrip(@RequestHeader(value = "Authorization", required = false) String authorization,
                                              @PathVariable String id) {
        var trip = store.visibleTrip(required(authorization), id);
        if (trip == null) throw new ApiException("No tienes permiso para planificar este viaje.");
        try {
            return planner.plan(mapper.treeToValue(trip.request(), PlanningModels.PlanRequest.class));
        } catch (Exception error) {
            throw new ApiException("La configuración del viaje no se puede planificar.");
        }
    }

    @GetMapping("/trips/{id}/itineraries")
    public JsonNode itineraries(@RequestHeader(value = "Authorization", required = false) String authorization,
                                @PathVariable String id) {
        var trip = store.visibleTrip(required(authorization), id);
        if (trip == null) throw new ApiException("No tienes permiso para consultar este viaje.");
        return trip.route() == null ? mapper.createArrayNode() : trip.route();
    }

    @PutMapping("/trips/{id}/selected-itinerary")
    public PrivateDataStore.Trip selectItinerary(@RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable String id, @RequestBody JsonNode route) {
        var email = required(authorization);
        var trip = store.visibleTrip(email, id);
        if (trip == null || !trip.owner().equals(email)) throw new ApiException("Solo la persona organizadora puede seleccionar el itinerario.");
        var updated = store.updateTrip(email, id, trip.name(), trip.shared(), trip.request(), route);
        if (updated == null) throw new ApiException("No se pudo guardar el itinerario seleccionado.");
        return updated;
    }

    @DeleteMapping("/trips/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@RequestHeader(value = "Authorization", required = false) String authorization,
                       @PathVariable String id) {
        if (!store.removeTrip(required(authorization), id)) {
            throw new ApiException("No puedes eliminar este viaje.");
        }
    }

    private String required(String authorization) {
        var email = store.emailFrom(authorization);
        if (email == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Necesitas iniciar sesión.");
        }
        return email;
    }

    private AuthResponse response(PrivateDataStore.User user) {
        String phone = user.phone();
        if (phone != null && phone.contains("@")) phone = "";
        return new AuthResponse(store.token(user), user.email(), user.fullName(), phone);
    }

    private void validate(Credentials credentials) {
        if (credentials == null || credentials.email() == null || credentials.password() == null
            || credentials.password().length() < 6) {
            throw new ApiException("Introduce un email y una contraseña de al menos 6 caracteres.");
        }
        if (!credentials.email().matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new ApiException("Introduce un email válido.");
        }
        if (credentials.fullName() != null && credentials.fullName().trim().length() < 2) {
            throw new ApiException("Introduce tu nombre completo.");
        }
    }

    public record Credentials(String email, String password, String fullName, String phone) {}
    public record GoogleCredentials(String idToken) {}
    public record GooglePasswordReset(String idToken, String newPassword) {}
    public record GoogleIdentity(String email, String fullName) {}
    public record RegistrationResponse(String message) {}
    public record AuthResponse(String token, String email, String fullName, String phone) {}
    public record ProfileUpdate(String fullName, String phone, String currentPassword, String newPassword) {}
    public record TripRequest(String name, boolean shared, JsonNode request, JsonNode route, String ownerEmail, List<String> ownerEmails) {
        public TripRequest(String name, boolean shared, JsonNode request, JsonNode route) {
            this(name, shared, request, route, null, List.of());
        }
        public TripRequest(String name, boolean shared, JsonNode request, JsonNode route, String ownerEmail) {
            this(name, shared, request, route, ownerEmail, List.of());
        }
    }
    public record ValidationResponse(String status, boolean valid, int alternatives, String message) {}

    @ExceptionHandler(ApiException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> apiError(ApiException error) {
        return Map.of("message", error.getMessage());
    }

    static class ApiException extends RuntimeException {
        ApiException(String message) {
            super(message);
        }
    }
}
