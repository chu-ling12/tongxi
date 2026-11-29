package cn.tongxi;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.zaxxer.hikari.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.data.redis.connection.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import static cn.tongxi.Json.*;

final class Storage {
    private static final Logger log=LoggerFactory.getLogger(Storage.class);
    final HikariDataSource pool;
    final JdbcTemplate db;
    final TransactionTemplate transactions;
    final String backend;
    /** Active sessions expire fast; finished ones stay readable so the history page keeps working. */
    final int sessionTtl,endedTtl,retentionDays;
    LettuceConnectionFactory redisFactory;
    StringRedisTemplate redis;
    final Map<String,Entry> memory=new ConcurrentHashMap<>();
    final Map<String,Long> throttleAt=new ConcurrentHashMap<>();
    final Object[] locks=new Object[64];
    record Entry(String value,long expires){}
    Storage(Config config) throws Exception {
        sessionTtl=Math.max(60,config.num("SESSION_TTL",7200));
        endedTtl=Math.max(sessionTtl,config.num("ENDED_TTL",2592000));
        retentionDays=Math.max(1,config.num("RETENTION_DAYS",90));
        Arrays.setAll(locks,i->new Object());
        String raw=config.get("DATABASE_URL","");
        String jdbc=config.get("JDBC_URL","");
        String user=config.get("DB_USER",""),password=config.get("DB_PASSWORD","");
        if(jdbc.isEmpty()) {
            if(raw.startsWith("mysql")) {
                URI uri=URI.create(raw.replaceFirst("mysql\\+pymysql:","mysql:"));
                String[] auth=Objects.toString(uri.getRawUserInfo(),":").split(":",2);
                user=decode(auth[0]);password=auth.length>1?decode(auth[1]):"";
                jdbc="jdbc:mysql://"+uri.getHost()+":"+(uri.getPort()<0?3306:uri.getPort())+uri.getPath()+"?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai";
            } else if(raw.startsWith("jdbc:")) jdbc=raw;
            else {
                Path file;
                if(raw.startsWith("sqlite:///"))file=Path.of(raw.substring("sqlite:///".length()));
                else if(!raw.isEmpty())throw new IllegalArgumentException("不支持的DATABASE_URL，请使用SQLite、MySQL或JDBC_URL");
                else file=config.home.resolve("data/tongxi-java.db");
                if(!file.isAbsolute())file=config.home.resolve(file);
                Files.createDirectories(file.toAbsolutePath().getParent());
                jdbc="jdbc:sqlite:"+file.toAbsolutePath().normalize();
            }
        }
        backend=jdbc.startsWith("jdbc:sqlite:")?"sqlite":"mysql";
        HikariConfig hc=new HikariConfig();hc.setJdbcUrl(jdbc);hc.setUsername(user);hc.setPassword(password);
        hc.setMaximumPoolSize(backend.equals("sqlite")?1:10);hc.setPoolName("tongxi");
        if(backend.equals("sqlite"))hc.setConnectionInitSql("PRAGMA busy_timeout=5000");
        pool=new HikariDataSource(hc);db=new JdbcTemplate(pool);
        transactions=new TransactionTemplate(new DataSourceTransactionManager(pool));
        String text=backend.equals("mysql")?"LONGTEXT":"TEXT";
        db.execute("CREATE TABLE IF NOT EXISTS tx_session (id VARCHAR(40) PRIMARY KEY,topic_id VARCHAR(30),topic_title VARCHAR(200),player VARCHAR(40),started_at DOUBLE,ended_at DOUBLE,rounds INTEGER,overall DOUBLE,grade VARCHAR(4),scores_json TEXT,metrics_json TEXT,review_json "+text+",pulled_silent INTEGER)");
        db.execute("CREATE TABLE IF NOT EXISTS tx_turn (id "+(backend.equals("sqlite")?"INTEGER PRIMARY KEY AUTOINCREMENT":"BIGINT PRIMARY KEY AUTO_INCREMENT")+",session_id VARCHAR(40),idx INTEGER,speaker VARCHAR(20),text TEXT,chars INTEGER,intent_json TEXT)");
        db.execute("CREATE TABLE IF NOT EXISTS tx_java_state (session_id VARCHAR(40) PRIMARY KEY,payload "+text+",expires_at BIGINT)");
        migrate("tx_session","topic_title","VARCHAR(200)");
        migrate("tx_session","review_json",text);
        index("idx_tx_turn_session","tx_turn","session_id");
        // A retried or double-submitted turn must not become two rows: one row per (session, idx).
        uniqueIndex("uk_tx_turn_session_idx","tx_turn","session_id,idx");
        index("idx_tx_session_started","tx_session","started_at");
        index("idx_tx_java_state_expires","tx_java_state","expires_at");
        String url=config.get("REDIS_URL","");
        if(!url.isEmpty())try {
            URI uri=URI.create(url);RedisStandaloneConfiguration rc=new RedisStandaloneConfiguration(uri.getHost(),uri.getPort()<0?6379:uri.getPort());
            if(uri.getUserInfo()!=null) {
                String[] auth=uri.getRawUserInfo().split(":",2);
                if(auth.length==2) { if(!auth[0].isEmpty())rc.setUsername(decode(auth[0]));rc.setPassword(decode(auth[1])); }
                else rc.setPassword(decode(auth[0]));
            }
            if(uri.getPath()!=null&&uri.getPath().length()>1)rc.setDatabase(Integer.parseInt(uri.getPath().substring(1)));
            var builder=org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(2));
            if("rediss".equals(uri.getScheme()))builder.useSsl();
            redisFactory=new LettuceConnectionFactory(rc,builder.build());redisFactory.afterPropertiesSet();redisFactory.start();
            redis=new StringRedisTemplate(redisFactory);
            try(var connection=redisFactory.getConnection()){connection.ping();}
        }catch(Exception e) { if(redisFactory!=null)redisFactory.destroy();redisFactory=null;redis=null;System.err.println("Redis不可用，使用本机缓存和数据库场次快照。"); }
    }
    /** Adds a column to a database created by an older build. */
    private void migrate(String table,String column,String type){
        try{db.execute("ALTER TABLE "+table+" ADD COLUMN "+column+" "+type);log.info("已升级表结构 {}.{}",table,column);}
        catch(Exception ignored){/* already exists */}
    }
    private void index(String name,String table,String column){
        try{db.execute("CREATE INDEX "+name+" ON "+table+"("+column+")");}
        catch(Exception ignored){/* already exists or unsupported */}
    }
    private void uniqueIndex(String name,String table,String columns){
        try{db.execute("CREATE UNIQUE INDEX "+name+" ON "+table+"("+columns+")");}
        catch(Exception e){
            String message=Objects.toString(e.getMessage(),"");
            // Idempotent restart is the normal case; only a real failure is worth a warning.
            if(message.contains("already exists")||message.contains("Duplicate key name")){log.debug("唯一索引 {} 已存在",name);return;}
            log.warn("唯一索引 {} 未创建（表内可能已有重复数据，需先清理）：{}",name,message);
        }
    }
    static String decode(String raw){return URLDecoder.decode(raw,StandardCharsets.UTF_8);}
    String cacheBackend(){return redis==null?"memory":"redis";}
    void disableRedis(){redis=null;log.warn("Redis连接中断，使用本机缓存；多实例部署需恢复Redis后再继续。");}
    Object lock(String sid){return locks[(sid.hashCode()&0x7fffffff)%locks.length];}

    /** Daily quota, split between a global cap and a per-client cap. */
    boolean allow(int limit){return allow(limit,"local");}
    synchronized boolean allow(int limit,String client){
        String base="tx:plays:"+day();
        int clientLimit=Math.max(1,(int)Math.ceil(Math.max(1,limit)/3.0));
        if(!hit(base+":"+client,clientLimit))return false;
        return hit(base,limit);
    }
    private boolean hit(String key,int limit){
        if(redis!=null)try {Long n=redis.opsForValue().increment(key);if(n!=null&&n==1)redis.expire(key,Duration.ofDays(2));return n!=null&&n<=limit;}catch(Exception e){disableRedis();}
        Entry old=memory.get(key);int n=old==null||old.expires<System.currentTimeMillis()?1:Integer.parseInt(old.value)+1;
        memory.put(key,new Entry(""+n,System.currentTimeMillis()+172800000L));return n<=limit;
    }
    private static String day(){return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString().replace("-","");}

    /** Cheap fixed-window throttle so one client cannot spend the whole API quota in a loop. */
    boolean throttle(String key,long millis){
        if(millis<=0)return true;
        long now=System.currentTimeMillis();
        if(redis!=null)try{return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key,"1",Duration.ofMillis(millis)));}catch(Exception e){disableRedis();}
        if(throttleAt.size()>20000)throttleAt.clear();
        Long last=throttleAt.get(key);
        if(last!=null&&now-last<millis)return false;
        throttleAt.put(key,now);return true;
    }

    void save(Map<String,Object> session){save(session,sessionTtl);}
    void save(Map<String,Object> session,int ttl){
        String sid=str(session,"id"),json=write(session);long expires=System.currentTimeMillis()+Math.max(60,ttl)*1000L;
        synchronized(lock(sid)) {
            String sql=backend.equals("mysql")
                    ?"INSERT INTO tx_java_state(session_id,payload,expires_at) VALUES(?,?,?) ON DUPLICATE KEY UPDATE payload=VALUES(payload),expires_at=VALUES(expires_at)"
                    :"INSERT INTO tx_java_state(session_id,payload,expires_at) VALUES(?,?,?) ON CONFLICT(session_id) DO UPDATE SET payload=excluded.payload,expires_at=excluded.expires_at";
            db.update(sql,sid,json,expires);
        }
        memory.entrySet().removeIf(e->e.getValue().expires<System.currentTimeMillis());
        memory.put("tx:session:"+sid,new Entry(json,expires));
        if(redis!=null)try{redis.opsForValue().set("tx:session:"+sid,json,Duration.ofSeconds(Math.max(60,ttl)));}catch(Exception e){disableRedis();}
    }
    Map<String,Object> load(String sid) {
        String key="tx:session:"+sid;
        if(redis!=null)try{String raw=redis.opsForValue().get(key);if(raw!=null)return read(raw);}catch(Exception e){disableRedis();}
        Entry entry=memory.get(key);if(entry!=null&&entry.expires>System.currentTimeMillis())return read(entry.value);
        memory.remove(key);
        var rows=db.queryForList("SELECT payload FROM tx_java_state WHERE session_id=? AND expires_at>?",sid,System.currentTimeMillis());
        return rows.isEmpty()?null:read(Objects.toString(rows.get(0).get("payload")));
    }
    void turn(String sid,Map<String,Object> t) {
        String sql=backend.equals("mysql")
                ?"INSERT INTO tx_turn(session_id,idx,speaker,text,chars,intent_json) VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE text=VALUES(text),chars=VALUES(chars),intent_json=VALUES(intent_json)"
                :"INSERT INTO tx_turn(session_id,idx,speaker,text,chars,intent_json) VALUES(?,?,?,?,?,?) ON CONFLICT(session_id,idx) DO UPDATE SET text=excluded.text,chars=excluded.chars,intent_json=excluded.intent_json";
        db.update(sql,sid,t.get("idx"),t.get("speaker"),t.get("text"),chars(str(t,"text")),write(t));
    }
    void finish(Map<String,Object> s) {
        var review=map(s.get("review"));var metrics=map(review.get("metrics"));
        String title=str(map(s.get("topic_snapshot")),"title");
        transactions.executeWithoutResult(status->{
            db.update("DELETE FROM tx_session WHERE id=?",s.get("id"));
            db.update("INSERT INTO tx_session(id,topic_id,topic_title,player,started_at,ended_at,rounds,overall,grade,scores_json,metrics_json,review_json,pulled_silent) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    s.get("id"),s.get("topic_id"),title,s.get("player"),s.get("started_at"),s.get("ended_at"),s.get("round"),review.get("overall"),review.get("grade"),write(review.get("scores")),write(metrics),write(review),flag(metrics,"pulled_silent")?1:0);
        });
        if(redis!=null)try{redis.opsForZSet().add("tx:leaderboard",str(s,"player")+"|"+str(s,"topic_id"),number(review,"overall"));}catch(Exception e){disableRedis();}
    }
    List<Map<String,Object>> history(int limit){return history(limit,0);}
    List<Map<String,Object>> history(int limit,int offset) {
        return db.queryForList("SELECT id,topic_id,topic_title,player,started_at,ended_at,rounds,overall,grade FROM tx_session WHERE ended_at IS NOT NULL ORDER BY started_at DESC LIMIT ? OFFSET ?",limit,Math.max(0,offset));
    }
    /** Review snapshot that outlives the session state row. */
    Map<String,Object> review(String sid) {
        var rows=db.queryForList("SELECT review_json FROM tx_session WHERE id=?",sid);
        if(rows.isEmpty())return null;
        Object raw=rows.get(0).get("review_json");
        return raw==null||Objects.toString(raw).isBlank()?null:read(Objects.toString(raw));
    }
    List<Map<String,Object>> stats() {
        return db.queryForList("SELECT topic_id,COUNT(id) AS plays,AVG(overall) AS avg_overall FROM tx_session WHERE ended_at IS NOT NULL GROUP BY topic_id").stream().map(row->{row.put("avg_overall",round(number(row,"avg_overall"),1));return row;}).toList();
    }
    List<Map<String,Object>> leaderboard() {
        if(redis!=null)try {var tuples=redis.opsForZSet().reverseRangeWithScores("tx:leaderboard",0,4);if(tuples!=null&&!tuples.isEmpty())return tuples.stream().map(t->obj("name",t.getValue(),"score",round(t.getScore(),1))).toList();}catch(Exception e){disableRedis();}
        // Without Redis the board used to be empty; fall back to the durable table.
        return db.queryForList("SELECT player,MAX(overall) AS best FROM tx_session WHERE ended_at IS NOT NULL AND player IS NOT NULL GROUP BY player ORDER BY best DESC LIMIT 5").stream().map(r->obj("name",r.get("player"),"score",round(number(r,"best"),1))).toList();
    }
    /** Drops expired snapshots and orphaned turns so the database cannot grow without bound. */
    @Scheduled(initialDelayString="PT1M",fixedDelayString="PT6H")
    void purge() {
        try {
            long now=System.currentTimeMillis();
            db.update("DELETE FROM tx_java_state WHERE expires_at<?",now);
            db.update("DELETE FROM tx_session WHERE ended_at IS NOT NULL AND ended_at<?",(double)(now/1000L-retentionDays*86400L));
            db.update("DELETE FROM tx_turn WHERE session_id NOT IN (SELECT id FROM tx_session) AND session_id NOT IN (SELECT session_id FROM tx_java_state)");
        }catch(Exception e){log.warn("清理过期数据失败：{}",e.getMessage());}
    }
    @PreDestroy void close(){if(redisFactory!=null)redisFactory.destroy();pool.close();}
}
