package cn.tongxi;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static cn.tongxi.Json.*;

class LocalModeTest {
    static class FakeLocal extends LocalModel {
        List<Map<String,Object>> messages;
        boolean fail;
        FakeLocal(Config c){super(c);}
        @Override boolean ready(){return true;}
        @Override String generate(List<Map<String,Object>> value,int maximum){messages=value;if(fail)throw new ModelClient.GenerationException("测试生成失败");return "建议按预算123456元设计书屋试点，先明确开放时间与运维责任，再共同评估使用率。";}
    }
    @AfterEach void clear(){LlmKeys.clear();}
    @Test void localHeaderDropsCloudCredentialsAndOverrides() throws Exception {
        var settings=new ApiSettings(new ApiSettingsTest().isolated());
        LlmKeys.set(LlmKeys.parse("cloud-secret","https://example.com","cloud-model","local"));
        var value=LlmKeys.apply(settings.snapshot());
        assertEquals("local",value.mode());assertEquals("",value.key());assertEquals(LocalModel.NAME,value.model());assertTrue(value.models().isEmpty());assertFalse(LlmKeys.active());
        assertEquals("local",settings.save(obj("mode","local")).get("mode"));
    }
    @Test void missingLocalAssetsNeverFallBackToTemplates() throws Exception {
        Config config=new ApiSettingsTest().isolated();config.values.put("LLM_MODE","local");
        var model=new ModelClient(config);
        model.local=new LocalModel(config);
        try {
            assertFalse(model.enabled());assertThrows(ModelClient.GenerationException.class,model::requireReady);
            assertEquals(false,model.test().get("ok"));
            var catalog=new Catalog();assertThrows(ModelClient.GenerationException.class,()->model.speak(catalog.agents.get(0),"push",catalog.topics.get(0),"","",List.of(),List.of()));
        } finally {model.local.close();}
    }
    @Test void explicitCloudWithoutKeyMustNotUseLocalDefault() {
        var base=new ApiSettings.Snapshot("local","https://api.deepseek.com","cloud-model","",60,Map.of());
        LlmKeys.set(LlmKeys.parse("","","","ai"));
        var value=LlmKeys.apply(base);
        assertEquals("ai",value.mode());assertFalse(value.ready());
    }
    @Test void promptStablePrefixRetainsRoleSceneAndHistory() throws Exception {
        var catalog=new Catalog();
        var topic=CustomTopic.create(obj("title","共享书屋","initial_context","预算123456元"),catalog);
        var history=List.of(obj("name","面试官","text","开场资料"),obj("name","你","text","陈默，请分析运维"));
        var a=LocalPrompt.build(catalog.agents.get(0),"react",topic,"陈默，请分析运维",history,List.of());
        var b=LocalPrompt.build(catalog.agents.get(1),"called",topic,"陈默，请分析运维",history,List.of());
        assertEquals(a.subList(0,3),b.subList(0,3));
        assertNotEquals(a.get(3),b.get(3));
        assertTrue(write(a).contains("预算123456元"));
        assertFalse(write(a).contains("开场资料"));
        assertEquals(1,a.stream().filter(m->str(m,"content").contains("陈默，请分析运维")).count());
        assertEquals(true,a.get(2).get("trimmable"));
    }
    @Test void localConfigurationIsClamped() throws Exception {
        Config c=new ApiSettingsTest().isolated();c.values.put("LOCAL_THREADS","99");c.values.put("LOCAL_CONTEXT","1");c.values.put("LOCAL_MAX_TOKENS","9999");
        try(var local=new LocalModel(c)){assertEquals(16,local.threads);assertEquals(4096,local.context);assertEquals(256,local.maxTokens);}
    }
    @Test void customSceneMultiTurnAndFailureDoNotConsumeRound() throws Exception {
        Config config=new ApiSettingsTest().isolated();config.values.put("LLM_MODE","local");config.values.put("LLM_API_KEY","must-not-be-used");
        config.values.put("LLM_BASE_URL","http://127.0.0.1:1");
        var fake=new FakeLocal(config);var model=new ModelClient(config);model.local=fake;
        try(var holder=new ApiSettingsTest.StoreHolder(new Storage(config))) {
            var service=new SessionService(config,new Catalog(),holder.store,model);
            var first=service.start(obj("custom_topic",obj("title","社区共享书屋","initial_context","预算123456元","total_rounds",4,"key_points",List.of("书屋","运维"))));
            assertEquals("local_llm",map(list(first.get("turns")).get(1)).get("source"));
            assertTrue(write(fake.messages).contains("预算123456元"));
            String id=str(first,"session_id");
            fake.fail=true;
            var failed=service.command(id,"say",obj("text","陈默，请谈谈运维责任。"));
            assertEquals(1,map(failed.get("state")).get("round"));assertTrue(list(failed.get("ai")).isEmpty());assertNotNull(failed.get("generation_error"));
            fake.fail=false;
            var second=service.command(id,"pass",Map.of());
            assertEquals(3,map(second.get("state")).get("round"));
            for(var turn:list(second.get("ai")))assertEquals("local_llm",map(turn).get("source"));
            assertTrue(write(fake.messages).contains("陈默，请谈谈运维责任"));
            assertTrue(flag(service.command(id,"pass",Map.of()),"ended"));
            assertEquals(true,model.test().get("ok"));
        }finally{fake.close();}
    }
}
