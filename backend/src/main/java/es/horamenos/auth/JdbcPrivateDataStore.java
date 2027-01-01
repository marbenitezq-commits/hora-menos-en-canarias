package es.horamenos.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

@Component
@ConditionalOnProperty(name = "app.persistence", havingValue = "mysql")
public class JdbcPrivateDataStore extends PrivateDataStore {
    private final ObjectMapper mapper;
    private final String url;
    private final String username;
    private final String password;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, String> tokens = new ConcurrentHashMap<>();

    public JdbcPrivateDataStore(ObjectMapper mapper,
                                @Value("${app.persistence.mysql.url}") String url,
                                @Value("${app.persistence.mysql.username}") String username,
                                @Value("${app.persistence.mysql.password}") String password) {
        super(mapper);
        this.mapper = mapper;
        this.url = url;
        this.username = username;
        this.password = password;
    }

    @PostConstruct
    void createSchema() {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS users (email VARCHAR(320) PRIMARY KEY, password_hash TEXT NOT NULL, full_name VARCHAR(200) NOT NULL, phone VARCHAR(50) NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS trips (id CHAR(36) PRIMARY KEY, owner_email VARCHAR(320) NOT NULL, name VARCHAR(240) NOT NULL, shared BOOLEAN NOT NULL DEFAULT FALSE, request_json LONGTEXT NOT NULL, route_json LONGTEXT NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT fk_trips_owner FOREIGN KEY (owner_email) REFERENCES users(email) ON DELETE CASCADE)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS pending_trips (id CHAR(36) PRIMARY KEY, owner_email VARCHAR(320) NOT NULL, name VARCHAR(240) NOT NULL, shared BOOLEAN NOT NULL DEFAULT FALSE, request_json LONGTEXT NOT NULL, route_json LONGTEXT NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
            try { statement.executeUpdate("ALTER TABLE trips ADD COLUMN name VARCHAR(240) NOT NULL DEFAULT 'Viaje sin nombre'"); } catch (SQLException ignored) { }
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS participants (id CHAR(36) PRIMARY KEY, trip_id CHAR(36) NOT NULL, account_email VARCHAR(320) NULL, alias VARCHAR(200) NOT NULL, role VARCHAR(30) NOT NULL DEFAULT 'PARTICIPANT', invitation_status VARCHAR(30) NOT NULL DEFAULT 'ACCEPTED', allowed_modes VARCHAR(80) NOT NULL, FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE CASCADE)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS restrictions (id CHAR(36) PRIMARY KEY, participant_id CHAR(36) NOT NULL, type VARCHAR(50) NOT NULL, value VARCHAR(200) NOT NULL, mandatory BOOLEAN NOT NULL DEFAULT TRUE, FOREIGN KEY (participant_id) REFERENCES participants(id) ON DELETE CASCADE)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS transport_sources (id CHAR(36) PRIMARY KEY, name VARCHAR(200) NOT NULL, url TEXT, obtained_at DATE, valid_from DATE, valid_until DATE)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS transport_services (id VARCHAR(160) PRIMARY KEY, source_id CHAR(36) NULL, origin_island VARCHAR(80) NOT NULL, destination_island VARCHAR(80) NOT NULL, origin_terminal VARCHAR(160) NOT NULL, destination_terminal VARCHAR(160) NOT NULL, mode VARCHAR(20) NOT NULL, departure DATETIME NOT NULL, arrival DATETIME NOT NULL, operator_name VARCHAR(160) NOT NULL, FOREIGN KEY (source_id) REFERENCES transport_sources(id))");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS itineraries (id CHAR(36) PRIMARY KEY, trip_id CHAR(36) NOT NULL, status VARCHAR(30) NOT NULL, score BIGINT NOT NULL, transport_minutes BIGINT NOT NULL, waiting_minutes BIGINT NOT NULL, FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE CASCADE)");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS itinerary_legs (id CHAR(36) PRIMARY KEY, itinerary_id CHAR(36) NOT NULL, service_id VARCHAR(160) NOT NULL, participant_id CHAR(36) NULL, leg_order INT NOT NULL, FOREIGN KEY (itinerary_id) REFERENCES itineraries(id) ON DELETE CASCADE, FOREIGN KEY (service_id) REFERENCES transport_services(id), FOREIGN KEY (participant_id) REFERENCES participants(id))");
        } catch (SQLException error) {
            throw new IllegalStateException("No se pudo inicializar el esquema MySQL.", error);
        }
    }

    @Override
    public synchronized User register(String email, String rawPassword, String fullName, String phone) {
        String normalized = normalize(email);
        if (user(normalized) != null) throw new IllegalArgumentException("Ese email ya está registrado.");
        User user = new User(normalized, hash(rawPassword), fullName.trim(), phone == null ? "" : phone.trim());
        execute("INSERT INTO users(email,password_hash,full_name,phone) VALUES (?,?,?,?)", normalized, user.passwordHash(), user.fullName(), user.phone());
        return user;
    }

    @Override
    public synchronized User authenticate(String email, String rawPassword) {
        User user = user(email);
        if (user == null || !matches(user.passwordHash(), rawPassword)) return null;
        return user;
    }

    @Override
    public synchronized User googleUser(String email, String fullName) {
        String normalized = normalize(email);
        User user = user(normalized);
        if (user == null) {
            user = new User(normalized, "", fullName == null ? "" : fullName, "");
            execute("INSERT INTO users(email,password_hash,full_name,phone) VALUES (?,?,?,?)", normalized, "", user.fullName(), "");
        }
        claimPendingTrips(normalized);
        return user(normalized);
    }

    @Override
    public synchronized User updateProfile(String email, String fullName, String phone, String currentPassword, String newPassword) {
        User current = user(email);
        if (current == null || (newPassword != null && !newPassword.isBlank() && !matches(current.passwordHash(), currentPassword == null ? "" : currentPassword))) return null;
        String passwordHash = newPassword == null || newPassword.isBlank() ? current.passwordHash() : hash(newPassword);
        execute("UPDATE users SET full_name=?,phone=?,password_hash=? WHERE email=?", fullName == null || fullName.isBlank() ? current.fullName() : fullName.trim(), phone == null ? current.phone() : phone.trim(), passwordHash, normalize(email));
        return user(email);
    }

    @Override
    public synchronized User resetPassword(String email, String newPassword) {
        String normalized = normalize(email);
        if (user(normalized) == null) return null;
        execute("UPDATE users SET password_hash=? WHERE email=?", hash(newPassword), normalized);
        tokens.values().removeIf(normalized::equals);
        return user(normalized);
    }

    @Override
    public String token(User user) {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
        tokens.put(token, user.email());
        return token;
    }

    @Override
    public String emailFrom(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) return null;
        return tokens.get(authorization.substring(7));
    }

    @Override
    public User user(String email) {
        try (Connection connection = connection(); var statement = connection.prepareStatement("SELECT email,password_hash,full_name,phone FROM users WHERE email=?")) {
            statement.setString(1, normalize(email));
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new User(result.getString(1), result.getString(2), result.getString(3), result.getString(4)) : null;
            }
        } catch (SQLException error) {
            throw databaseError(error);
        }
    }

    @Override
    public synchronized Trip addTrip(String owner, boolean shared, JsonNode request, JsonNode route) {
        Trip trip = new Trip(UUID.randomUUID().toString(), normalize(owner), shared, request, route);
        return addTrip(owner, trip.name(), shared, request, route);
    }

    @Override
    public synchronized Trip addTrip(String owner, String name, boolean shared, JsonNode request, JsonNode route) {
        String tripName = name == null || name.isBlank() ? "Viaje sin nombre" : name.trim();
        JsonNode normalizedRequest = ensureParticipantIds(request);
        Trip trip = new Trip(UUID.randomUUID().toString(), normalize(owner), tripName, shared, normalizedRequest, route);
        try {
            execute("INSERT INTO trips(id,owner_email,name,shared,request_json,route_json) VALUES (?,?,?,?,?,?)", trip.id(), trip.owner(), trip.name(), trip.shared(), mapper.writeValueAsString(trip.request()), mapper.writeValueAsString(trip.route()));
            syncParticipants(trip);
            return trip;
        } catch (Exception error) {
            throw databaseError(error);
        }
    }

    @Override
    public synchronized Trip addPendingTrip(String email, String name, boolean shared, JsonNode request, JsonNode route) {
        String tripName = name == null || name.isBlank() ? "Viaje sin nombre" : name.trim();
        JsonNode normalizedRequest = ensureParticipantIds(request);
        Trip trip = new Trip(UUID.randomUUID().toString(), "pending:" + normalize(email), tripName, shared, normalizedRequest, route);
        try {
            execute("INSERT INTO pending_trips(id,owner_email,name,shared,request_json,route_json) VALUES (?,?,?,?,?,?)", trip.id(), normalize(email), trip.name(), trip.shared(), mapper.writeValueAsString(trip.request()), mapper.writeValueAsString(trip.route()));
            return trip;
        } catch (Exception error) { throw databaseError(error); }
    }

    @Override
    protected synchronized void claimPendingTrips(String email) {
        String normalized = normalize(email);
        try (Connection connection = connection(); var statement = connection.prepareStatement("SELECT id,name,shared,request_json,route_json FROM pending_trips WHERE owner_email=?")) {
            statement.setString(1, normalized);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    Trip trip = new Trip(rows.getString(1), normalized, rows.getString(2), rows.getBoolean(3), mapper.readTree(rows.getString(4)), mapper.readTree(rows.getString(5)));
                    execute("INSERT INTO trips(id,owner_email,name,shared,request_json,route_json) VALUES (?,?,?,?,?,?)", trip.id(), normalized, trip.name(), trip.shared(), mapper.writeValueAsString(trip.request()), mapper.writeValueAsString(trip.route()));
                    syncParticipants(trip);
                    execute("DELETE FROM pending_trips WHERE id=?", trip.id());
                }
            }
        } catch (Exception error) { throw databaseError(error); }
    }

    @Override
    public synchronized Trip updateTrip(String owner, String id, String name, boolean shared, JsonNode request, JsonNode route) {
        Trip current = findTrip(owner, id);
        if (current == null) return null;
        String tripName = name == null || name.isBlank() ? current.name() : name.trim();
        JsonNode nextRequest = request == null ? current.request() : ensureParticipantIds(request);
        JsonNode nextRoute = route == null ? current.route() : route;
        if (nextRequest != null && nextRequest.isObject()) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) nextRequest).put("routeStale",
                !nextRequest.equals(current.request()) && java.util.Objects.equals(nextRoute, current.route()));
        }
        try {
            execute("UPDATE trips SET name=?,shared=?,request_json=?,route_json=? WHERE id=? AND owner_email=?", tripName, shared, mapper.writeValueAsString(nextRequest), mapper.writeValueAsString(nextRoute), id, normalize(owner));
            Trip updated = new Trip(id, normalize(owner), tripName, shared, nextRequest, nextRoute);
            syncParticipants(updated);
            return updated;
        } catch (Exception error) { throw databaseError(error); }
    }

    @Override
    public Trip visibleTrip(String email, String id) {
        return tripsFor(email).stream().filter(trip -> trip.id().equals(id)).findFirst().orElse(null);
    }

    @Override
    public synchronized Trip addParticipant(String owner, String id, JsonNode participant) {
        Trip current = findTrip(owner, id);
        if (current == null) return null;
        com.fasterxml.jackson.databind.node.ObjectNode request = current.request() != null && current.request().isObject() ? ((com.fasterxml.jackson.databind.node.ObjectNode) current.request()).deepCopy() : mapper.createObjectNode();
        var passengers = request.withArray("passengerConstraints");
        var next = participant != null && participant.isObject() ? ((com.fasterxml.jackson.databind.node.ObjectNode) participant).deepCopy() : mapper.createObjectNode();
        if (!next.hasNonNull("participantId")) next.put("participantId", UUID.randomUUID().toString());
        passengers.add(next);
        return updateTrip(owner, id, current.name(), current.shared(), request, current.route());
    }

    @Override
    public synchronized Trip updateParticipant(String owner, String id, String participantId, JsonNode participant) {
        Trip current = findTrip(owner, id);
        if (current == null) return null;
        com.fasterxml.jackson.databind.node.ObjectNode request = current.request() != null && current.request().isObject() ? ((com.fasterxml.jackson.databind.node.ObjectNode) current.request()).deepCopy() : mapper.createObjectNode();
        var passengers = request.withArray("passengerConstraints");
        for (int i = 0; i < passengers.size(); i++) if (participantId.equals(passengers.get(i).path("participantId").asText())) {
            var next = participant != null && participant.isObject() ? ((com.fasterxml.jackson.databind.node.ObjectNode) participant).deepCopy() : mapper.createObjectNode();
            next.put("participantId", participantId); passengers.set(i, next);
            return updateTrip(owner, id, current.name(), current.shared(), request, current.route());
        }
        return null;
    }

    @Override
    public synchronized Trip updateParticipantForAccount(String account, String participantId, JsonNode participant) {
        try (Connection connection = connection(); var statement = connection.prepareStatement(
            "SELECT trip_id FROM participants WHERE id=? AND account_email=? AND invitation_status='ACCEPTED'")) {
            statement.setString(1, participantId); statement.setString(2, normalize(account));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String tripId = rows.getString(1);
                try (var ownerStatement = connection.prepareStatement("SELECT owner_email FROM trips WHERE id=?")) {
                    ownerStatement.setString(1, tripId);
                    try (var ownerRows = ownerStatement.executeQuery()) {
                        if (!ownerRows.next()) return null;
                        return updateParticipant(ownerRows.getString(1), tripId, participantId, participant);
                    }
                }
            }
        } catch (SQLException error) { throw databaseError(error); }
    }

    @Override
    public synchronized Trip updateInvitationStatus(String email, String participantId, String status) {
        try (Connection connection = connection(); var statement = connection.prepareStatement(
            "SELECT trip_id FROM participants WHERE id=? AND account_email=?")) {
            statement.setString(1, participantId); statement.setString(2, normalize(email));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String tripId = rows.getString(1);
                execute("UPDATE participants SET invitation_status=? WHERE id=?", status, participantId);
                try (var tripStatement = connection.prepareStatement("SELECT owner_email FROM trips WHERE id=?")) {
                    tripStatement.setString(1, tripId);
                    try (var tripRows = tripStatement.executeQuery()) {
                        if (!tripRows.next()) return null;
                        String owner = tripRows.getString(1);
                        Trip current = findTrip(owner, tripId);
                        if (current == null || current.request() == null || !current.request().isObject()) return null;
                        var request = current.request().deepCopy();
                        var passengers = request.withArray("passengerConstraints");
                        for (int i = 0; i < passengers.size(); i++) if (participantId.equals(passengers.get(i).path("participantId").asText())) {
                            ((com.fasterxml.jackson.databind.node.ObjectNode) passengers.get(i)).put("invitationStatus", status);
                        }
                        return updateTrip(owner, tripId, current.name(), current.shared(), request, current.route());
                    }
                }
            }
        } catch (SQLException error) { throw databaseError(error); }
    }

    @Override
    public List<JsonNode> invitationsFor(String email) {
        List<JsonNode> result = new ArrayList<>();
        try (Connection connection = connection(); var statement = connection.prepareStatement(
            "SELECT p.trip_id,t.name,p.id,p.alias FROM participants p JOIN trips t ON t.id=p.trip_id WHERE p.account_email=? AND p.invitation_status='PENDING'")) {
            statement.setString(1, normalize(email));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    var invitation = mapper.createObjectNode();
                    invitation.put("tripId", rows.getString(1)); invitation.put("tripName", rows.getString(2));
                    invitation.put("participantId", rows.getString(3)); invitation.put("alias", rows.getString(4));
                    result.add(invitation);
                }
            }
            return result;
        } catch (SQLException error) { throw databaseError(error); }
    }

    @Override
    public List<Trip> tripsFor(String email) {
        List<Trip> result = new ArrayList<>();
        try (Connection connection = connection(); var statement = connection.prepareStatement("SELECT id,owner_email,name,shared,request_json,route_json FROM trips WHERE owner_email=? OR (shared=TRUE AND EXISTS (SELECT 1 FROM participants p WHERE p.trip_id=trips.id AND p.account_email=? AND p.invitation_status='ACCEPTED')) ORDER BY created_at DESC")) {
            statement.setString(1, normalize(email));
            statement.setString(2, normalize(email));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(new Trip(rows.getString(1), rows.getString(2), rows.getString(3), rows.getBoolean(4), mapper.readTree(rows.getString(5)), mapper.readTree(rows.getString(6))));
            }
            return result;
        } catch (Exception error) {
            throw databaseError(error);
        }
    }

    @Override
    public synchronized boolean removeTrip(String owner, String id) {
        try (Connection connection = connection(); var statement = connection.prepareStatement("DELETE FROM trips WHERE id=? AND owner_email=?")) {
            statement.setString(1, id); statement.setString(2, normalize(owner));
            return statement.executeUpdate() == 1;
        } catch (SQLException error) {
            throw databaseError(error);
        }
    }

    private Trip findTrip(String owner, String id) {
        try (Connection connection = connection(); var statement = connection.prepareStatement("SELECT id,owner_email,name,shared,request_json,route_json FROM trips WHERE id=? AND owner_email=?")) {
            statement.setString(1, id); statement.setString(2, normalize(owner));
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? new Trip(rows.getString(1), rows.getString(2), rows.getString(3), rows.getBoolean(4), mapper.readTree(rows.getString(5)), mapper.readTree(rows.getString(6))) : null;
            }
        } catch (Exception error) { throw databaseError(error); }
    }

    private void syncParticipants(Trip trip) throws SQLException {
        try (Connection connection = connection()) {
            try (var delete = connection.prepareStatement("DELETE FROM participants WHERE trip_id=?")) {
                delete.setString(1, trip.id()); delete.executeUpdate();
            }
            JsonNode passengers = trip.request() == null ? null : trip.request().path("passengerConstraints");
            if (passengers != null && passengers.isArray()) for (JsonNode passenger : passengers) {
                String participantId = passenger.path("participantId").asText(UUID.randomUUID().toString());
                String alias = passenger.path("alias").asText(passenger.path("id").asText("Pasajero"));
                String email = passenger.path("email").asText("");
                String modes = passenger.path("allowedModes").toString();
                String role = passenger.path("role").asText("PARTICIPANT");
                String invitationStatus = passenger.path("invitationStatus").asText("ACCEPTED");
                try (var insert = connection.prepareStatement("INSERT INTO participants(id,trip_id,account_email,alias,role,invitation_status,allowed_modes) VALUES (?,?,?,?,?,?,?)")) {
                    insert.setString(1, participantId); insert.setString(2, trip.id()); insert.setString(3, email.isBlank() ? null : normalize(email));
                    insert.setString(4, alias); insert.setString(5, role); insert.setString(6, invitationStatus); insert.setString(7, modes); insert.executeUpdate();
                }
                addRestriction(connection, participantId, "VEHICLE", passenger.path("vehicleRequired").asBoolean(false));
                addRestriction(connection, participantId, "MAX_CONNECTIONS", passenger.path("maxConnections"));
                addRestriction(connection, participantId, "MAX_ARRIVAL_DIFFERENCE", passenger.path("maxArrivalDifferenceMinutes"));
                addRestriction(connection, participantId, "PREFERRED_MODE", passenger.path("preferredMode"));
                addRestriction(connection, participantId, "STAY_TOLERANCE", passenger.path("stayToleranceNights"));
            }
            syncItinerary(connection, trip);
        }
    }

    private JsonNode ensureParticipantIds(JsonNode request) {
        if (request == null || !request.isObject()) return request;
        var copy = request.deepCopy();
        var passengers = copy.withArray("passengerConstraints");
        for (JsonNode passenger : passengers) {
            if (passenger.isObject() && !passenger.hasNonNull("participantId")) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) passenger).put("participantId", UUID.randomUUID().toString());
            }
        }
        return copy;
    }

    private void syncItinerary(Connection connection, Trip trip) throws SQLException {
        JsonNode route = trip.route();
        try (var delete = connection.prepareStatement("DELETE FROM itineraries WHERE trip_id=?")) {
            delete.setString(1, trip.id()); delete.executeUpdate();
        }
        if (route == null || !route.path("legs").isArray()) return;
        String itineraryId = UUID.randomUUID().toString();
        try (var insert = connection.prepareStatement("INSERT INTO itineraries(id,trip_id,status,score,transport_minutes,waiting_minutes) VALUES (?,?,?,?,?,0)")) {
            insert.setString(1, itineraryId); insert.setString(2, trip.id()); insert.setString(3, "SELECTED");
            insert.setLong(4, route.path("score").asLong()); insert.setLong(5, route.path("transportMinutes").asLong()); insert.executeUpdate();
        }
        int order = 0;
        for (JsonNode service : route.path("legs")) {
            String serviceId = service.path("id").asText("");
            if (serviceId.isBlank()) continue;
            try (var insertService = connection.prepareStatement("INSERT IGNORE INTO transport_services(id,origin_island,destination_island,origin_terminal,destination_terminal,mode,departure,arrival,operator_name) VALUES (?,?,?,?,?,?,?,?,?)")) {
                insertService.setString(1, serviceId); insertService.setString(2, service.path("origin").asText()); insertService.setString(3, service.path("destination").asText());
                insertService.setString(4, service.path("departureTerminal").asText()); insertService.setString(5, service.path("arrivalTerminal").asText()); insertService.setString(6, service.path("mode").asText());
                insertService.setString(7, service.path("departure").asText()); insertService.setString(8, service.path("arrival").asText()); insertService.setString(9, service.path("operator").asText()); insertService.executeUpdate();
            }
            try (var insertLeg = connection.prepareStatement("INSERT INTO itinerary_legs(id,itinerary_id,service_id,leg_order) VALUES (?,?,?,?)")) {
                insertLeg.setString(1, UUID.randomUUID().toString()); insertLeg.setString(2, itineraryId); insertLeg.setString(3, serviceId); insertLeg.setInt(4, order++); insertLeg.executeUpdate();
            }
        }
    }

    private void addRestriction(Connection connection, String participantId, String type, JsonNode value) throws SQLException {
        if (value == null || value.isMissingNode() || value.isNull() || value.asText().isBlank()) return;
        addRestriction(connection, participantId, type, value.asText());
    }

    private void addRestriction(Connection connection, String participantId, String type, boolean value) throws SQLException {
        if (!value) return;
        addRestriction(connection, participantId, type, "true");
    }

    private void addRestriction(Connection connection, String participantId, String type, String value) throws SQLException {
        try (var insert = connection.prepareStatement("INSERT INTO restrictions(id,participant_id,type,value,mandatory) VALUES (?,?,?,?,TRUE)")) {
            insert.setString(1, UUID.randomUUID().toString()); insert.setString(2, participantId); insert.setString(3, type); insert.setString(4, value); insert.executeUpdate();
        }
    }

    private void execute(String sql, Object... values) {
        try (Connection connection = connection(); var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.executeUpdate();
        } catch (SQLException error) { throw databaseError(error); }
    }

    private Connection connection() throws SQLException { return DriverManager.getConnection(url, username, password); }
    private IllegalStateException databaseError(Exception error) { return new IllegalStateException("No se pudo acceder a MySQL.", error); }
    private String normalize(String email) { return email == null ? "" : email.trim().toLowerCase(); }
    private byte[] randomBytes(int n) { byte[] bytes = new byte[n]; random.nextBytes(bytes); return bytes; }
    private String randomToken() { return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32)); }

    private String hash(String value) {
        try {
            byte[] salt = randomBytes(16); int iterations = 120_000;
            KeySpec spec = new PBEKeySpec(value.toCharArray(), salt, iterations, 256);
            byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return "pbkdf2$" + iterations + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(derived);
        } catch (Exception error) { throw new IllegalStateException(error); }
    }

    private boolean matches(String stored, String value) {
        try {
            if (stored == null) return false;
            if (!stored.startsWith("pbkdf2$")) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                return MessageDigest.isEqual(Base64.getEncoder().encode(md.digest(value.getBytes(StandardCharsets.UTF_8))), stored.getBytes(StandardCharsets.UTF_8));
            }
            String[] parts = stored.split("\\$"); int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]); byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(value.toCharArray(), salt, iterations, expected.length * 8)).getEncoded();
            return MessageDigest.isEqual(actual, expected);
        } catch (Exception error) { return false; }
    }
}
