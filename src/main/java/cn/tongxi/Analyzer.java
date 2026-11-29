package cn.tongxi;

import java.util.*;
import static cn.tongxi.Json.*;

final class Analyzer {
    final Catalog catalog;
    Analyzer(Catalog c){catalog=c;}
    List<String> hits(String text,String rule) { return Json.<String>list(catalog.rules.get(rule)).stream().filter(text::contains).toList(); }
    List<String> keywords(String text,Map<String,Object> topic) {
        Set<String> bank=new LinkedHashSet<>(Json.<String>list(catalog.rules.get("WORD_BANK")));
        bank.addAll(list(topic.get("key_points")));
        return bank.stream().filter(text::contains).limit(4).toList();
    }
    Map<String,Object> analyze(String raw,Map<String,Object> topic) {
        String text=raw.strip(); List<String> kws=keywords(text,topic),frame=hits(text,"FRAME_WORDS");
        List<String> mentions=new ArrayList<>();
        for(var a:catalog.agents) {
            String name=str(a,"name"),title=str(a,"title");
            if(name.isEmpty()&&title.isEmpty())continue;
            // An empty needle would match every message, so each comparison is guarded.
            String nick=name.isEmpty()?"":name.substring(0,name.offsetByCodePoints(0,1))+"同学";
            if((!name.isEmpty()&&text.contains(name))||(!title.isEmpty()&&text.contains(title))||(!nick.isEmpty()&&text.contains(nick)))mentions.add(str(a,"id"));
        }
        boolean number=text.codePoints().anyMatch(Character::isDigit),question=text.endsWith("？")||text.endsWith("?");
        List<Map<String,Object>> points=new ArrayList<>();
        for(String segment:text.split("[。！？；\\n]")) {
            String seg=segment.strip();List<String> kw=keywords(seg,topic);
            if(chars(seg)>=6&&!kw.isEmpty())points.add(obj("text",cut(seg,120),"keywords",kw));
        }
        return obj("chars",chars(text),"keywords",kws,"mentions",mentions,"has_frame",!frame.isEmpty()&&chars(text)>=12,
                "frame_words",frame.stream().limit(2).toList(),"has_summary",!hits(text,"SUMMARY_WORDS").isEmpty(),
                "has_collab",!hits(text,"COLLAB_WORDS").isEmpty(),"has_interrupt",!hits(text,"INTERRUPT_WORDS").isEmpty(),
                "has_repeat",!hits(text,"REPEAT_WORDS").isEmpty(),"has_number",number,"is_question",question,"points",points,
                "substance",Math.min(1.0,kws.size()*.35+(number?.3:0)+(question?.2:0)));
    }
}
