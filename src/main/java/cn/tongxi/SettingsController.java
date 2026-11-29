package cn.tongxi;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.net.*;
import java.util.*;

@RestController
final class SettingsController {
    final ApiSettings settings;final ModelClient model;final Config config;
    SettingsController(ApiSettings s,ModelClient m,Config c){settings=s;model=m;config=c;}
    @GetMapping("/api/settings") ResponseEntity<?> get(HttpServletRequest request){guard(request,false,allowRemote());return ResponseEntity.ok().header("Cache-Control","no-store").body(settings.publicView());}
    @PostMapping("/api/settings") ResponseEntity<?> save(HttpServletRequest request,@RequestBody Map<String,Object> body){guard(request,true,allowRemote());var saved=settings.save(body,allowRemote());model.lastError=null;return ResponseEntity.ok().header("Cache-Control","no-store").body(saved);}
    /**
     * A visitor testing their own key sends it in headers, so no server-side secret is involved:
     * same-origin is still enforced, the loopback restriction is not.
     */
    @PostMapping("/api/settings/test") ResponseEntity<?> test(HttpServletRequest request){guard(request,true,allowRemote()||LlmKeys.active());return ResponseEntity.ok().header("Cache-Control","no-store").body(model.test());}
    boolean allowRemote(){return "1".equals(config.get("ALLOW_REMOTE_SETTINGS","0"));}
    /** Local-only variant, kept for direct callers and tests. */
    static void guard(HttpServletRequest request,boolean write){guard(request,write,false);}
    /**
     * Settings stay local by default. Behind a reverse proxy or inside a container the loopback
     * check can never pass, so ALLOW_REMOTE_SETTINGS=1 relaxes the address check while still
     * requiring a same-origin request and the explicit X-Tongxi-Settings header.
     */
    static void guard(HttpServletRequest request,boolean write,boolean allowRemote) {
        try {
            if(!allowRemote) {
                if(!InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress())throw new IllegalArgumentException();
                if(!Set.of("localhost","127.0.0.1","::1","[::1]").contains(request.getServerName().toLowerCase(Locale.ROOT)))throw new IllegalArgumentException();
                if(request.getHeader("X-Forwarded-For")!=null)throw new IllegalArgumentException();
            }
            String origin=request.getHeader("Origin");
            if(origin!=null){URI u=URI.create(origin);int port=u.getPort()<0?("https".equals(u.getScheme())?443:80):u.getPort();if(!Objects.equals(u.getHost(),request.getServerName())||port!=request.getServerPort()||!Objects.equals(u.getScheme(),request.getScheme()))throw new IllegalArgumentException();}
            if("cross-site".equals(request.getHeader("Sec-Fetch-Site")))throw new IllegalArgumentException();
            if(write&&!"1".equals(request.getHeader("X-Tongxi-Settings")))throw new IllegalArgumentException();
        }catch(Exception e){throw SessionService.error(403,allowRemote?"API设置仅允许同源页面访问":"API设置仅允许本机同源页面访问；容器或反向代理部署需设置 ALLOW_REMOTE_SETTINGS=1");}
    }
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class) ResponseEntity<?> status(org.springframework.web.server.ResponseStatusException e){return ResponseEntity.status(e.getStatusCode()).body(Json.obj("detail",e.getReason()));}
}
