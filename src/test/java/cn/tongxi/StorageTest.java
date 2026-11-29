package cn.tongxi;

import org.junit.jupiter.api.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class StorageTest {
    Config isolated() throws Exception {
        String previous=System.getProperty("tongxi.home");
        try{
            System.setProperty("tongxi.home",Files.createTempDirectory("tongxi-storage-test-").toString());
            Config c=new Config();c.values.clear();return c;
        } finally {
            if(previous==null)System.clearProperty("tongxi.home");else System.setProperty("tongxi.home",previous);
        }
    }
    @Test void throttleBlocksBurstsPerClient() throws Exception {
        var store=new Storage(isolated());
        try {
            assertTrue(store.throttle("rl:a",250),"首次请求应通过");
            assertFalse(store.throttle("rl:a",250),"紧接着的请求应被拦下");
            assertTrue(store.throttle("rl:b",250),"不同客户端互不影响");
            assertTrue(store.throttle("rl:c",0),"间隔设为0表示关闭限流");
            Thread.sleep(300);
            assertTrue(store.throttle("rl:a",250),"过了窗口应恢复");
        } finally { store.close(); }
    }
    @Test void dailyQuotaIsSplitPerClient() throws Exception {
        var store=new Storage(isolated());
        try {
            // limit/3 是单客户端额度，因此 limit=30 时一个客户端最多 10 次。
            for(int i=0;i<10;i++)assertTrue(store.allow(30,"a"),"第 "+(i+1)+" 次应通过");
            assertFalse(store.allow(30,"a"),"单个客户端不应耗尽全局额度");
            assertTrue(store.allow(30,"b"),"其他客户端仍可开局");
        } finally { store.close(); }
    }
    @Test void finishedSessionsKeepALongerTtlThanActiveOnes() throws Exception {
        var store=new Storage(isolated());
        try {
            assertTrue(store.endedTtl>store.sessionTtl,"结束场次应比进行中场次保留更久");
        } finally { store.close(); }
    }
}
