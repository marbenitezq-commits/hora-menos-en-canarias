package es.horamenos.planning;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransportCatalogTest {
    private final DefaultResourceLoader resources = new DefaultResourceLoader();

    @Test
    void cargaElCatalogoDePruebasYCalculaSuVigencia() throws IOException {
        var catalog = new TransportCatalog(resources, "classpath:test-services.csv", "Catálogo de pruebas");

        assertThat(catalog.services()).isNotEmpty();
        assertThat(catalog.metadata().source()).isEqualTo("Catálogo de pruebas");
        assertThat(catalog.metadata().validFrom()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(catalog.metadata().validUntil()).isEqualTo(LocalDate.of(2026, 12, 16));
    }

    @Test
    void exigeLaProcedenciaCuandoSeCargaUnCsv() {
        assertThatThrownBy(() -> new TransportCatalog(resources, "classpath:test-services.csv", ""))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("procedencia");
    }

    @Test
    void unCatalogoSinFuenteNoSeConsideraValido() {
        assertThatThrownBy(() -> new TransportCatalog(resources, "classpath:test-services.csv", " "))
            .isInstanceOf(IOException.class);
    }
}
