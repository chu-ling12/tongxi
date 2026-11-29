package cn.tongxi;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static cn.tongxi.Json.*;

class ModelClientTest {
    @Test void modelRoutingDiagnosticsAndStrictFailure() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicReference<Map<String,Object>> request=new AtomicReference<>();
        AtomicReference<String> response=new AtomicReference<>("这是一个足够长的回复，但没有指定的词。");
        server.createContext("/v1/chat/completions",exchange->{
            request.set(read(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            byte[] bytes=write(obj("choices",List.of(obj("message",obj("content",response.get()))),"usage",obj("total_tokens",20))).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });
        server.start();
        try {
            Config config=new ApiSettingsTest().isolated();
            config.values.put("LLM_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            config.values.put("LLM_MODEL_MAP","sprinter=test-sprinter");
            config.values.put("LLM_API_KEY","test-key-only");
            ModelClient model=new ModelClient(config);Catalog catalog=new Catalog();
            var line=model.speak(catalog.agents.get(0),"react",catalog.topics.get(0),"错峰","建议错峰",List.of(),List.of());
            assertEquals("llm",line.get("source"));assertEquals("",line.get("used_kw"));assertEquals("test-sprinter",request.get().get("model"));
            response.set("我们可以错峰就餐，并指定责任人跟进。");
            assertEquals("错峰",model.speak(catalog.agents.get(0),"react",catalog.topics.get(0),"错峰","",List.of(),List.of()).get("used_kw"));
            assertEquals(true,model.test().get("ok"));
            response.set("短");
            assertThrows(ModelClient.GenerationException.class,()->model.speak(catalog.agents.get(0),"react",catalog.topics.get(0),"错峰","",List.of(),List.of()));
            assertNotNull(model.lastError);
        } finally {server.stop(0);}
    }
    @Test void envFileSupportsBomAndDoesNotLeakValues() throws Exception {
        Path folder=Files.createTempDirectory("tongxi-config-test-");
        Files.writeString(folder.resolve(".env"),"\uFEFFTX_JAVA_TEST_PORT=9000\nTX_JAVA_TEST_QUOTED='value'\nTX_JAVA_TEST_EMPTY=\n");
        String previous=System.getProperty("tongxi.home");
        try {
            System.setProperty("tongxi.home",folder.toString());Config config=new Config();
            assertEquals("9000",config.get("TX_JAVA_TEST_PORT",""));assertEquals("value",config.get("TX_JAVA_TEST_QUOTED",""));assertEquals("fallback",config.get("TX_JAVA_TEST_EMPTY","fallback"));
        } finally {if(previous==null)System.clearProperty("tongxi.home");else System.setProperty("tongxi.home",previous);}
    }
}
