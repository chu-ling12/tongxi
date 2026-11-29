package cn.tongxi;

import java.util.*;
import static cn.tongxi.Json.*;

/** Validate user input before it enters a session snapshot or a model prompt. */
final class CustomTopic {
    static Map<String,Object> create(Map<String,Object> input,Catalog catalog) {
        String title=text(input,"title","",120);
        if(title.isBlank())throw SessionService.error(400,"请输入讨论话题标题");
        String first=text(input,"first_speaker","sprinter",30);
        if(!catalog.isAgent(first))throw SessionService.error(400,"首位发言角色无效");
        String player=text(input,"player","体验者",40);
        if(player.isBlank())player="体验者";
        Object raw=input.getOrDefault("key_points",List.of("成本","收益","可执行性","公平性"));
        if(!(raw instanceof List<?> points)||points.size()>20)throw SessionService.error(400,"讨论关键词须为数组，最多20个");
        List<String> keywords=new ArrayList<>();
        for(Object item:points) {
            if(!(item instanceof String value)||value.strip().isEmpty()||chars(value.strip())>30)throw SessionService.error(400,"每个关键词须为1至30字的文本");
            if(!keywords.contains(value.strip()))keywords.add(value.strip());
        }
        if(keywords.isEmpty())keywords.addAll(List.of("成本","收益","可执行性","公平性"));
        return obj("id","custom_"+UUID.randomUUID().toString().replace("-","").substring(0,16),"custom",true,
                "title",title,"tag","自定义话题","brief",text(input,"brief","",3000),
                "task",text(input,"task","请讨论并形成可执行的共同方案，说明理由、分工与风险。",1500),
                "initial_context",text(input,"initial_context","",2000),"key_points",keywords,
                "framework_hint",text(input,"framework_hint","目标—方案—取舍—实施与风险",300),
                "minutes",bounded(input,"minutes",20,5,120),"total_rounds",bounded(input,"total_rounds",16,4,40),
                "first_speaker",first,"player",player);
    }
    private static String text(Map<String,Object> input,String key,String fallback,int max) {
        if(!input.containsKey(key))return fallback;
        if(!(input.get(key) instanceof String value))throw SessionService.error(400,key+"须为文本");
        value=value.strip();
        if(chars(value)>max||value.codePoints().anyMatch(c->Character.isISOControl(c)&&c!='\n'&&c!='\r'&&c!='\t'))throw SessionService.error(400,key+"内容过长或含无效字符（最多"+max+"字）");
        return value.isBlank()?fallback:value;
    }
    private static int bounded(Map<String,Object> input,String key,int fallback,int min,int max) {
        if(!input.containsKey(key))return fallback;
        if(!(input.get(key) instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()!=Math.rint(n.doubleValue())||n.doubleValue()<min||n.doubleValue()>max)
            throw SessionService.error(400,key+"须为"+min+"至"+max+"之间的整数");
        return n.intValue();
    }
}
