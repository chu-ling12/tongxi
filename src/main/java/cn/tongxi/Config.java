package cn.tongxi;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Config {
    final Map<String,String> values = new HashMap<>();
    final Path home;
    Config() throws Exception {
        home = Path.of(System.getProperty("tongxi.home", ".")).toAbsolutePath().normalize();
        String envFile=System.getenv("TONGXI_ENV_FILE");
        Path explicit = envFile == null || envFile.isBlank() ? null : Path.of(envFile);
        Path file = explicit != null ? explicit : home.resolve(".env");
        if (Files.exists(file)) for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line=raw.replace("\uFEFF", "").strip();
            if (line.startsWith("#") || !line.contains("=")) continue;
            int eq=line.indexOf('='); String key=line.substring(0,eq).strip(), value=line.substring(eq+1).strip();
            if(value.length()>1 && ((value.startsWith("\"")&&value.endsWith("\"")) || (value.startsWith("'")&&value.endsWith("'")))) value=value.substring(1,value.length()-1);
            if(!key.isEmpty()&&!value.isEmpty()) values.put(key,value);
        }
        values.putAll(System.getenv());
    }
    String get(String key, String fallback) { return values.getOrDefault(key,fallback).strip(); }
    int num(String key,int fallback) { return Integer.parseInt(get(key,""+fallback)); }
    String instanceId() {
        synchronized(Config.class) {
            Path file=home.resolve("data/instance-id");
            try {Files.createDirectories(file.getParent());if(!Files.exists(file))Files.writeString(file,UUID.randomUUID().toString(),StandardOpenOption.CREATE_NEW);return Files.readString(file).strip();}
            catch(Exception e){return Integer.toHexString(home.toString().hashCode());}
        }
    }
    Map<String,String> models() {
        Map<String,String> out=new LinkedHashMap<>();
        for(String pair:get("LLM_MODEL_MAP","").split(",")) if(pair.contains("=")) {
            String[] kv=pair.split("=",2); if(!kv[0].isBlank()&&!kv[1].isBlank())out.put(kv[0].strip(),kv[1].strip());
        }
        return out;
    }
}
