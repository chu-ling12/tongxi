package cn.tongxi;

import java.util.*;
import static cn.tongxi.Json.*;

final class Scheduler {
    static List<Map<String,Object>> scores(Catalog catalog,Map<String,Object> sess,String text,List<String> mentioned,Random rng) {
        double urgency=Math.min(1.0,number(sess,"round")/Math.max(1,number(sess,"total_rounds")));
        Map<String,Object> since=map(sess.get("since_last")); List<Map<String,Object>> out=new ArrayList<>();
        for(var a:catalog.agents) {
            String id=str(a,"id");double overdue=Math.min(3,number(since,id));
            long match=Json.<String>list(a.get("specialty")).stream().filter(text::contains).count();
            double core=overdue*.9+match*.8+urgency*1.1+number(a,"base_talk")*.8;
            if(id.equals(sess.get("last_speaker")))core-=2.2;
            core+=rng.nextDouble()*.5-.25;
            List<String> reasons=new ArrayList<>();if(mentioned.contains(id))reasons.add("被点名");if(match>0)reasons.add("话题相关×"+match);
            if(overdue>=2)reasons.add("久未发言");if(urgency>.7)reasons.add("时间压力");
            out.add(obj("id",id,"name",a.get("name"),"title",a.get("title"),"score",round(core*number(a,"silence_factor")+(mentioned.contains(id)?2.8:0),2),"reasons",reasons));
        }
        out.sort(Comparator.comparingDouble((Map<String,Object> a)->number(a,"score")).reversed());return out;
    }
}
