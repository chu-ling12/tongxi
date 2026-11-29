package cn.tongxi;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static cn.tongxi.Json.*;
import static org.junit.jupiter.api.Assertions.*;

class CustomTopicTest {
    Config isolated() throws Exception {
        String previous=System.getProperty("tongxi.home");
        try {System.setProperty("tongxi.home",Files.createTempDirectory("tongxi-custom-").toString());var c=new Config();c.values.clear();c.values.put("LLM_MODE","demo");return c;}
        finally {if(previous==null)System.clearProperty("tongxi.home");else System.setProperty("tongxi.home",previous);}
    }
    @Test void minimalDefaultsAndValidation() throws Exception {
        var catalog=new Catalog();var topic=CustomTopic.create(obj("title","校园AI教学"),catalog);
        assertTrue(flag(topic,"custom"));assertEquals(16,topic.get("total_rounds"));assertEquals(20,topic.get("minutes"));
        assertEquals("sprinter",topic.get("first_speaker"));assertFalse(str(topic,"task").isBlank());assertFalse(list(topic.get("key_points")).isEmpty());
        for(var invalid:List.of(obj("title",""),obj("title",42),obj("title","x".repeat(121)),obj("title","t","brief",List.of()),
                obj("title","t","total_rounds",3),obj("title","t","total_rounds",41),obj("title","t","total_rounds",8.5),obj("title","t","total_rounds","8"),
                obj("title","t","minutes",121),obj("title","t","minutes",0),obj("title","t","first_speaker","bad"),
                obj("title","t","key_points","a,b"),obj("title","t","key_points",List.of(12)),obj("title","t","initial_context","x".repeat(2001))))
            assertThrows(ResponseStatusException.class,()->CustomTopic.create(invalid,catalog),write(invalid));
        var unique=CustomTopic.create(obj("title","t","key_points",List.of("预算","预算")),catalog);
        assertEquals(List.of("预算"),unique.get("key_points"));assertEquals(6,catalog.topics.size());
    }
    @Test void snapshotSurvivesReloadAndCompletesWithConfiguredParameters() throws Exception {
        var config=isolated();var catalog=new Catalog();String sid,id;
        try(var holder=new ApiSettingsTest.StoreHolder(new Storage(config))) {
            var service=new SessionService(config,catalog,holder.store,new ModelClient(config));
            var first=service.start(obj("custom_topic",obj("title","社区共享书屋","brief","闲置活动室需要改造","task","形成试点方案", "initial_context","预算10万元，500位居民", "minutes",10,"total_rounds",4,"first_speaker","silent","player","小王","key_points",List.of("书屋","预算"))));
            sid=str(first,"session_id");id=str(map(first.get("topic")),"id");
            assertEquals("silent",map(list(first.get("turns")).get(1)).get("speaker"));assertTrue(str(first,"opening").contains("预算10万元"));
            assertEquals(4,map(first.get("state")).get("total_rounds"));
            var other=service.start(obj("custom_topic",obj("title","另一个话题")));
            assertNotEquals(id,map(other.get("topic")).get("id"));assertEquals(6,catalog.topics.size());
        }
        try(var holder=new ApiSettingsTest.StoreHolder(new Storage(config))) {
            var service=new SessionService(config,catalog,holder.store,new ModelClient(config));
            var loaded=service.command(sid,"get",Map.of());assertEquals("社区共享书屋",map(loaded.get("topic")).get("title"));
            var said=service.command(sid,"say",obj("text","我建议先按预算和公平性设计书屋试点。陈默，你怎么看？"));
            assertEquals(3,map(said.get("state")).get("round"));assertFalse(flag(said,"ended"));
            var done=service.command(sid,"pass",Map.of());assertTrue(flag(done,"ended"));assertEquals(4,map(done.get("state")).get("round"));
            assertEquals("社区共享书屋",map(map(done.get("review")).get("topic")).get("title"));
            assertEquals(5,map(map(done.get("review")).get("scores")).size());assertEquals(id,holder.store.history(10).get(0).get("topic_id"));
            assertThrows(ResponseStatusException.class,()->service.start(obj("topic_id","canteen","custom_topic",obj("title","t"))));
            assertThrows(ResponseStatusException.class,()->service.start(obj("custom_topic",List.of())));
            assertThrows(ResponseStatusException.class,()->service.start(obj("custom_topic",null)));
        }
    }
    @Test void aiReceivesCustomTopicAndInitialConditionsOnEveryTurn() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var request=new AtomicReference<Map<String,Object>>();
        server.createContext("/chat/completions",exchange->{
            request.set(read(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            byte[] body=write(obj("choices",List.of(obj("message",obj("content","建议以共享书屋为试点，先明确预算分配与开放管理责任，避免后续运维无法落实。"))))).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });server.start();
        try {
            var config=isolated();config.values.put("LLM_MODE","ai");config.values.put("LLM_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort());config.values.put("LLM_API_KEY","fake-custom-key");
            var catalog=new Catalog();
            try(var holder=new ApiSettingsTest.StoreHolder(new Storage(config))) {
                var service=new SessionService(config,catalog,holder.store,new ModelClient(config));
                var start=service.start(obj("custom_topic",obj("title","社区共享书屋","initial_context","预算123456元","framework_hint","需求与运维双维度","key_points",List.of("运维责任"))));
                String payload=write(request.get());assertTrue(payload.contains("社区共享书屋"));assertTrue(payload.contains("预算123456元"));assertTrue(payload.contains("需求与运维双维度"));assertTrue(payload.contains("运维责任"));
                assertEquals("llm",map(list(start.get("turns")).get(1)).get("source"));
                service.command(str(start,"session_id"),"say",obj("text","陈默，请分析运维责任。"));
                assertTrue(write(request.get()).contains("预算123456元"));assertTrue(write(request.get()).contains("陈默，请分析运维责任"));
            }
        }finally{server.stop(0);}
    }
}
