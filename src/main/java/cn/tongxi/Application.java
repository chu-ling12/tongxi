package cn.tongxi;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.util.*;

@SpringBootApplication(exclude={DataSourceAutoConfiguration.class, RedisAutoConfiguration.class})
@EnableScheduling
public class Application {
    public static void main(String[] args) throws Exception {
        Config config=new Config();
        SpringApplication app=new SpringApplication(Application.class);
        Map<String,Object> defaults=new LinkedHashMap<>();
        defaults.put("server.address",config.get("HOST","127.0.0.1"));
        defaults.put("server.port",config.get("PORT","8000"));
        defaults.put("server.error.include-message","never");
        defaults.put("server.error.include-stacktrace","never");
        defaults.put("server.shutdown","graceful");
        defaults.put("spring.lifecycle.timeout-per-shutdown-phase","10s");
        defaults.put("server.compression.enabled","true");
        defaults.put("server.compression.mime-types","text/html,text/css,application/javascript,application/json");
        defaults.put("server.compression.min-response-size","1024");
        defaults.put("spring.web.resources.static-locations","classpath:/static/");
        app.setDefaultProperties(defaults);
        var context=app.run(args);
        String launcher=config.get("TONGXI_PARENT_PID","");
        if(!launcher.isBlank()) {
            long id=Long.parseLong(launcher);
            Thread watcher=new Thread(()->{
                var parent=ProcessHandle.of(id);
                try {
                    while(parent.isPresent()&&parent.get().isAlive())Thread.sleep(500);
                    context.close();
                }catch(InterruptedException e){Thread.currentThread().interrupt();}
            },"portable-launcher-watch");
            watcher.setDaemon(true);watcher.start();
        }
    }
    @Bean Config config() throws Exception { return new Config(); }
    @Bean Catalog catalog() throws Exception { return new Catalog(); }
    @Bean Storage storage(Config c) throws Exception { return new Storage(c); }
    @Bean ApiSettings apiSettings(Config c) throws Exception { return new ApiSettings(c); }
    @Bean LocalModel localModel(Config c) { return new LocalModel(c); }
    @Bean ModelClient modelClient(ApiSettings s,Config c,LocalModel local) { var model=new ModelClient(s,1+Math.max(0,Math.min(3,c.num("LLM_RETRY",1))));model.local=local;return model; }
    @Bean SessionService sessions(Config c,Catalog catalog,Storage store,ModelClient model) { return new SessionService(c,catalog,store,model); }
}
