package cn.tongxi;

import java.util.*;
import static cn.tongxi.Json.*;

final class Scoring {
    final Catalog catalog;
    Scoring(Catalog c){catalog=c;}
    static double clamp(double n){return Math.max(0,Math.min(100,n));}
    static Map<String,Object> an(Map<String,Object> t){return map(t.get("an"));}
    Map<String,Object> review(Map<String,Object> topic,List<Map<String,Object>> turns,Map<String,Object> state) {
        var users=turns.stream().filter(t->"user".equals(t.get("speaker"))).toList();
        var ais=turns.stream().filter(t->catalog.isAgent(t.get("speaker"))).toList();
        int userChars=users.stream().mapToInt(t->chars(str(t,"text"))).sum(),aiChars=ais.stream().mapToInt(t->chars(str(t,"text"))).sum();
        Map<String,Integer> counts=new LinkedHashMap<>();for(var a:catalog.agents)counts.put(str(a,"id"),0);
        for(var t:ais)counts.merge(str(t,"speaker"),1,Integer::sum);
        List<Map<String,Object>> points=list(state.get("points"));Map<String,Object> adopt=map(state.get("adopt"));
        var adopterCounts=points.stream().map(p->list(adopt.get(""+integer(p,"id"))).size()).toList();
        int adopted=(int)adopterCounts.stream().filter(c->c>0).count(),multi=(int)adopterCounts.stream().filter(c->c>=2).count();
        double ratio=points.isEmpty()?0:adopterCounts.stream().mapToInt(c->Math.min(2,c)).sum()/(2.0*points.size());
        int interrupts=(int)users.stream().filter(t->flag(an(t),"has_interrupt")).count();
        int mentions=(int)users.stream().filter(t->!list(an(t).get("mentions")).isEmpty()).count();
        boolean pulled=users.stream().anyMatch(t->list(an(t).get("mentions")).contains(Catalog.SILENT_ID));
        var frames=users.stream().filter(t->flag(an(t),"has_frame")).toList();
        Integer first=frames.isEmpty()?null:integer(frames.get(0),"round")!=0?integer(frames.get(0),"round"):integer(frames.get(0),"idx");
        boolean converge=users.stream().anyMatch(t->flag(an(t),"has_summary"));
        double structure=first==null?18:Math.max(25,78-(first-1)*9);
        structure=clamp(structure+Math.min(22,frames.size()*9)+(users.stream().anyMatch(t->flag(an(t),"has_number"))?12:0));
        double influence=points.isEmpty()?18:clamp(28+ratio*72);
        double empathy=clamp(30+(pulled?40:0)+Math.min(20,mentions*8)+(users.stream().anyMatch(t->flag(an(t),"has_collab"))?14:0));
        double timing=clamp(45+(first!=null&&first<=Math.max(1,integer(state,"total_rounds"))*.4?22:0)+(converge?24:0)+(!users.isEmpty()&&flag(an(users.get(users.size()-1)),"has_summary")?9:0));
        int challenges=0,good=0;
        for(int i=0;i<turns.size();i++)if(catalog.isAgent(turns.get(i).get("speaker"))&&"challenge".equals(turns.get(i).get("category"))) {
            challenges++;
            for(int j=i+1;j<turns.size();j++)if("user".equals(turns.get(j).get("speaker"))) {
                if(number(an(turns.get(j)),"substance")>=.3||flag(an(turns.get(j)),"has_repeat"))good++;break;
            }
        }
        double resilience=challenges==0?65:clamp(48+52.0*good/challenges);
        var scores=obj("structure",round(structure,1),"influence",round(influence,1),"empathy",round(empathy,1),"timing",round(timing,1),"resilience",round(resilience,1));
        double overall=round(.25*influence+.22*structure+.20*empathy+.18*timing+.15*resilience,1);
        var agentCounts=catalog.agents.stream().map(a->obj("id",a.get("id"),"name",a.get("name"),"count",counts.get(str(a,"id")))).toList();
        var metrics=obj("speak_share",round(userChars*100.0/Math.max(1,userChars+aiChars),1),"user_chars",userChars,"silent_count",counts.get(Catalog.SILENT_ID),
                "agent_counts",agentCounts,"adopted",adopted,"multi_adopted",multi,"total_points",points.size(),"interrupts",interrupts,
                "first_frame_round",first,"convergence",converge,"mention_turns",mentions,"pulled_silent",pulled);
        return obj("scores",scores,"overall",overall,"grade",overall>=88?"S":overall>=76?"A":overall>=62?"B":overall>=46?"C":"D",
                "metrics",metrics,"highlights",highlights(turns,pulled,adopted,multi),"advice",advice(scores,metrics),
                "topic",obj("id",topic.get("id"),"title",topic.get("title"),"key_points",topic.get("key_points"),"framework_hint",topic.get("framework_hint")));
    }
    List<Map<String,Object>> highlights(List<Map<String,Object>> turns,boolean pulled,int adopted,int multi) {
        String silent=catalog.silentName();
        List<Map<String,Object>> out=new ArrayList<>();
        for(int i=0;i<turns.size();i++)if("user".equals(turns.get(i).get("speaker"))&&list(an(turns.get(i)).get("mentions")).contains(Catalog.SILENT_ID)) {
            for(int j=i+1;j<turns.size();j++)if(Catalog.SILENT_ID.equals(turns.get(j).get("speaker"))) {
                out.add(obj("round",turns.get(i).get("idx"),"type","关键动作","text","你点名了"+silent+"，他抛出了这句话：「"+cut(str(turns.get(j),"text"),60)+"」"));break;
            }break;
        }
        for(var t:turns)if("user".equals(t.get("speaker"))&&flag(an(t),"has_summary")) {
            out.add(obj("round",t.get("round"),"type","收敛","text","你在第 "+t.get("round")+" 轮尝试收敛：「"+cut(str(t,"text"),50)+"」"));break;
        }
        if(adopted>0)out.add(obj("round",0,"type","影响力","text","你有 "+adopted+" 个观点被场上其他人明确接住"+(multi>0?"，其中 "+multi+" 个被不止一个人引用":"")+"。"));
        if(!pulled)out.add(obj("round",0,"type","错过的机会","text","全场没有一次点到"+silent+"。他手里有最关键的一句，但它一直没被说出来。"));
        return out.stream().limit(4).toList();
    }
    List<Map<String,Object>> advice(Map<String,Object> scores,Map<String,Object> metrics) {
        String silent=catalog.silentName();
        Map<String,Map<String,Object>> tips=new HashMap<>();
        tips.put("empathy",obj("title","你没有把沉默的人拉进来","body","群面评分里有一项叫「团队贡献」，指的是你有没有让整个团队产出更好。场上最安静的那个人，往往握着最关键的判断——你只需要一句「"+silent+"，你怎么看？」。这不花你一分钱，却直接加分。"));
        tips.put("influence",obj("title","你的观点没有被任何人接住","body","全场你有 "+metrics.get("total_points")+" 个观点，被引用 "+metrics.get("adopted")+" 次。观点要被人接住，得先给一个可以被复述的短句——比如「我主张先降峰值，再谈扩容」，而不是说一段道理。"));
        tips.put("influence_weak",obj("title","观点被接了，但没被放大","body","你有 "+metrics.get("adopted")+" 个观点被人接住，但只有 "+metrics.get("multi_adopted")+" 个被不止一个人引用。群面里真正的加分不是「有人理你」，是「有人替你说话」。想让观点扩散，得给它一个标签——「这叫窗口分流」，别人复述时就会带上你的名字。"));
        tips.put("structure",obj("title","你没有给出结构","body","讨论一开始就该有人把题目拆开。你可以这样说：「我建议从成本、可执行性、公平性三个维度看」——结构一旦立住，后面所有人都会在你的框架里说话，主导权就到手了。"));
        tips.put("timing",obj("title","你没有把讨论推向结论","body","群面最常见的翻车是：讨论很热闹，时间到了没有结论。最后三分钟必须有人做这件事——「我们收敛一下，定三条，第一条是……」。做这件事的人，往往就是被记住的那个人。"));
        tips.put("resilience",obj("title","被质疑之后你没有接住","body","被挑战不代表你错了，代表对方在测试你。正确的动作是三步：承认对方说的成立 → 补充一个条件 → 重申你的主张。直接跳到第三步，会显得你在硬顶。"));
        List<Map<String,Object>> out=new ArrayList<>();
        for(var e:scores.entrySet().stream().sorted(Comparator.comparingDouble(e->((Number)e.getValue()).doubleValue())).toList()) {
            if(((Number)e.getValue()).doubleValue()>=72)continue;
            if(e.getKey().equals("influence")) {
                if(integer(metrics,"adopted")==0)out.add(tips.get("influence"));
                else if(integer(metrics,"multi_adopted")<2)out.add(tips.get("influence_weak"));
            } else out.add(tips.get(e.getKey()));
            if(out.size()>=2)break;
        }
        if(integer(metrics,"interrupts")>=2)out.add(obj("title","你打断别人的次数偏多","body","全场 "+metrics.get("interrupts")+" 次打断。在真实的群面里，打断是要付代价的——面试官会记下「这个人不听别人说完」。想抢话，用承接句比用打断句安全得多。"));
        else if(number(metrics,"speak_share")>42)out.add(obj("title","你说得太多了","body","你的发言字数占全场 "+metrics.get("speak_share")+"%。群面的隐形红线是 30% 左右——超过这个比例，你不像在协作，像在表演。"));
        else if(number(metrics,"speak_share")<12)out.add(obj("title","你说得太少了","body","你的发言字数只占 "+metrics.get("speak_share")+"%。群面里不发言等于弃权，面试官无法给你打分。宁可说三句短的，也别一句不说。"));
        if(out.isEmpty())out.add(obj("title","这一场打得干净","body","你立了结构、有人接你的观点、也把沉默的人拉了进来——这三件事同时做到，基本就是通过线的水平了。换个更难的题目试试。"));
        return out.stream().limit(3).toList();
    }
}
