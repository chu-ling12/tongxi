package cn.tongxi;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import java.util.*;
import static cn.tongxi.Json.*;

@RestController
final class ApiController {
    private static final Logger log=LoggerFactory.getLogger(ApiController.class);
    final SessionService sessions;final Catalog catalog;final Storage store;final ModelClient model;final Config config;
    ApiController(SessionService s,Catalog c,Storage st,ModelClient m,Config cfg){sessions=s;catalog=c;store=st;model=m;config=cfg;}
    @GetMapping("/api/health") Map<String,Object> health(){return obj("ok",true,"app","同席","cache_backend",store.cacheBackend(),"db_backend",store.backend,"llm_enabled",model.enabled(),"llm_model",model.model(),"llm_mode",model.mode(),
            // Another visitor's model failure is not this visitor's business, so it is only echoed back to the caller who brought its own key.
            "llm_last_error",LlmKeys.active()?model.lastError:null,"runtime","java","instance_id",config.instanceId(),"launch_mode",config.get("TONGXI_LAUNCH_MODE",""),"local_available",model.local!=null&&model.local.ready(),"local_detail",model.local==null?"本地推理未初始化":model.local.unavailableReason());}
    @GetMapping("/api/topics") Map<String,Object> topics(){return obj("topics",catalog.topics,"agents",catalog.publicAgents());}
    @GetMapping("/api/llm/test") Map<String,Object> llmTest(HttpServletRequest request){SettingsController.guard(request,true,"1".equals(config.get("ALLOW_REMOTE_SETTINGS","0")));return model.test();}
    @PostMapping("/api/session") Map<String,Object> start(@RequestBody Map<String,Object> req,HttpServletRequest request){
        throttle(request);
        if(!req.containsKey("custom_topic"))requireString(req,"topic_id");
        if(req.containsKey("player"))requireString(req,"player");
        return sessions.start(req,client(request));
    }
    @GetMapping("/api/session/{sid}") Map<String,Object> get(@PathVariable String sid){return sessions.command(sid,"get",Map.of());}
    @PostMapping("/api/session/{sid}/say") Map<String,Object> say(@PathVariable String sid,@RequestBody Map<String,Object> req,HttpServletRequest request){throttle(request);requireString(req,"text");return sessions.command(sid,"say",req);}
    @PostMapping("/api/session/{sid}/pass") Map<String,Object> pass(@PathVariable String sid,HttpServletRequest request){throttle(request);return sessions.command(sid,"pass",Map.of());}
    // Only endpoints that spend model calls are throttled; finishing a round is deterministic and free.
    @PostMapping("/api/session/{sid}/end") Map<String,Object> end(@PathVariable String sid){return sessions.command(sid,"end",Map.of());}
    @GetMapping("/api/history") Map<String,Object> history(@RequestParam(defaultValue="20") int limit,@RequestParam(defaultValue="0") int offset){return obj("items",store.history(Math.max(1,Math.min(200,limit)),Math.max(0,Math.min(10000,offset))));}
    @GetMapping("/api/history/{sid}") Map<String,Object> historyDetail(@PathVariable String sid){return sessions.historyDetail(sid);}
    @GetMapping("/api/stats") Map<String,Object> stats(){return obj("items",store.stats(),"leaderboard",store.leaderboard());}
    @GetMapping("/static/{name:.+}") ResponseEntity<ClassPathResource> legacyStatic(@PathVariable String name) {
        if(!Set.of("app.js","style.css","index.html").contains(name))throw SessionService.error(404,"资源不存在");
        MediaType type=name.endsWith(".js")?MediaType.parseMediaType("application/javascript;charset=UTF-8"):name.endsWith(".css")?MediaType.parseMediaType("text/css;charset=UTF-8"):MediaType.TEXT_HTML;
        // The page requests these with a version query, so a one-hour cache is safe and cuts repeat loads.
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePublic()).body(new ClassPathResource("static/"+name));
    }
    static void requireString(Map<String,Object> req,String field){if(!(req.get(field) instanceof String))throw SessionService.error(422,field+"必须是字符串");}
    /**
     * Client identity for quotas. X-Forwarded-For is only honoured when TRUST_PROXY=1, which must be
     * set only when a reverse proxy really fronts this service; otherwise a caller spoofs the header
     * and dodges the per-client limit. Kept separate from ALLOW_REMOTE_SETTINGS on purpose: putting
     * TLS in front must not also unlock the settings page.
     */
    String client(HttpServletRequest request){
        String forwarded=request.getHeader("X-Forwarded-For");
        boolean behindProxy="1".equals(config.get("TRUST_PROXY","0"));
        String ip=behindProxy&&forwarded!=null&&!forwarded.isBlank()?forwarded.split(",")[0].strip():request.getRemoteAddr();
        return ip==null||ip.isBlank()?"unknown":ip;
    }
    void throttle(HttpServletRequest request){
        long ms=config.num("RATE_LIMIT_MS",700);
        if(!store.throttle("tx:rl:"+client(request),ms))throw SessionService.error(429,"操作过于频繁，请稍等一秒再试");
    }
    @ExceptionHandler(ResponseStatusException.class) ResponseEntity<?> status(ResponseStatusException e){return ResponseEntity.status(e.getStatusCode()).body(obj("detail",e.getReason()));}
    @ExceptionHandler(ModelClient.GenerationException.class) ResponseEntity<?> generation(ModelClient.GenerationException e){log.warn("生成失败：{}",e.getMessage());return ResponseEntity.status(503).body(obj("detail",e.getMessage()));}
    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class}) ResponseEntity<?> invalid(Exception e){return ResponseEntity.badRequest().body(obj("detail","请求参数格式错误"));}
    @ExceptionHandler(Exception.class) ResponseEntity<?> failure(Exception e){
        // The trace id is returned to the page and written to the log, so one report can be matched to one stack trace.
        log.error("请求处理失败 trace={}",MDC.get(RequestFilter.TRACE),e);
        return ResponseEntity.internalServerError().body(obj("detail","服务处理失败，请检查服务日志和数据库连接","trace",MDC.get(RequestFilter.TRACE)));
    }
}
