package com.timelapse.backend.service.ai.analysis;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.web.server.ResponseStatusException;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.types.RepositoryVisibility;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "AI_TEST_DATABASE_URL", matches = ".+")
class AiConsentPersistenceTest {
    @Test void migrationAndRepositoryConsentPersistAcrossServiceInstances() throws Exception {
        String schema = "consent_test_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(System.getenv("AI_TEST_DATABASE_URL"),
                System.getenv().getOrDefault("AI_TEST_DATABASE_USER", System.getProperty("user.name")), "");
        try (var connection = source.getConnection()) {
            connection.createStatement().execute("CREATE SCHEMA " + schema);
            try {
                connection.createStatement().execute("SET search_path TO " + schema);
                for (String file : java.util.List.of("V1__create_repositories.sql", "V17__private_repository_ai_consent.sql"))
                    ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/" + file));
                var jdbc = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                UUID key = UUID.randomUUID();
                jdbc.update("INSERT INTO repositories(repo_key,name,remote_url,local_git_directory,created_at,updated_at) VALUES (?,'test','test','/tmp/test',now(),now())", key);
                var repository = mock(RepositoryEntity.class);
                when(repository.getId()).thenReturn(1L);
                when(repository.getVisibility()).thenReturn(RepositoryVisibility.PRIVATE);
                var repositories = mock(RepositoryJpaRepository.class);
                when(repositories.findByRepoKey(key)).thenReturn(Optional.of(repository));
                when(repositories.findById(1L)).thenReturn(Optional.of(repository));
                var provider = mock(LlmProvider.class);
                when(provider.provider()).thenReturn("gemini");
                var first = new AiConsentService(repositories, jdbc, provider);
                var second = new AiConsentService(repositories, jdbc, provider);
                assertFalse(first.status(key).allowed());
                first.update(key, new AiConsentService.Update(true, AiConsentService.NOTICE_VERSION));
                assertTrue(second.status(key).allowed());
                second.requireAllowed(1L);
                assertTrue(jdbc.queryForObject("SELECT accepted_at IS NOT NULL FROM ai_repository_consent", Boolean.class));
                second.update(key, new AiConsentService.Update(false, null));
                assertFalse(first.status(key).allowed());
                assertThrows(ResponseStatusException.class, () -> first.requireAllowed(1L));
                first.update(key, new AiConsentService.Update(true, AiConsentService.NOTICE_VERSION));
                jdbc.update("UPDATE ai_repository_consent SET notice_version='old-notice'");
                assertFalse(second.status(key).allowed());
                jdbc.update("UPDATE ai_repository_consent SET notice_version=?,provider='different-provider'", AiConsentService.NOTICE_VERSION);
                assertFalse(first.status(key).allowed());
            } finally { connection.createStatement().execute("DROP SCHEMA " + schema + " CASCADE"); }
        }
    }
}
