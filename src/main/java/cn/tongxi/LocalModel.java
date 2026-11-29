package cn.tongxi;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import static cn.tongxi.Json.*;

/** One resident CPU model, serialized JSONL pipe, never a model HTTP endpoint. */
class LocalModel implements AutoCloseable {
    static final String NAME="Qwen3-4B-Instruct-2507-Q4_K_M";
    final Path home,python,worker,weights;
    final int timeout,threads,context,batch,maxTokens;
    final double temperature;
    final String disabledReason;
    volatile Map<String,Object> lastUsage=Map.of();
    static final class LocalInputException extends ModelClient.GenerationException {LocalInputException(String message){super(message);}}
    private final ReentrantLock lock=new ReentrantLock();
    private final ExecutorService reader=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"local-model-reader");t.setDaemon(true);return t;});
    private volatile Process process;
    private BufferedReader input;
    private BufferedWriter output;
    private volatile boolean closed;
    private final Object lifecycle=new Object();
    LocalModel(Config c) {
        home=c.home;
        disabledReason=c.get("LOCAL_DISABLED_REASON","");
        python=home.resolve(c.get("LOCAL_PYTHON","runtime/python/python.exe"));
        worker=home.resolve("scripts/local_worker.py");
        weights=home.resolve("models/"+NAME+".gguf");
        timeout=Math.max(10,Math.min(300,c.num("LOCAL_TIMEOUT",240)));
        threads=Math.max(1,Math.min(16,c.num("LOCAL_THREADS",Math.max(1,Math.min(6,Runtime.getRuntime().availableProcessors()-1)))));
        context=Math.max(4096,Math.min(16384,c.num("LOCAL_CONTEXT",8192)));
        batch=Math.max(64,Math.min(1024,c.num("LOCAL_BATCH",512)));
        maxTokens=Math.max(96,Math.min(256,c.num("LOCAL_MAX_TOKENS",192)));
        temperature=Math.max(.1,Math.min(1.2,Double.parseDouble(c.get("LOCAL_TEMPERATURE","0.65"))));
    }
    boolean ready(){return disabledReason.isBlank()&&!closed&&Files.isRegularFile(python)&&Files.isRegularFile(worker)&&Files.isRegularFile(weights)&&sizeValid();}
    String unavailableReason(){return ready()?"本地运行环境检查通过":disabledReason.isBlank()?"本地模型或运行库缺失/不完整，请检查完整解压与运行环境。":disabledReason;}
    private boolean sizeValid(){try{return Files.size(weights)==2497281120L;}catch(IOException e){return false;}}
    private void start() throws Exception {
        if(process!=null&&process.isAlive())return;
        if(!ready())throw new ModelClient.GenerationException("本地模型或运行库缺失/不完整，请检查 models 与 runtime；不自动切换预设台词。");
        Files.createDirectories(home.resolve("data"));
        ProcessBuilder builder=new ProcessBuilder(python.toString(),"-u",worker.toString(),"--model",weights.toString(),"--threads",""+threads,"--context",""+context,"--batch",""+batch,"--temperature",""+temperature);
        builder.directory(home.toFile()).redirectError(ProcessBuilder.Redirect.appendTo(home.resolve("data/local-model.log").toFile()));
        builder.environment().put("PYTHONUTF8","1");
        builder.environment().remove("LLM_API_KEY");
        builder.environment().put("PATH",home.resolve("runtime/native")+File.pathSeparator+builder.environment().getOrDefault("PATH",""));
        synchronized(lifecycle) {
            if(closed||Thread.currentThread().isInterrupted())throw new IOException("local worker cancelled");
            process=builder.start();
            input=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8));
            output=new BufferedWriter(new OutputStreamWriter(process.getOutputStream(),StandardCharsets.UTF_8));
        }
        var ready=readLine();
        if(!"ready".equals(str(ready,"event")))throw new IOException("worker initialization failed");
    }
    private Map<String,Object> readLine() throws Exception {
        String line=input.readLine();
        if(line==null)throw new EOFException("worker exited");
        if(line.length()>160000)throw new IOException("worker response too long");
        return read(line);
    }
    String generate(List<Map<String,Object>> messages,int maximum) {
        if(!lock.tryLock())throw new ModelClient.GenerationException("本地模型正在生成另一条发言，请等待完成后重试。");
        Future<String> task=null;
        try {
            if(closed)throw new IllegalStateException("closed");
            task=reader.submit(()->{
                start();
                String id=UUID.randomUUID().toString();
                output.write(write(obj("id",id,"action","generate","messages",messages,"max_tokens",maximum)));output.newLine();output.flush();
                var result=readLine();
                if(!id.equals(str(result,"id")))throw new IOException("worker response id mismatch");
                if(!flag(result,"ok")) {
                    if(flag(result,"recoverable"))throw new LocalInputException("本地生成失败："+str(result,"error"));
                    throw new ModelClient.GenerationException("本地生成失败："+str(result,"error"));
                }
                lastUsage=result.get("usage") instanceof Map<?,?>?Map.copyOf(map(result.get("usage"))):Map.of();
                LoggerFactory.getLogger(LocalModel.class).debug("本地推理统计 {}",lastUsage);
                return str(result,"text");
            });
            return task.get(timeout,TimeUnit.SECONDS);
        }catch(Exception e){
            Throwable cause=e instanceof ExecutionException?e.getCause():e;
            if(cause instanceof LocalInputException g)throw g;
            if(task!=null)task.cancel(true);stop();
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            if(cause instanceof ModelClient.GenerationException g)throw g;
            throw new ModelClient.GenerationException(e instanceof TimeoutException?"本地模型生成超时，进程已回收；请重试或缩短场景。":"本地模型启动或通信失败，请查看 data/local-model.log；不会回退到预设台词。");
        }finally{lock.unlock();}
    }
    private void stop(){synchronized(lifecycle){Process p=process;if(p!=null){p.destroyForcibly();try{p.waitFor(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}}process=null;}}
    @PreDestroy public void close(){closed=true;stop();reader.shutdownNow();}
}
