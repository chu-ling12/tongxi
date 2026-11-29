package cn.tongxi;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static cn.tongxi.Json.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class SettingsWebTest {
    @TestConfiguration static class IsolatedConfig {
        @Bean @Primary Config isolatedConfig() throws Exception {
            String previous=System.getProperty("tongxi.home");
            try{System.setProperty("tongxi.home",Files.createTempDirectory("tongxi-settings-web-").toString());var c=new Config();c.values.clear();return c;}
            finally{if(previous==null)System.clearProperty("tongxi.home");else System.setProperty("tongxi.home",previous);}
        }
    }
    @Autowired TestRestTemplate http;
    @Test void settingsEndpointDoesNotReturnSecretsAndAiRequiresKey() {
        var initial=http.getForEntity("/api/settings",Map.class);assertEquals(200,initial.getStatusCode().value());assertEquals("ai",initial.getBody().get("mode"));
        assertEquals(503,http.postForEntity("/api/session",obj("topic_id","canteen"),Map.class).getStatusCode().value());
        assertEquals(403,http.postForEntity("/api/settings",obj("api_key","secret-test-key"),Map.class).getStatusCode().value());
        HttpHeaders headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);headers.set("X-Tongxi-Settings","1");
        var saved=http.exchange("/api/settings",HttpMethod.POST,new HttpEntity<>(obj("api_key","secret-test-key"),headers),String.class);
        assertEquals(200,saved.getStatusCode().value());assertFalse(saved.getBody().contains("secret-test-key"));assertTrue(saved.getBody().contains("has_key"));
        assertFalse(http.getForObject("/api/health",String.class).contains("secret-test-key"));
        var cleared=http.exchange("/api/settings",HttpMethod.POST,new HttpEntity<>(obj("clear_key",true),headers),Map.class);assertEquals(false,cleared.getBody().get("has_key"));
        var tested=http.exchange("/api/settings/test",HttpMethod.POST,new HttpEntity<>(Map.of(),headers),Map.class);assertEquals("config",tested.getBody().get("stage"));
    }
}
