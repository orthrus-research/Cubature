package io.github.opencubicchunks.cubicchunks.lab;

import org.junit.Test;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class TestLabStorageFaults {
    @Test public void faultRequiresMatchingPathOperationAndThread()throws Exception{
        try(LabStorageFaults.Scope scope=LabStorageFaults.arm(Paths.get("owned-fixture"),"force")){
            assertFalse(LabStorageFaults.claim(Paths.get("player-world/region"),"force"));
            assertFalse(LabStorageFaults.claim(Paths.get("owned-fixture/file"),"rename"));
            AtomicBoolean other=new AtomicBoolean(true);Thread thread=new Thread(()->other.set(LabStorageFaults.claim(Paths.get("owned-fixture/file"),"force")));thread.start();thread.join();assertFalse(other.get());
            assertTrue(LabStorageFaults.claim(Paths.get("owned-fixture/file"),"force"));
            assertFalse(LabStorageFaults.claim(Paths.get("owned-fixture/file"),"force"));assertTrue(scope.fired);
        }
        assertFalse(LabStorageFaults.claim(Paths.get("owned-fixture/file"),"force"));
    }
    @Test public void siblingPrefixCannotMatch(){
        try(LabStorageFaults.Scope ignored=LabStorageFaults.arm(Paths.get("owned"),"force")){
            assertFalse(LabStorageFaults.claim(Paths.get("owned-player/file"),"force"));
        }
    }
    /** A fault armed with no receipt (the fault matrix) pauses under the fault kind itself; the crash driver names its boundary. */
    @Test public void aPauseReceiptNamesTheKindUnlessArmedWithAReceipt()throws Exception{
        java.nio.file.Path folder=java.nio.file.Files.createTempDirectory("lab-faults");
        for(String receipt:new String[]{null,"regions-rootWrite"}){
            java.nio.file.Path root=java.nio.file.Files.createDirectory(folder.resolve(receipt==null?"plain":"named"));
            java.util.concurrent.atomic.AtomicReference<Throwable> ended=new java.util.concurrent.atomic.AtomicReference<>();
            Thread thread=new Thread(()->{
                try(LabStorageFaults.Scope ignored=LabStorageFaults.arm(root,"pause-rootWrite",receipt)){LabStorageFaults.beforePath(root.resolve("file"),"rootWrite");}
                catch(Throwable t){ended.set(t);}
            });
            thread.start();
            java.nio.file.Path ready=root.resolve("boundary-ready.json");
            for(long deadline=System.nanoTime()+10_000_000_000L;!java.nio.file.Files.exists(ready)&&System.nanoTime()<deadline;)Thread.sleep(10);
            Thread.sleep(50);
            String text=new String(java.nio.file.Files.readAllBytes(ready),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(receipt==null?"rootWrite":receipt,new com.google.gson.Gson().fromJson(text,java.util.Map.class).get("boundary"));
            thread.interrupt();thread.join(10_000);
            assertFalse(thread.isAlive());assertTrue(String.valueOf(ended.get()),ended.get() instanceof java.io.InterruptedIOException);
        }
    }
}
