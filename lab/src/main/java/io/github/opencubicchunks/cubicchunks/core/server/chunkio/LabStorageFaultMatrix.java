package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * The cubature:regions storage in isolated directories, one injected boundary per directory; and format 1.1's round
 * cases. The disk-full case runs only when {@code cubiclab.btrfsFaultDir} names a folder on a small btrfs file system
 * of its own, which the case fills; otherwise it is listed as skipped.
 */
public final class LabStorageFaultMatrix {
    private final List<Map<String,Object>> cases=new ArrayList<>();
    private final Map<String,Object> skipped=new LinkedHashMap<>();
    public LabStorageFaultMatrix(Path root)throws IOException{
        if(!Boolean.getBoolean("cubiclab.storageDiagnostics"))throw new IllegalStateException("Fault matrix requires storage diagnostic hooks");
        for(String kind:LabRegionsFixtures.MATRIX)cases.add(LabRegionsFixtures.matrixCase(root.resolve("regions-"+kind),kind));
        for(String kind:LabRegionsFixtures.ROUND_MATRIX)cases.add(LabRegionsFixtures.roundCase(root.resolve("regions-"+kind),kind));
        String btrfs=System.getProperty(LabRegionsFixtures.BTRFS_PROPERTY);
        if(btrfs==null||btrfs.isEmpty()){skipped.put(LabRegionsFixtures.DISK_FULL_BTRFS,"no "+LabRegionsFixtures.BTRFS_PROPERTY+" given");return;}
        Path folder=Paths.get(btrfs).resolve("regions-"+LabRegionsFixtures.DISK_FULL_BTRFS);
        if(!"btrfs".equals(Files.getFileStore(Files.createDirectories(folder.getParent())).type()))throw new IOException(LabRegionsFixtures.BTRFS_PROPERTY+" is not on btrfs: "+btrfs);
        try{cases.add(LabRegionsFixtures.diskFullCase(folder));}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException("Disk-full case interrupted");}
    }
    /** The cubature:regions storage's cases, without the disk-full case. */
    public static int caseCount(){return LabRegionsFixtures.MATRIX.size()+LabRegionsFixtures.ROUND_MATRIX.size();}
    public Map<String,Object> summary(){Map<String,Object> out=new LinkedHashMap<>();out.put("cases",cases);out.put("skipped",skipped);out.put("harnessPassed",cases.size()>=caseCount());out.put("scope","The cubature:regions storage in isolated directories, faulted through its probe with its forces on the fixture thread: operation exceptions and partial writes with orderly close/reopen, not process crash or power loss. Disk-full is an injected IOException at a record write, not exhaustion of the host disk; disk-full-btrfs, when run, fills a small btrfs loop file system of its own. Reopen observations describe engine behavior and are not promoted to durability guarantees.");return out;}
}
