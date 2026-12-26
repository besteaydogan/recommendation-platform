package com.besteaydogan.recoflow;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import com.besteaydogan.recoflow.common.observability.RecoFlowMetrics;
import com.besteaydogan.recoflow.messaging.model.ProductViewEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "recoflow.kafka.product-views-topic=" + RecommendationDemoTests.TOPIC,
        "spring.kafka.consumer.group-id=" + RecommendationDemoTests.CONSUMER_GROUP,
        "recoflow.producer.enabled=false",
        "recoflow.bestseller.refresh-enabled=false"
})
@Sql("/demo/recommendation-demo.sql")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecommendationDemoTests {

    static final String TOPIC = "demo-product-views";
    static final String CONSUMER_GROUP = "demo-recommendation-platform";
    private static final String USER_ID = "demo-reader";

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.9-alpine");

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private KafkaTemplate<String, ProductViewEvent> kafka;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private MeterRegistry metrics;

    @Test
    void duplicateKafkaEventProducesOneHistoryRowAndPersonalizedRecommendations() throws Exception {
        ProductViewEvent event = new ProductViewEvent(
                "ProductView",
                UUID.randomUUID(),
                USER_ID,
                new ProductViewEvent.ProductProperties("book-01"),
                new ProductViewEvent.EventContext("demo"),
                Instant.parse("2026-01-01T00:00:00Z")
        );

        RecordMetadata first = kafka.send(TOPIC, USER_ID, event).get(15, TimeUnit.SECONDS).getRecordMetadata();
        RecordMetadata duplicate = kafka.send(TOPIC, USER_ID, event).get(15, TimeUnit.SECONDS).getRecordMetadata();
        assertThat(duplicate.partition()).isEqualTo(first.partition());
        assertThat(duplicate.offset()).isEqualTo(first.offset() + 1);
        waitForConsumerCommit(duplicate);
        assertThat(metrics.counter(RecoFlowMetrics.KAFKA_CONSUMER_EVENTS).count()).isEqualTo(2);
        assertThat(metrics.counter(RecoFlowMetrics.KAFKA_DLT_MESSAGES).count()).isZero();

        long rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM product_views WHERE message_id = ?", Long.class, event.messageId());
        assertThat(rows).as("PostgreSQL rows for the duplicated message ID").isEqualTo(1);

        ResponseEntity<JsonNode> response = http.getForEntity("/users/{id}/recommendations", JsonNode.class, USER_ID);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(json.readTree("""
                {
                  "user-id": "demo-reader",
                  "products": ["book-05", "book-02", "book-01", "book-03", "book-04"],
                  "type": "personalized"
                }
                """));

        System.out.printf("%nKafka records consumed: 2 (same message ID)%nPostgreSQL rows for that message ID: %d%n",
                rows);
        System.out.printf("GET /users/%s/recommendations -> %d %s%n", USER_ID, response.getStatusCode().value(),
                response.getBody());
    }

    private void waitForConsumerCommit(RecordMetadata duplicate) {
        TopicPartition partition = new TopicPartition(duplicate.topic(), duplicate.partition());
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            // RECORD acknowledgment commits the next offset after the listener returns.
            await().atMost(Duration.ofSeconds(30))
                    .ignoreExceptionsMatching(exception -> exception instanceof ExecutionException
                            && exception.getCause() instanceof GroupIdNotFoundException)
                    .untilAsserted(() -> {
                        Map<TopicPartition, OffsetAndMetadata> offsets = admin.listConsumerGroupOffsets(CONSUMER_GROUP)
                                .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
                        assertThat(offsets).containsKey(partition);
                        assertThat(offsets.get(partition).offset()).isEqualTo(duplicate.offset() + 1);
                    });
        }
    }
}
