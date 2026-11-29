package cn.tongxi;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpServletRequest;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static cn.tongxi.Json.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiSettingsTest {
    Config isolated() throws Exception {
        String previous=System.getProperty("tongxi.home");
        try{System.setProperty("tongxi.home",Files.createTempDirectory("tongxi-api-test-").toString());Config c=new Config();c.values.clear();return c;}
        finally{if(previous==null)System.clearProperty("tongxi.home");else System.setProperty("tongxi.home",previous);}
    }
    /** A remote caller must not be able to aim the instance-level model URL at the VPC. */
    @Test void remoteSaveRejectsInternalHosts() throws Exception {
        Config c=isolated();
        var settings=new ApiSettings(c);
        for(String base:new String[]{"https://192.168.0.199","https://10.0.0.5","https://127.0.0.1","https://localhost","https://169.254.169.254"}){
            var ex=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    ()->settings.save(obj("api_key","k","base_url",base),true),base);
            assertEquals(400,ex.getStatusCode().value());
        }
        // The same address is still fine for a local desktop user pointing at their own machine.
        assertNotNull(settings.save(obj("api_key","k","base_url","http://localhost:11434/v1"),false));
    }

    @Test void defaultStrictModePersistenceReplacementAndClear() throws Exception {
        Config c=isolated();c.values.put("LLM_API_KEY","legacy-key");var settings=new ApiSettings(c);
        assertEquals("ai",settings.snapshot().mode());assertEquals("https://api.deepseek.com",settings.snapshot().baseUrl());
        var view=settings.save(obj("api_key","first-private-key","model","deepseek-chat"));
        assertTrue(flag(view,"has_key"));assertFalse(write(view).contains("first-private-key"));assertFalse(view.containsKey("api_key"));
        assertEquals("first-private-key",new ApiSettings(c).snapshot().key());
        settings.save(obj("api_key",""));assertEquals("first-private-key",settings.snapshot().key());
        settings.save(obj("api_key","second-private-key"));assertEquals("second-private-key",new ApiSettings(c).snapshot().key());
        settings.save(obj("clear_key",true));assertEquals("",new ApiSettings(c).snapshot().key());
        assertFalse(settings.snapshot().ready());
    }
    @Test void settingsValidationAndExplicitDemo() throws Exception {
        var settings=new ApiSettings(isolated());
        for(String endpoint:List.of("http://public.example","https://example.com/chat/completions","https://user:pass@example.com","https://example.com?key=secret","bad"))
            assertThrows(org.springframework.web.server.ResponseStatusException.class,()->settings.save(obj("base_url",endpoint)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->settings.save(obj("api_key","a\nb")));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->settings.save(obj("timeout",999)));
        settings.save(obj("api_key","original-key"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->settings.save(obj("base_url","https://another.example")));
        assertEquals("https://api.deepseek.com",settings.snapshot().baseUrl());
        settings.save(obj("base_url","https://another.example","api_key","another-key"));
        settings.save(obj("base_url","https://api.deepseek.com","clear_key",true));
        settings.save(obj("mode","demo"));var catalog=new Catalog();var model=new ModelClient(settings);
        assertEquals("template",model.speak(catalog.agents.get(0),"push",catalog.topics.get(0),"错峰","",List.of(),List.of()).get("source"));
        settings.save(obj("mode","ai"));
        assertThrows(ModelClient.GenerationException.class,()->model.speak(catalog.agents.get(0),"push",catalog.topics.get(0),"错峰","",List.of(),List.of()));
    }
    @Test void sameOriginAndLoopbackGuard() {
        var r=new MockHttpServletRequest();r.setRemoteAddr("127.0.0.1");r.setServerName("localhost");r.setServerPort(8000);r.setScheme("http");
        assertDoesNotThrow(()->SettingsController.guard(r,false));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->SettingsController.guard(r,true));
        r.addHeader("X-Tongxi-Settings","1");r.addHeader("Origin","http://localhost:8000");assertDoesNotThrow(()->SettingsController.guard(r,true));
        r.removeHeader("Origin");r.addHeader("Origin","https://evil.example");assertThrows(org.springframework.web.server.ResponseStatusException.class,()->SettingsController.guard(r,true));
        r.removeHeader("Origin");r.setRemoteAddr("10.0.0.2");assertThrows(org.springframework.web.server.ResponseStatusException.class,()->SettingsController.guard(r,false));
        r.setRemoteAddr("127.0.0.1");r.setServerName("evil.example");assertThrows(org.springframework.web.server.ResponseStatusException.class,()->SettingsController.guard(r,false));
    }
    @Test void hotKeyReplacementAndFailurePreservesUserAndSuccessfulAi() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicReference<String> auth=new AtomicReference<>();AtomicInteger calls=new AtomicInteger();AtomicInteger failAt=new AtomicInteger(-1);
        server.createContext("/v1/chat/completions",exchange->{
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            var payload=read(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            assertFalse(payload.containsKey("thinking")); // No vendor-specific parameters for compatible providers.
            assertFalse(write(payload).contains("我建议先明确目标，再拆成三块"));
            int number=calls.incrementAndGet(),status=number==failAt.get()?401:200;
            byte[] bytes=(status==200?write(obj("choices",List.of(obj("message",obj("content","这段内容由模拟AI实时产生，建议错峰并明确责任人，编号"+number+"。"))))):"invalid key").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        try {
            var c=isolated();var settings=new ApiSettings(c);settings.save(obj("base_url","http://127.0.0.1:"+server.getAddress().getPort()+"/v1","api_key","first-key"));
            var model=new ModelClient(settings);var catalog=new Catalog();
            try(var holder=new StoreHolder(new Storage(c))) {
                var service=new SessionService(c,catalog,holder.store,model);
                var start=service.start(obj("topic_id","canteen"));String sid=str(start,"session_id");
                assertEquals("Bearer first-key",auth.get());assertEquals("llm",map(list(start.get("turns")).get(1)).get("source"));
                settings.save(obj("api_key","second-key"));
                failAt.set(calls.get()+2); // First AI succeeds, second fails: retain both user and first AI.
                var result=service.command(sid,"say",obj("text","陈默，你怎么看错峰的执行成本？"));
                assertEquals("Bearer second-key",auth.get());assertNotNull(result.get("generation_error"));assertEquals(1,list(result.get("ai")).size());
                var stored=holder.store.load(sid);assertEquals(1,Json.<Map<String,Object>>list(stored.get("turns")).stream().filter(t->"user".equals(t.get("speaker"))).count());
                assertEquals(0,Json.<Map<String,Object>>list(stored.get("turns")).stream().filter(t->"template".equals(t.get("source"))&&catalog.isAgent(t.get("speaker"))).count());
                var continued=service.command(sid,"pass",Map.of());assertNull(continued.get("generation_error"));assertEquals(2,list(continued.get("ai")).size());
                failAt.set(calls.get()+1);
                assertThrows(ModelClient.GenerationException.class,()->service.start(obj("topic_id","library")));
            }
        }finally{server.stop(0);}
    }
    static class StoreHolder implements AutoCloseable {final Storage store;StoreHolder(Storage s){store=s;}public void close(){store.close();}}
}
