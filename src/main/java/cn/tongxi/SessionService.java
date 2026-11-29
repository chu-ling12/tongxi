package cn.tongxi;

import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
import static cn.tongxi.Json.*;

final class SessionService {
    final Config config;final Catalog catalog;final Storage store;final ModelClient model;final Analyzer analyzer;final Scoring scoring;
    final Random rng=new Random();final Object[] locks=new Object[128];
    SessionService(Config c,Catalog cat,Storage st,ModelClient m){config=c;catalog=cat;store=st;model=m;analyzer=new Analyzer(cat);scoring=new Scoring(cat);Arrays.setAll(locks,i->new Object());}
    static ResponseStatusException error(int status,String detail){return new ResponseStatusException(HttpStatus.valueOf(status),detail);}
    void save(Map<String,Object> s){store.save(s,config.num("SESSION_TTL",7200));}
    List<Map<String,Object>> turns(Map<String,Object> s){return list(s.get("turns"));}
    Map<String,Object> state(Map<String,Object> s) {
        var points=Json.<Map<String,Object>>list(s.get("points"));var adopt=map(s.get("adopt"));
        return obj("round",s.get("round"),"rounds_left",Math.max(0,integer(s,"total_rounds")-integer(s,"round")),"total_rounds",s.get("total_rounds"),
                "time_ratio",round(number(s,"round")/Math.max(1,number(s,"total_rounds")),3),"status",s.get("status"),"generation_mode",model.mode(),
                "live",obj("user_chars",turns(s).stream().filter(t->"user".equals(t.get("speaker"))).mapToInt(t->chars(str(t,"text"))).sum(),"points",points.size(),"adopted",points.stream().filter(p->!list(adopt.get(""+integer(p,"id"))).isEmpty()).count()));
    }
    /** Picks a keyword for the next line without consuming it; usage is recorded only if the model actually speaks. */
    String keyword(Map<String,Object> s,Map<String,Object> topic) {
        List<String> candidates=List.of();var ts=turns(s);
        for(int i=ts.size()-1;i>=0;i--)if("user".equals(ts.get(i).get("speaker"))){candidates=list(map(ts.get(i).get("an")).get("keywords"));break;}
        if(candidates.isEmpty()) {
            var points=Json.<Map<String,Object>>list(s.get("points"));for(int i=points.size()-1;i>=0;i--)if(!list(points.get(i).get("keywords")).isEmpty()){candidates=list(points.get(i).get("keywords"));break;}
        }
        if(candidates.isEmpty())candidates=list(topic.get("key_points"));
        var used=map(s.get("kw_used"));
        return candidates.stream().min(Comparator.comparingInt(k->integer(used,k))).orElse("");
    }
    void markKeyword(Map<String,Object> s,String kw) {
        if(kw.isEmpty())return;
        var used=map(s.get("kw_used"));used.put(kw,integer(used,kw)+1);
    }
    void adopt(Map<String,Object> s,String kw,String agent) {
        if(kw.isEmpty())return;
        for(var p:Json.<Map<String,Object>>list(s.get("points")))if(list(p.get("keywords")).contains(kw)) {
            var adoption=map(s.get("adopt"));var who=Json.<String>list(adoption.computeIfAbsent(""+integer(p,"id"),key->new ArrayList<>()));
            if(!who.contains(agent))who.add(agent);return;
        }
    }
    Map<String,Object> ai(Map<String,Object> s,Map<String,Object> topic,String category,String force,List<String> mentioned,List<String> pool) {
        String last="";var ts=turns(s);for(int i=ts.size()-1;i>=0;i--)if("user".equals(ts.get(i).get("speaker"))){last=str(ts.get(i),"text");break;}
        var scores=Scheduler.scores(catalog,s,last,mentioned,rng);
        var ranked=scores.stream().filter(x->pool==null||pool.contains(str(x,"id"))).toList();if(ranked.isEmpty())ranked=scores;
        String target=force;
        if(target==null) {target=str(ranked.get(0),"id");if(target.equals(s.get("last_speaker"))&&ranked.size()>1)target=str(ranked.get(1),"id");}
        var agent=catalog.agent(target);if(mentioned.contains(target))category="called";
        String kw=keyword(s,topic);
        var recent=map(s.get("last_text"));List<String> previous=list(recent.computeIfAbsent(target,key->new ArrayList<>()));
        var line=model.speak(agent,category,topic,kw,last,list(s.get("dialogue")),previous);
        markKeyword(s,kw);
        s.put("round",integer(s,"round")+1);s.put("last_speaker",target);
        var since=map(s.get("since_last"));for(var a:catalog.agents)since.put(str(a,"id"),str(a,"id").equals(target)?0:integer(since,str(a,"id"))+1);
        var turn=obj("idx",ts.size()+1,"round",s.get("round"),"speaker",target,"name",agent.get("name"),"title",agent.get("title"),"color",agent.get("color"),"text",line.get("text"),"category",category,"source",line.get("source"),"intent",scores);
        ts.add(turn);previous.add(str(line,"text"));if(previous.size()>4)previous.remove(0);
        Json.<Map<String,Object>>list(s.get("dialogue")).add(obj("name",agent.get("name")+"（"+agent.get("title")+"）","text",line.get("text")));
        store.turn(str(s,"id"),turn);
        if(category.equals("react")||category.equals("called"))adopt(s,str(line,"used_kw"),target);
        return turn;
    }
    List<Map<String,Object>> advance(Map<String,Object> s,Map<String,Object> topic,List<String> mentioned) {
        List<Map<String,Object>> out=new ArrayList<>();
        s.remove("generation_error");
        if(mentioned.isEmpty())mentioned=list(s.get("pending_mentions"));
        for(int i=0;i<2&&integer(s,"round")<integer(s,"total_rounds");i++) {
            String category,force=null;List<String> pool=null,now=i==0?mentioned:List.of();int left=integer(s,"total_rounds")-integer(s,"round");
            if(!now.isEmpty()){force=now.get(0);category="called";}
            else if(i==0){pool=List.of("sprinter","harmonizer","analyst");category="react";}
            else {double r=rng.nextDouble();category=left<=2?"hurry":r<.22?"challenge":left<=4&&r<.45?"summary":"push";}
            try {
                out.add(ai(s,topic,category,force,now,pool));
                s.remove("pending_mentions");
            }catch(ModelClient.GenerationException e){s.put("generation_error",e.getMessage());break;}
        }
        if(integer(s,"round")>=integer(s,"total_rounds")&&"active".equals(s.get("status")))finish(s,topic);
        return out;
    }
    void finish(Map<String,Object> s,Map<String,Object> topic) {
        s.put("status","ended");s.put("ended_at",System.currentTimeMillis()/1000.0);
        var ts=turns(s);var closing=obj("idx",ts.size()+1,"round",s.get("round"),"speaker","interviewer","name","面试官","title","","color","#8C8880","text","时间到。请各位用一句话说明，你们最终达成的方案是什么。","category","closing","source","template");
        ts.add(closing);store.turn(str(s,"id"),closing);
        s.put("review",scoring.review(topic,ts,s));store.finish(s);
        // Finished sessions keep a long TTL so the history page can still open them.
        store.save(s,store.endedTtl);
    }
    Map<String,Object> start(Map<String,Object> req){return start(req,"local");}
    Map<String,Object> start(Map<String,Object> req,String client) {
        Map<String,Object> topic;
        if(req.containsKey("custom_topic")) {
            if(req.containsKey("topic_id")||!(req.get("custom_topic") instanceof Map<?,?>))throw error(400,"自定义话题须为对象，且不能同时指定内置题目");
            topic=CustomTopic.create(map(req.get("custom_topic")),catalog);
        }else topic=catalog.topic(str(req,"topic_id"));
        if(topic==null)throw error(400,"未知题目");
        model.requireReady();
        if(!store.allow(config.num("DAILY_LIMIT",200),client))throw error(429,"今日对局次数已达上限，请明天再试或联系部署者调整 DAILY_LIMIT");
        String sid=UUID.randomUUID().toString().replace("-","").substring(0,16);Map<String,Object> since=obj();for(var a:catalog.agents)since.put(str(a,"id"),0);
        String player=req.containsKey("player")?str(req,"player"):str(topic,"player").isBlank()?"体验者":str(topic,"player");if(chars(player)>40)throw error(400,"用户名称最多40字");
        var s=obj("id",sid,"topic_id",topic.get("id"),"topic_snapshot",topic,"player",player,"started_at",System.currentTimeMillis()/1000.0,"round",0,"total_rounds",topic.getOrDefault("total_rounds",16),"status","active",
                "turns",new ArrayList<>(),"dialogue",new ArrayList<>(),"since_last",since,"last_speaker",null,"points",new ArrayList<>(),"adopt",obj(),"last_text",obj(),"kw_used",obj());
        String opening="各位好，今天讨论的题目是「"+topic.get("title")+"」。"+topic.get("brief")+"\n"+topic.get("task")+(str(topic,"initial_context").isBlank()?"":"\n初始条件："+topic.get("initial_context"))+"\n建议讨论 "+topic.get("minutes")+" 分钟，现在开始。";
        var turn=obj("idx",1,"round",0,"speaker","interviewer","name","面试官","title","","color","#8C8880","text",opening,"category","opening","source","template");
        turns(s).add(turn);Json.<Map<String,Object>>list(s.get("dialogue")).add(obj("name","面试官","text",opening));
        var first=ai(s,topic,"push",str(topic,"first_speaker").isBlank()?"sprinter":str(topic,"first_speaker"),List.of(),null);store.turn(sid,turn);save(s);
        return obj("session_id",sid,"topic",topic,"agents",catalog.publicAgents(),"opening",opening,"turns",turns(s),"state",state(s),"intent",first.get("intent"),"cache_backend",store.cacheBackend());
    }
    Map<String,Object> command(String sid,String action,Map<String,Object> req) {
        synchronized(locks[(sid.hashCode()&0x7fffffff)%locks.length]) {
            var s=store.load(sid);if(s==null)throw error(404,"对局不存在或已过期");var topic=s.get("topic_snapshot") instanceof Map<?,?>?map(s.get("topic_snapshot")):catalog.topic(str(s,"topic_id"));
            if(action.equals("get"))return obj("turns",turns(s),"state",state(s),"review",s.get("review"),"topic",topic);
            if(action.equals("end")){if(!"ended".equals(s.get("status")))finish(s,topic);return obj("review",s.get("review"),"state",state(s));}
            boolean ended="ended".equals(s.get("status"));
            if(ended){if(action.equals("say"))throw error(400,"对局已结束");return obj("ai",List.of(),"ended",true,"review",s.get("review"),"state",state(s));}
            List<String> mentioned=List.of();Map<String,Object> user=null;
            if(action.equals("say")) {
                String raw=str(req,"text").strip();if(raw.isEmpty())throw error(400,"说点什么");
                boolean truncated=chars(raw)>300;String text=truncated?cut(raw,300):raw;
                var an=analyzer.analyze(text,topic);var turn=obj("idx",turns(s).size()+1,"round",integer(s,"round")+1,"speaker","user","name",s.get("player"),"title","你","color","#1F5D50","text",text,"category","user","an",an,"source","user");
                turns(s).add(turn);Json.<Map<String,Object>>list(s.get("dialogue")).add(obj("name","你","text",text));store.turn(sid,turn);
                var points=Json.<Map<String,Object>>list(s.get("points"));List<Integer> added=new ArrayList<>();
                for(var p:Json.<Map<String,Object>>list(an.get("points"))) {int id=points.size();points.add(obj("id",id,"text",p.get("text"),"keywords",p.get("keywords"),"round",integer(s,"round")+1));added.add(id);}
                user=obj("text",text,"truncated",truncated,"analysis",an,"new_points",added);mentioned=list(an.get("mentions"));s.put("pending_mentions",mentioned);
            }
            var ai=advance(s,topic,mentioned);ended="ended".equals(s.get("status"));if(!ended)save(s);
            var out=obj("ai",ai,"state",state(s),"intent",ai.isEmpty()?List.of():ai.get(ai.size()-1).get("intent"),"ended",ended,"review",s.get("review"),"generation_error",s.get("generation_error"));
            if(user!=null){out.put("user",user);out.put("closing",ended?turns(s).get(turns(s).size()-1):null);}return out;
        }
    }
    /** One entry point for the history page: works while the snapshot lives, then falls back to the archived review. */
    Map<String,Object> historyDetail(String sid) {
        var s=store.load(sid);
        if(s!=null) {
            var topic=s.get("topic_snapshot") instanceof Map<?,?>?map(s.get("topic_snapshot")):catalog.topic(str(s,"topic_id"));
            return obj("session_id",sid,"turns",turns(s),"state",state(s),"review",s.get("review"),"topic",topic,"replayable",!"ended".equals(s.get("status")));
        }
        var review=store.review(sid);
        if(review==null)throw error(404,"这场复盘已归档或已过期");
        return obj("session_id",sid,"turns",List.of(),"review",review,"topic",review.get("topic"),"replayable",false,"archived",true);
    }
}
