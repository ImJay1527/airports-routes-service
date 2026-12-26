package pt.isep.sidis.airports.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WP5 API governance: docs/openapi.json, kept in the repository, must be the API the service really exposes
 * (springdoc /v3/api-docs). After an intended API change, regenerate it with
 * {@code ./mvnw test -Dtest=OpenApiContractTest -DupdateOpenApi=true} and commit it with the change.
 */
@SpringBootTest(properties = "airports.db.name=openapi_export_db")
@AutoConfigureMockMvc
class OpenApiContractTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void committedOpenApiMatchesTheLiveApi() throws Exception {
        String raw = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        ObjectMapper pretty = objectMapper.copy()
                .enable(SerializationFeature.INDENT_OUTPUT)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        JsonNode live = pretty.readTree(raw);

        Path spec = Path.of("docs", "openapi.json");
        if (Boolean.getBoolean("updateOpenApi")) {
            Files.writeString(spec, pretty.writeValueAsString(live) + System.lineSeparator(), StandardCharsets.UTF_8);
        }

        assertThat(spec).as("docs/openapi.json is missing: run with -DupdateOpenApi=true").exists();
        assertThat(pretty.readTree(Files.readString(spec, StandardCharsets.UTF_8)))
                .as("docs/openapi.json differs from the live API: regenerate it with -DupdateOpenApi=true")
                .isEqualTo(live);
        assertThat(live.path("openapi").asText()).startsWith("3.");
        assertThat(live.path("paths").has("/api/flight-routes")).isTrue();
        assertThat(live.path("paths").has("/internal/airports/{iata}")).isTrue();
    }
}
