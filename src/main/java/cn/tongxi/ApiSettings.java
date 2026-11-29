package cn.tongxi;

import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static cn.tongxi.Json.*;

/** Local-only settings. Keys are write-only over HTTP and never included in public views. */
final class ApiSettings {
    private static final Logger log=LoggerFactory.getLogger(ApiSettings.class);
    private static final AtomicBoolean permissionWarned=new AtomicBoolean();
    record Snapshot(String mode,String baseUrl,String model,String key,int timeout,Map<String,String> models) {
        boolean ready(){return mode.equals("local")||mode.equals("ai")&&!key.isBlank();}
    }
    private final Path file;
    private volatile Snapshot current;
    ApiSettings(Config config) throws Exception {
        file=config.home.resolve("data/api-settings.json");
        current=new Snapshot(config.get("LLM_MODE","ai"),config.get("LLM_BASE_URL","").isBlank()?"https://api.deepseek.com":config.get("LLM_BASE_URL",""),
                config.get("LLM_MODEL","deepseek-flash"),config.get("LLM_API_KEY",""),Math.max(5,Math.min(180,(int)Double.parseDouble(config.get("LLM_TIMEOUT","60")))),Map.copyOf(config.models()));
        if(Files.exists(file)) {
            var saved=read(Files.readString(file));
            if(saved.containsKey("api_key")&&str(saved,"api_key").isBlank())saved.put("clear_key",true);
            current=updated(saved,current,false);
        }
    }
    Snapshot snapshot(){return current;}
    Map<String,Object> publicView(){
        var s=current;return obj("mode",s.mode(),"base_url",s.baseUrl(),"model",s.model(),"has_key",!s.key().isBlank(),"timeout",s.timeout(),"ready",s.ready());
    }
    synchronized Map<String,Object> save(Map<String,Object> req) {
        return save(req,false);
    }
    /**
     * rejectInternal is set when the caller may be remote: pointing the instance-level model URL at
     * a private address would let that caller use the server as a proxy into its own VPC.
     */
    synchronized Map<String,Object> save(Map<String,Object> req,boolean rejectInternal) {
        Snapshot next=updated(req,current,rejectInternal);
        try {
            Files.createDirectories(file.getParent());
            Path temp=Files.createTempFile(file.getParent(),"api-settings-",".tmp");
            try {
                restrict(temp);
                Files.writeString(temp,write(obj("mode",next.mode(),"base_url",next.baseUrl(),"model",next.model(),"api_key",next.key(),"timeout",next.timeout())));
                try{Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                catch(AtomicMoveNotSupportedException e){Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);}
                restrict(file);
            }finally{Files.deleteIfExists(temp);}
            current=next;return publicView();
        }catch(Exception e){throw SessionService.error(500,"API设置保存失败，请检查data目录的写入权限");}
    }
    /**
     * Stores the key file readable by the current user only. POSIX permissions cover macOS/Linux;
     * Windows needs an ACL, otherwise the old code silently left the file world-readable there.
     */
    static void restrict(Path file) {
        try {
            var posix=Files.getFileAttributeView(file,PosixFileAttributeView.class);
            if(posix!=null){posix.setPermissions(PosixFilePermissions.fromString("rw-------"));return;}
        }catch(Exception ignored){ /* fall through to ACL */ }
        try {
            var acl=Files.getFileAttributeView(file,AclFileAttributeView.class);
            if(acl==null)return;
            var owner=acl.getOwner();
            var entry=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
            acl.setAcl(List.of(entry));
        }catch(Exception e){
            if(permissionWarned.compareAndSet(false,true))log.warn("无法收紧 data/api-settings.json 的访问权限，请手动限制该目录：{}",e.getMessage());
        }
    }
    private Snapshot updated(Map<String,Object> req,Snapshot old,boolean rejectInternal) {
        for(String name:List.of("mode","base_url","model","api_key"))if(req.containsKey(name)&&!(req.get(name) instanceof String))throw SessionService.error(400,name+"必须是字符串");
        String mode=req.containsKey("mode")?str(req,"mode").strip():old.mode();
        if(!Set.of("ai","local","demo").contains(mode))throw SessionService.error(400,"请选择本地AI、云端AI或离线演示模式");
        String base=req.containsKey("base_url")?str(req,"base_url").strip().replaceAll("/+$",""):old.baseUrl();
        URI parsed;
        try {
            URI uri=URI.create(base);
            boolean local=Set.of("localhost","127.0.0.1","[::1]","::1").contains(Objects.toString(uri.getHost(),"").toLowerCase(Locale.ROOT));
            if(uri.getHost()==null||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||!("https".equals(uri.getScheme())||("http".equals(uri.getScheme())&&local))||base.endsWith("/chat/completions"))throw new IllegalArgumentException();
            parsed=uri;
        }catch(Exception e){throw SessionService.error(400,"接口地址须为HTTPS基础地址（本机允许HTTP），不要附加/chat/completions、密钥或查询参数");}
        if(rejectInternal&&LlmKeys.internalHost(Objects.toString(parsed.getHost(),"").toLowerCase(Locale.ROOT)))
            throw SessionService.error(400,"远程环境下接口地址不允许指向内网或回环地址");
        String model=req.containsKey("model")?str(req,"model").strip():old.model();
        if(model.isEmpty()||model.length()>150||model.chars().anyMatch(Character::isISOControl))throw SessionService.error(400,"模型名称无效");
        String key=flag(req,"clear_key")?"":req.containsKey("api_key")&&!str(req,"api_key").isBlank()?str(req,"api_key").strip():old.key();
        if(!base.equals(old.baseUrl())&&!old.key().isBlank()&&!flag(req,"clear_key")&&str(req,"api_key").isBlank())throw SessionService.error(400,"更换接口地址时请重新填写该服务商的密钥，或勾选清除密钥，避免旧密钥误发");
        if(key.length()>2048||key.chars().anyMatch(Character::isWhitespace)||key.chars().anyMatch(Character::isISOControl))throw SessionService.error(400,"密钥格式无效，不应包含空格或换行");
        int timeout=old.timeout();
        if(req.containsKey("timeout")) {if(!(req.get("timeout") instanceof Number))throw SessionService.error(400,"超时须为数字");timeout=((Number)req.get("timeout")).intValue();if(timeout<5||timeout>180)throw SessionService.error(400,"超时范围为5至180秒");}
        // An explicitly saved model takes precedence over legacy per-role environment mappings.
        return new Snapshot(mode,base,model,key,timeout,req.containsKey("model")?Map.of():old.models());
    }
}
