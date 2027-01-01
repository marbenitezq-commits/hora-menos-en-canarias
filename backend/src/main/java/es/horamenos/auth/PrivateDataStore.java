package es.horamenos.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
@ConditionalOnProperty(name = "app.persistence", havingValue = "file", matchIfMissing = true)
public class PrivateDataStore {
    public record User(String email, String passwordHash, String fullName, String phone) {}
    public record Trip(String id, String owner, String name, boolean shared, JsonNode request, JsonNode route) {
        public Trip {
            name = name == null || name.isBlank() ? extractName(request) : name;
        }
        public Trip(String id, String owner, boolean shared, JsonNode request, JsonNode route) {
            this(id, owner, extractName(request), shared, request, route);
        }
        private static String extractName(JsonNode request) {
            String value = request == null ? "" : request.path("tripName").asText("");
            return value.isBlank() ? "Viaje sin nombre" : value;
        }
    }
    private final ObjectMapper mapper;
    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, String> tokens = new ConcurrentHashMap<>();
    private final Map<String, Trip> trips = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Path file = Path.of(System.getProperty("user.dir"), "data", "private-data.json");

    public PrivateDataStore(ObjectMapper mapper) { this.mapper = mapper; load(); }
    public synchronized User register(String email, String password, String fullName, String phone) {
        String normalized = normalize(email); if (users.containsKey(normalized)) throw new IllegalArgumentException("Ese email ya está registrado.");
        User user = new User(normalized, hash(password), fullName.trim(), phone == null ? "" : phone.trim());
        users.put(normalized, user);
        save(); return user;
    }
    public synchronized User authenticate(String email, String password) {
        String normalized = normalize(email);
        User user = users.get(normalized); if (user == null || !matches(user.passwordHash(), password)) return null;
        claimPendingTrips(normalized);
        if (!user.passwordHash().startsWith("pbkdf2$")) { user = new User(user.email(), hash(password), user.fullName(), user.phone()); users.put(user.email(), user); save(); }
        else save();
        return user;
    }
    public synchronized User googleUser(String email, String fullName) {
        String normalized = normalize(email);
        User user = users.get(normalized);
        if (user == null) { user = new User(normalized, "", fullName == null ? "" : fullName, ""); users.put(normalized, user); }
        claimPendingTrips(normalized); save(); return user;
    }
    public synchronized User updateProfile(String email, String fullName, String phone, String currentPassword, String newPassword) {
        String normalized = normalize(email); User current = users.get(normalized);
        if (current == null || (newPassword != null && !newPassword.isBlank() && !matches(current.passwordHash(), currentPassword == null ? "" : currentPassword))) return null;
        String passwordHash = newPassword == null || newPassword.isBlank() ? current.passwordHash() : hash(newPassword);
        User updated = new User(normalized, passwordHash, fullName == null || fullName.isBlank() ? current.fullName() : fullName.trim(), phone == null ? current.phone() : phone.trim());
        users.put(normalized, updated); save(); return updated;
    }
    /** Cambia la contraseña y cierra las sesiones abiertas. Devuelve null si la cuenta no existe. */
    public synchronized User resetPassword(String email, String newPassword) {
        String normalized = normalize(email); User current = users.get(normalized);
        if (current == null) return null;
        User updated = new User(normalized, hash(newPassword), current.fullName(), current.phone());
        users.put(normalized, updated); tokens.values().removeIf(normalized::equals); save(); return updated;
    }
    public String token(User user) { String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32)); tokens.put(token, user.email()); return token; }
    public String emailFrom(String authorization) { if (authorization == null || !authorization.startsWith("Bearer ")) return null; return tokens.get(authorization.substring(7)); }
    public User user(String email) { return users.get(normalize(email)); }
    public synchronized Trip addTrip(String owner, boolean shared, JsonNode request, JsonNode route) { Trip trip = new Trip(UUID.randomUUID().toString(), owner, shared, request, route); trips.put(trip.id(), trip); save(); return trip; }
    public synchronized Trip addTrip(String owner, String name, boolean shared, JsonNode request, JsonNode route) {
        ObjectNode copy = request != null && request.isObject() ? ((ObjectNode) request).deepCopy() : mapper.createObjectNode();
        copy.put("tripName", name == null || name.isBlank() ? "Viaje sin nombre" : name.trim());
        Trip trip = new Trip(UUID.randomUUID().toString(), owner, copy.path("tripName").asText(), shared, copy, route);
        trips.put(trip.id(), trip); save(); return trip;
    }
    public synchronized Trip addPendingTrip(String email, String name, boolean shared, JsonNode request, JsonNode route) {
        return addTrip("pending:" + normalize(email), name, shared, request, route);
    }
    protected synchronized void claimPendingTrips(String email) {
        String pending = "pending:" + normalize(email);
        trips.entrySet().stream().filter(entry -> pending.equals(entry.getValue().owner())).toList().forEach(entry -> {
            Trip trip = entry.getValue();
            trips.put(entry.getKey(), new Trip(trip.id(), normalize(email), trip.name(), trip.shared(), trip.request(), trip.route()));
        });
    }
    public synchronized Trip updateTrip(String owner, String id, String name, boolean shared, JsonNode request, JsonNode route) {
        Trip current = trips.get(id);
        if (current == null || !current.owner().equals(owner)) return null;
        ObjectNode copy = request != null && request.isObject() ? ((ObjectNode) request).deepCopy() : mapper.createObjectNode();
        copy.put("tripName", name == null || name.isBlank() ? current.name() : name.trim());
        JsonNode nextRoute = route == null ? current.route() : route;
        copy.put("routeStale", !copy.equals(current.request()) && java.util.Objects.equals(nextRoute, current.route()));
        Trip updated = new Trip(id, owner, copy.path("tripName").asText(), shared, copy, nextRoute);
        trips.put(id, updated); save(); return updated;
    }
    public Trip visibleTrip(String email, String id) {
        Trip trip = trips.get(id);
        if (trip == null) return null;
        String normalized = normalize(email);
        if (trip.owner().equals(normalized)) return trip;
        if (!trip.shared() || trip.request() == null) return null;
        JsonNode passengers = trip.request().path("passengerConstraints");
        if (!passengers.isArray()) return null;
        for (JsonNode passenger : passengers) {
            if (normalized.equals(normalize(passenger.path("email").asText()))
                && "ACCEPTED".equalsIgnoreCase(passenger.path("invitationStatus").asText("ACCEPTED"))) return trip;
        }
        return null;
    }
    public synchronized Trip addParticipant(String owner, String id, JsonNode participant) {
        Trip current = trips.get(id);
        if (current == null || !current.owner().equals(normalize(owner))) return null;
        ObjectNode request = current.request() != null && current.request().isObject() ? ((ObjectNode) current.request()).deepCopy() : mapper.createObjectNode();
        ArrayNode passengers = request.withArray("passengerConstraints");
        ObjectNode next = participant != null && participant.isObject() ? ((ObjectNode) participant).deepCopy() : mapper.createObjectNode();
        if (!next.hasNonNull("participantId")) next.put("participantId", UUID.randomUUID().toString());
        passengers.add(next);
        return updateTrip(owner, id, current.name(), current.shared(), request, current.route());
    }
    public synchronized Trip updateParticipant(String owner, String id, String participantId, JsonNode participant) {
        Trip current = trips.get(id);
        if (current == null || !current.owner().equals(normalize(owner))) return null;
        ObjectNode request = current.request() != null && current.request().isObject() ? ((ObjectNode) current.request()).deepCopy() : mapper.createObjectNode();
        ArrayNode passengers = request.withArray("passengerConstraints");
        for (int i = 0; i < passengers.size(); i++) {
            if (participantId.equals(passengers.get(i).path("participantId").asText())) {
                ObjectNode next = participant != null && participant.isObject() ? ((ObjectNode) participant).deepCopy() : mapper.createObjectNode();
                next.put("participantId", participantId); passengers.set(i, next);
                return updateTrip(owner, id, current.name(), current.shared(), request, current.route());
            }
        }
        return null;
    }
    public synchronized Trip updateParticipantForAccount(String account, String participantId, JsonNode participant) {
        String normalized = normalize(account);
        for (Trip current : trips.values()) {
            JsonNode passengers = current.request() == null ? null : current.request().path("passengerConstraints");
            if (passengers == null || !passengers.isArray()) continue;
            for (JsonNode passenger : passengers) {
                if (participantId.equals(passenger.path("participantId").asText())
                    && normalized.equals(normalize(passenger.path("email").asText()))
                    && "ACCEPTED".equalsIgnoreCase(passenger.path("invitationStatus").asText("ACCEPTED"))) {
                    return updateParticipant(current.owner(), current.id(), participantId, participant);
                }
            }
        }
        return null;
    }
    public synchronized Trip updateInvitationStatus(String email, String participantId, String status) {
        String normalized = normalize(email);
        for (Trip current : trips.values()) {
            JsonNode passengers = current.request() == null ? null : current.request().path("passengerConstraints");
            if (passengers == null || !passengers.isArray()) continue;
            for (JsonNode passenger : passengers) {
                if (participantId.equals(passenger.path("participantId").asText())
                    && normalized.equals(normalize(passenger.path("email").asText()))) {
                    ObjectNode request = current.request().deepCopy();
                    ArrayNode copy = request.withArray("passengerConstraints");
                    for (int i = 0; i < copy.size(); i++) if (participantId.equals(copy.get(i).path("participantId").asText())) {
                        ((ObjectNode) copy.get(i)).put("invitationStatus", status);
                    }
                    return updateTrip(current.owner(), current.id(), current.name(), current.shared(), request, current.route());
                }
            }
        }
        return null;
    }
    public java.util.List<JsonNode> invitationsFor(String email) {
        String normalized = normalize(email);
        var result = new java.util.ArrayList<JsonNode>();
        for (Trip trip : trips.values()) {
            JsonNode passengers = trip.request() == null ? null : trip.request().path("passengerConstraints");
            if (passengers == null || !passengers.isArray()) continue;
            for (JsonNode passenger : passengers) {
                if (normalized.equals(normalize(passenger.path("email").asText()))
                    && "PENDING".equalsIgnoreCase(passenger.path("invitationStatus").asText(""))) {
                    ObjectNode invitation = mapper.createObjectNode();
                    invitation.put("tripId", trip.id()); invitation.put("tripName", trip.name());
                    invitation.put("participantId", passenger.path("participantId").asText());
                    invitation.put("alias", passenger.path("alias").asText(passenger.path("id").asText("Pasajero")));
                    result.add(invitation);
                }
            }
        }
        return result;
    }
    public java.util.List<Trip> tripsFor(String email) {
        String normalized = normalize(email);
        return trips.values().stream().filter(t -> {
            if (t.owner().equals(normalized)) return true;
            if (!t.shared() || t.request() == null) return false;
            JsonNode passengers = t.request().path("passengerConstraints");
            if (!passengers.isArray()) return false;
            for (JsonNode passenger : passengers) {
                if (normalized.equals(normalize(passenger.path("email").asText()))
                    && "ACCEPTED".equalsIgnoreCase(passenger.path("invitationStatus").asText("ACCEPTED"))) return true;
            }
            return false;
        }).toList();
    }
    public synchronized boolean removeTrip(String owner, String id) { Trip trip = trips.get(id); if (trip == null || !trip.owner().equals(owner)) return false; trips.remove(id); save(); return true; }
    private String normalize(String email) { return email == null ? "" : email.trim().toLowerCase(); }
    private byte[] randomBytes(int n) { byte[] bytes = new byte[n]; random.nextBytes(bytes); return bytes; }
    private String hash(String value) { try {
        byte[] salt = randomBytes(16); int iterations = 120_000;
        KeySpec spec = new PBEKeySpec(value.toCharArray(), salt, iterations, 256);
        byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        return "pbkdf2$" + iterations + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(derived);
    } catch (Exception e) { throw new IllegalStateException(e); } }
    private boolean matches(String stored, String value) { try {
        if (stored == null) return false;
        if (!stored.startsWith("pbkdf2$")) { var md = java.security.MessageDigest.getInstance("SHA-256"); return java.security.MessageDigest.isEqual(Base64.getEncoder().encode(md.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))), stored.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        String[] parts = stored.split("\\$"); int iterations = Integer.parseInt(parts[1]); byte[] salt = Base64.getDecoder().decode(parts[2]); byte[] expected = Base64.getDecoder().decode(parts[3]);
        byte[] actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(value.toCharArray(), salt, iterations, expected.length * 8)).getEncoded();
        return java.security.MessageDigest.isEqual(actual, expected);
    } catch (Exception e) { return false; } }
    private synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            ObjectNode root = mapper.createObjectNode();
            root.set("users", mapper.valueToTree(users));
            root.set("trips", mapper.valueToTree(trips));
            Files.writeString(file, mapper.writeValueAsString(root));
        } catch (Exception ignored) {
        }
    }

    private void load() {
        try {
            if (!Files.exists(file)) {
                return;
            }
            JsonNode root = mapper.readTree(Files.readString(file));
            root.path("users").fields().forEachRemaining(entry ->
                users.put(entry.getKey(), mapper.convertValue(entry.getValue(), User.class)));
            root.path("trips").fields().forEachRemaining(entry ->
                trips.put(entry.getKey(), mapper.convertValue(entry.getValue(), Trip.class)));
        } catch (Exception ignored) {
        }
    }
    private String randomToken() { return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32)); }
}
