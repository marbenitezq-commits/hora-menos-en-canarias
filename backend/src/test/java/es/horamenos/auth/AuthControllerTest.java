package es.horamenos.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app.persistence=file",
    "app.google.client-id=",
    "transport.catalog.gtfs-url=",
    "transport.catalog.csv=classpath:test-services.csv",
    "transport.catalog.source=Pruebas automatizadas",
    "transport.catalog.flights-csv="
})
@AutoConfigureMockMvc
class AuthControllerTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PrivateDataStore store;

    @Test
    void registroInicioSesionYGuardadoDeViaje() throws Exception {
        String email = "test-" + UUID.randomUUID() + "@example.com";
        String password = "secret-123";
        mvc.perform(post("/api/auth/register")
                .contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(new AuthController.Credentials(email, password, "Mar Pruebas", "600000000"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.message").value("Cuenta creada correctamente. Ya puedes iniciar sesión."));

        String login = mvc.perform(post("/api/auth/login")
                .contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(new AuthController.Credentials(email, password, null, null))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value(email))
            .andReturn().getResponse().getContentAsString();
        String auth = json.readTree(login).path("token").asText();

        String trip = json.writeValueAsString(new AuthController.TripRequest("Viaje de prueba", false,
            json.readTree("{\"origin\":\"TENERIFE\",\"destination\":\"GRAN_CANARIA\"}"), null));
        mvc.perform(post("/api/trips").header("Authorization", "Bearer " + auth)
                .contentType(APPLICATION_JSON).content(trip))
            .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Viaje de prueba"));

        mvc.perform(get("/api/trips").header("Authorization", "Bearer " + auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.owner == '" + email + "')]").isNotEmpty());
    }

    @Test
    void permiteIniciarSesionInmediatamenteTrasElRegistro() throws Exception {
        String email = "pending-" + UUID.randomUUID() + "@example.com";
        mvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(new AuthController.Credentials(email, "secret-123", "Usuario Pendiente", ""))))
            .andExpect(status().isOk());
        mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(new AuthController.Credentials(email, "secret-123", null, null))))
            .andExpect(status().isOk());
    }

    @Test
    void recuperaLaContrasenaCuandoGoogleConfirmaElCorreo() throws Exception {
        String email = "olvido-" + UUID.randomUUID() + "@example.com";
        store.register(email, "antigua-123", "Mar Pruebas", "");
        String sesionAnterior = store.token(store.user(email));
        var controller = new AuthController(store, json, null, "cliente-de-prueba") {
            @Override protected GoogleIdentity verifyGoogle(String idToken) { return new GoogleIdentity(email, ""); }
        };

        controller.resetPassword(new AuthController.GooglePasswordReset("credencial", "nueva-456"));

        assertThat(store.authenticate(email, "antigua-123")).isNull();
        assertThat(store.authenticate(email, "nueva-456")).isNotNull();
        assertThat(store.emailFrom("Bearer " + sesionAnterior)).isNull();
    }

    @Test
    void noRecuperaLaContrasenaSiGoogleNoEstaConfigurado() throws Exception {
        mvc.perform(post("/api/auth/google/password").contentType(APPLICATION_JSON)
                .content("{\"idToken\":\"x\",\"newPassword\":\"nueva-456\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void asignaIdentificadorAlParticipanteInvitado() throws Exception {
        String email = "grupo-" + UUID.randomUUID() + "@example.com";
        store.register(email, "secret-123", "Mar Pruebas", "");
        String auth = "Bearer " + store.token(store.user(email));
        var trip = store.addTrip(email, "Viaje", false, json.readTree("{\"origin\":\"TENERIFE\"}"), null);

        mvc.perform(post("/api/trips/" + trip.id() + "/participants").header("Authorization", auth)
                .contentType(APPLICATION_JSON).content("{\"alias\":\"Lucía\",\"allowedModes\":[\"FERRY\"]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.request.passengerConstraints[0].id").value(org.hamcrest.Matchers.startsWith("Lucía::")));
    }

    @Test
    void noPermiteGuardarViajeSinSesion() throws Exception {
        String trip = json.writeValueAsString(new AuthController.TripRequest("Viaje sin sesión", false,
            json.readTree("{\"origin\":\"TENERIFE\",\"destination\":\"GRAN_CANARIA\"}"), null));
        mvc.perform(post("/api/trips/anonymous").contentType(APPLICATION_JSON).content(trip))
            .andExpect(status().isUnauthorized());
    }
}
