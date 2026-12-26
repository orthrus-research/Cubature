package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.lab.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentString;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** The controller kills an owned server paused at a real cubature:regions storage boundary in isolated files. */
public final class LabStorageCrash {
    public static void run(MinecraftServer server,String id,String boundary,boolean recover)throws IOException{
        if(!Boolean.getBoolean("cubiclab.storageDiagnostics")||!id.matches("[a-z0-9-]{1,48}")||!LabRegionsFixtures.CRASH.contains(boundary))throw new IllegalArgumentException("Invalid crash fixture input");
        Path root=server.getFile("cubiclab-crashes").toPath().resolve(id);
        if(!recover){Files.createDirectories(root.getParent());Files.createDirectory(root);
            if(server.getCommandManager().executeCommand(server,"save-all flush")!=1)throw new IOException("Preflight world save failed");
            Map<String,Object> input=new LinkedHashMap<>();input.put("boundary",boundary);input.put("runtime",LabData.runtime());LabData.write(root.resolve("input.json"),input);
            LabRegionsFixtures.crash(root,boundary);return;
        }
        if(!Files.isRegularFile(root.resolve("boundary-ready.json")))throw new IOException("No observed crash boundary");
        Map<String,Object> out=LabRegionsFixtures.recover(root,boundary);
        out.put("scope","New native JVM after owned-process termination; OS/page cache remain alive. This cannot prove power-loss durability.");LabData.write(root.resolve("recovery.json"),out);
        if(!Boolean.TRUE.equals(out.get("passed")))throw new IOException("Crash recovery contract failed: "+out);
        server.sendMessage(new TextComponentString("CUBICLAB_CRASH_RECOVERED id="+id+" PASS"));
    }
}
