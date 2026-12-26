package io.github.opencubicchunks.cubicchunks.lab;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** Faults require both a thread-owned scope and an exact registered fixture directory. */
public final class LabStorageFaults {
    private static final Map<Object,Path> regions=Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Scope> active=new ThreadLocal<>();
    public static void register(Object region,Path file){regions.put(region,file.toAbsolutePath().normalize());}
    public static String regionPath(Object region){Path path=regions.get(region);return path==null?null:path.toString();}
    public static Scope arm(Path directory,String kind){return arm(directory,kind,null);}
    /** @param receipt the boundary name a pause writes to boundary-ready.json, as the controller asked for it; null for the fault kind itself */
    public static Scope arm(Path directory,String kind,String receipt){
        if(active.get()!=null)throw new IllegalStateException("Nested storage fault scope");
        Scope scope=new Scope(directory.toAbsolutePath().normalize(),kind,receipt);active.set(scope);return scope;
    }
    public static void beforePath(Path path,String kind)throws IOException{
        if(claim(path,kind))throw new IOException("Lab injected "+kind+" at "+path);
        if(claim(path,"pause-"+kind)){
            Scope scope=active.get();Map<String,Object> ready=new LinkedHashMap<>();ready.put("boundary",scope.receipt!=null?scope.receipt:kind);ready.put("path",path.toString());
            ready.put("scope","Fixture thread paused before this operation; controller may terminate only its owned server process. OS remains running.");
            LabData.write(scope.directory.resolve("boundary-ready.json"),ready);
            long deadline=System.nanoTime()+90000000000L;
            while(System.nanoTime()<deadline){
                java.util.concurrent.locks.LockSupport.parkNanos(100000000L);
                // Only a test interrupts a paused fixture; the controller ends the whole process instead.
                if(Thread.interrupted())throw new java.io.InterruptedIOException("Paused fixture interrupted at "+kind);
            }
            throw new IOException("Crash controller did not terminate the fixture within 90 seconds");
        }
    }
    static boolean claim(Path path,String kind){
        Scope scope=active.get();if(scope==null||!path.toAbsolutePath().normalize().startsWith(scope.directory))return false;
        for(Fault fault:scope.faults){
            if(!fault.kind.equals(kind)||fault.fired>=fault.times)continue;
            if(++fault.seen<fault.at)return false;
            fault.fired++;scope.fired=true;return true;
        }
        return false;
    }
    /**
     * A scope's faults: kinds separated by {@code +}, each fired once at its first occurrence, or {@code kind@n} at
     * its n-th, or {@code kind*n} at n occurrences in a row. {@code commitForce+manifestForce*2} fails the first
     * region force and the next two manifest forces.
     */
    public static final class Scope implements AutoCloseable {
        final Path directory;final String kind,receipt;final List<Fault> faults=new ArrayList<>();public boolean fired;
        Scope(Path directory,String kind,String receipt){
            this.directory=directory;this.kind=kind;this.receipt=receipt;
            for(String part:kind.split("\\+"))faults.add(Fault.parse(part));
        }
        /** How often the fault of this kind fired. */
        public int fired(String kind){for(Fault fault:faults)if(fault.kind.equals(kind))return fault.fired;return 0;}
        public void close(){if(active.get()!=this)throw new IllegalStateException("Wrong fault owner");active.remove();}
    }
    static final class Fault {
        final String kind;final int at,times;int seen,fired;
        Fault(String kind,int at,int times){this.kind=kind;this.at=at;this.times=times;}
        static Fault parse(String part){
            int star=part.indexOf('*'),sign=part.indexOf('@');
            if(star>0)return new Fault(part.substring(0,star),1,Integer.parseInt(part.substring(star+1)));
            if(sign>0)return new Fault(part.substring(0,sign),Integer.parseInt(part.substring(sign+1)),1);
            return new Fault(part,1,1);
        }
    }
}
