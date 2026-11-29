package cn.tongxi;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PortableTest {
    @Test void installationIdentityIsStableAndIsolated() throws Exception {
        Config first=new ApiSettingsTest().isolated();
        Config second=new ApiSettingsTest().isolated();
        assertEquals(first.instanceId(),first.instanceId());
        assertNotEquals(first.instanceId(),second.instanceId());
    }
    @Test void disabledLocalRuntimeDoesNotBlockDemoOrCloudConfiguration() throws Exception {
        Config config=new ApiSettingsTest().isolated();
        config.values.put("LOCAL_DISABLED_REASON","CPU lacks AVX2");
        try(var local=new LocalModel(config)) {
            var model=new ModelClient(config);model.local=local;
            config.values.put("LLM_MODE","local");
            model.settings.save(Json.obj("mode","local"));
            assertFalse(local.ready());
            assertTrue(assertThrows(ModelClient.GenerationException.class,model::requireReady).getMessage().contains("AVX2"));
            LlmKeys.set(LlmKeys.parse("","","","demo"));
            assertDoesNotThrow(model::requireReady);
            LlmKeys.set(LlmKeys.parse("test-key","https://example.com","model","ai"));
            assertTrue(model.enabled());
        } finally {LlmKeys.clear();}
    }
}
