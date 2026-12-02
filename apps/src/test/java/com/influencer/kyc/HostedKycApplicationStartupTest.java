package com.influencer.kyc;

import com.influencer.kyc.core.application.service.HostedKycService;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "KYC_TEST_POSTGRES_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/postgres")
@SpringBootTest(classes = KycApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.didit.api-key=synthetic-startup-api-key",
                "app.didit.hosted.enabled=true",
                "app.didit.hosted.environment=sandbox",
                "app.didit.hosted.application-id=synthetic-startup-app",
                "app.didit.hosted.workflow-id=synthetic-startup-workflow",
                "app.didit.hosted.webhook-secret=synthetic-startup-webhook-secret",
                "app.didit.hosted.callback-url=https://example.com/kyc/complete",
                "app.internal.secret=synthetic-startup-internal-secret",
                "app.koc.internal-secret=synthetic-startup-koc-secret",
                "spring.liquibase.enabled=true",
                "spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.xml",
                "spring.datasource.hikari.maximum-pool-size=2",
                "server.servlet.context-path=/kyc"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HostedKycApplicationStartupTest {
    private static final String SCHEMA = "kyc_boot_test_" + UUID.randomUUID().toString().replace("-", "");
    @Autowired private HostedKycProperties properties;
    @Autowired private HostedKycService service;
    @Autowired private TestRestTemplate http;
    @LocalServerPort private int port;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("KYC_TEST_POSTGRES_URL"), "kyc_e2e", "");
                var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + SCHEMA);
        }
        registry.add("spring.datasource.url", () -> System.getenv("KYC_TEST_POSTGRES_URL") + "?currentSchema=" + SCHEMA);
        registry.add("spring.datasource.username", () -> "kyc_e2e");
        registry.add("spring.datasource.password", () -> "");
    }

    @AfterAll
    static void cleanup() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("KYC_TEST_POSTGRES_URL"), "kyc_e2e", "");
                var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    @Test
    void completeApplicationStartsAndExposesHealthUnderDeployedContextPath() {
        assertThat(properties.enabled()).isTrue();
        assertThat(properties.environment()).isEqualTo("sandbox");
        assertThat(service).isNotNull();
        var health = http.getForEntity("http://127.0.0.1:" + port + "/kyc/actuator/health", String.class);
        assertThat(health.getStatusCode().value()).isEqualTo(200);
        assertThat(health.getBody()).contains("UP");
    }
}
