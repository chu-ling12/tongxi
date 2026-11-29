package cn.tongxi;

import java.util.*;
import static cn.tongxi.Json.*;

final class Catalog {
    /** The quiet participant drives several rules and several pieces of review copy. */
    static final String SILENT_ID="silent";
    final List<Map<String,Object>> topics,agents;
    final Map<String,Object> rules;
    Catalog() throws Exception {
        try(var stream=getClass().getResourceAsStream("/catalog.json")) {
            Map<String,Object> data=read(new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            topics=list(data.get("topics")); agents=list(data.get("agents")); rules=map(data.get("rules"));
        }
    }
    Map<String,Object> topic(String id) { return topics.stream().filter(t->str(t,"id").equals(id)).findFirst().orElse(null); }
    Map<String,Object> agent(String id) { return agents.stream().filter(t->str(t,"id").equals(id)).findFirst().orElseThrow(); }
    boolean isAgent(Object id) { return agents.stream().anyMatch(a->a.get("id").equals(id)); }
    /** Display name of the quiet agent, so review copy follows the catalog instead of a hardcoded name. */
    String silentName() {
        return agents.stream().filter(a->SILENT_ID.equals(str(a,"id"))).map(a->str(a,"name")).filter(n->!n.isBlank()).findFirst().orElse("那位安静的同事");
    }
    List<Map<String,Object>> publicAgents() {
        return agents.stream().map(a->{Map<String,Object> out=obj(); for(String key:List.of("id","name","title","color","persona","flaw","stance"))out.put(key,a.get(key));return out;}).toList();
    }
}
