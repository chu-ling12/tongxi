package cn.tongxi;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static cn.tongxi.Json.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebTest {
    @TestConfiguration
    static class IsolatedConfig {
        @Bean @Primary Config isolatedConfig() throws Exception {
            Config config=new Config();
            config.values.clear();
            config.values.put("LLM_MODE","demo");
            // Tests fire requests back to back; the production throttle would reject them.
            config.values.put("RATE_LIMIT_MS","0");
            return config;
        }
    }
    static final Path TEST_HOME;
    static {
        try {TEST_HOME=Files.createTempDirectory("tongxi-java-test-");System.setProperty("tongxi.home",TEST_HOME.toString());}
        catch(Exception e){throw new ExceptionInInitializerError(e);}
    }
    @Autowired TestRestTemplate http;
    @Autowired Storage storage;
    Map<String,Object> post(String url,Object body){var response=http.postForEntity(url,body,Map.class);assertEquals(200,response.getStatusCode().value(),""+response.getBody());return response.getBody();}
    @Test void originalPageAndStaticUrls() {
        var page=http.getForEntity("/",String.class);assertEquals(200,page.getStatusCode().value());assertTrue(page.getBody().contains("同席"));
        assertEquals(200,http.getForEntity("/static/app.js",String.class).getStatusCode().value());
        assertEquals(200,http.getForEntity("/static/style.css",String.class).getStatusCode().value());
        var health=http.getForObject("/api/health",Map.class);assertEquals("java",health.get("runtime"));
        assertEquals(6,list(http.getForObject("/api/topics",Map.class).get("topics")).size());
    }
    @Test void customTopicHttpContractAndValidation() {
        var started=post("/api/session",obj("custom_topic",obj("title","自定义HTTP话题","total_rounds",4,"minutes",15,"first_speaker","analyst")));
        assertEquals("自定义HTTP话题",map(started.get("topic")).get("title"));assertEquals(4,map(started.get("state")).get("total_rounds"));
        assertEquals("analyst",map(list(started.get("turns")).get(1)).get("speaker"));
        String sid=str(started,"session_id");
        assertEquals("自定义HTTP话题",map(http.getForObject("/api/session/"+sid,Map.class).get("topic")).get("title"));
        for(var invalid:List.of(obj("custom_topic",42),obj("custom_topic",null),obj("custom_topic",obj("title","")),obj("custom_topic",obj("title","t","total_rounds",3)),obj("topic_id","canteen","custom_topic",obj("title","t"))))
            assertEquals(400,http.postForEntity("/api/session",invalid,Map.class).getStatusCode().value());
        assertEquals(6,list(http.getForObject("/api/topics",Map.class).get("topics")).size());
    }
    @Test void completeRoundTripAndPersistence() {
        var start=post("/api/session",obj("topic_id","canteen","player","迁移测试"));String base="/api/session/"+start.get("session_id");
        assertEquals(2,list(start.get("turns")).size());
        var say=post(base+"/say",obj("text","我建议按成本和公平拆成三块，试点30天。陈默，你怎么看？"));
        assertEquals("silent",map(list(say.get("ai")).get(0)).get("speaker"));assertTrue(flag(map(map(say.get("user")).get("analysis")),"has_frame"));
        Map<String,Object> result=say;
        while(!flag(result,"ended"))result=post(base+"/pass",null);
        assertEquals(16,integer(map(result.get("state")),"round"));
        var review=map(result.get("review"));assertEquals(5,map(review.get("scores")).size());assertTrue(flag(map(review.get("metrics")),"pulled_silent"));
        var repeated=post(base+"/end",null);assertEquals(write(review),write(repeated.get("review")));
        assertEquals(400,http.postForEntity(base+"/say",obj("text","继续"),Map.class).getStatusCode().value());
        storage.memory.clear();var restored=http.getForObject(base,Map.class);assertEquals("ended",map(restored.get("state")).get("status"));
        assertFalse(list(http.getForObject("/api/history",Map.class).get("items")).isEmpty());
        assertFalse(list(http.getForObject("/api/stats",Map.class).get("items")).isEmpty());
        assertEquals(403,http.getForEntity("/api/llm/test",Map.class).getStatusCode().value());
    }
    @Test void validationAndEarlyFinish() {
        assertEquals(400,http.postForEntity("/api/session",obj("topic_id","missing"),Map.class).getStatusCode().value());
        assertEquals(422,http.postForEntity("/api/session",obj(),Map.class).getStatusCode().value());
        assertEquals(404,http.getForEntity("/api/session/missing",Map.class).getStatusCode().value());
        var start=post("/api/session",obj("topic_id","library"));String base="/api/session/"+start.get("session_id");
        assertEquals(400,http.postForEntity(base+"/say",obj("text","  "),Map.class).getStatusCode().value());
        assertNotNull(post(base+"/end",null).get("review"));
    }
    @Test void expiredSessionIsNotRestored() {
        var start=post("/api/session",obj("topic_id","phone"));String sid=str(start,"session_id");
        storage.memory.clear();storage.db.update("UPDATE tx_java_state SET expires_at=0 WHERE session_id=?",sid);
        assertEquals(404,http.getForEntity("/api/session/"+sid,Map.class).getStatusCode().value());
    }
    @Test void historyEntryOpensItsReview() {
        var start=post("/api/session",obj("topic_id","canteen","player","历史测试"));String sid=str(start,"session_id");
        post("/api/session/"+sid+"/end",null);
        var detail=http.getForObject("/api/history/"+sid,Map.class);
        assertNotNull(detail.get("review"));
        assertEquals("食堂中午排队 30 分钟",map(detail.get("topic")).get("title"));
        assertFalse(flag(detail,"archived"));
        var items=list(http.getForObject("/api/history?limit=20",Map.class).get("items"));
        var row=items.stream().map(Json::map).filter(it->sid.equals(str(it,"id"))).findFirst().orElseThrow();
        assertEquals("食堂中午排队 30 分钟",row.get("topic_title"));
        assertEquals(404,http.getForEntity("/api/history/not-a-session",Map.class).getStatusCode().value());
    }
    @Test void overlongMessageIsTruncatedAndFlagged() {
        var start=post("/api/session",obj("topic_id","library"));String base="/api/session/"+start.get("session_id");
        String text="成".repeat(360);
        var said=post(base+"/say",obj("text",text));
        var user=map(said.get("user"));
        assertTrue(flag(user,"truncated"));
        assertEquals(300,chars(str(user,"text")));
        assertNotNull(said.get("ai"));
    }
    @Test void securityHeadersAreAlwaysSet() {
        var response=http.getForEntity("/",String.class);
        assertEquals("nosniff",response.getHeaders().getFirst("X-Content-Type-Options"));
        assertEquals("DENY",response.getHeaders().getFirst("X-Frame-Options"));
        assertTrue(Objects.toString(response.getHeaders().getFirst("Content-Security-Policy"),"").contains("default-src 'self'"));
        assertNotNull(response.getHeaders().getFirst("X-Trace-Id"));
    }
}
