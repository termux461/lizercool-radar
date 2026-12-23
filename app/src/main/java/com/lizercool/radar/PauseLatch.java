package com.lizercool.radar;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** A deny-only, credential-free stop intent independent of AndroidKeyStore. */
final class PauseLatch {
    static final String FILE_NAME="radar-stop.v1";
    private static final WeakHashMap<Context,Epoch> STATES=new WeakHashMap<>();
    private static final class Epoch {
        final AtomicLong requested=new AtomicLong();
        volatile long resumed;
    }
    private static synchronized Epoch epoch(Context c) {
        return STATES.computeIfAbsent(c,ignored->new Epoch());
    }
    private PauseLatch(){}
    /** Must precede cancellation and disk I/O. Survives a temporarily unavailable directory in this process. */
    static void signal(Context c){epoch(c).requested.incrementAndGet();}
    static long stamp(Context c){return epoch(c).requested.get();}
    private static Path path(Context c) throws IOException {
        File dir=c.getNoBackupFilesDir();
        if(dir==null || !Files.readAttributes(dir.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isDirectory())
            throw new IOException("Stop storage unavailable");
        return dir.toPath().resolve(FILE_NAME);
    }
    private static void syncDir(Path p) throws Exception {
        FileDescriptor fd=Os.open(p.getParent().toString(),OsConstants.O_RDONLY,0);
        try{Os.fsync(fd);}finally{Os.close(fd);}
    }
    static void persist(Context c) throws Exception {
        Path p=path(c);
        try{Files.createFile(p);}catch(FileAlreadyExistsException already){}
        if(!Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isRegularFile())
            throw new IOException("Invalid stop marker");
        try(FileChannel channel=FileChannel.open(p,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            channel.force(true);
        }
        syncDir(p);
    }
    // Called under SecureStore's lock. Any existing or unreadable entry denies measurement.
    // Retry persisting an in-memory stop if the private directory becomes accessible again.
    static boolean denied(Context c){
        Epoch e=epoch(c);
        boolean pending=e.requested.get()!=e.resumed;
        try {
            Path p=path(c);
            try {
                Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                return true;
            }catch(NoSuchFileException absent){
                if(pending)persist(c);
                return pending;
            }
        }catch(Exception unavailable){return true;}
    }
    /** Only explicit resume, after the encrypted consent transaction has been made durable. */
    static void release(Context c,long expected) throws Exception {
        Epoch e=epoch(c);
        if(e.requested.get()!=expected)throw new IOException("A newer stop was requested");
        Path p=path(c);
        try {
            if(!Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isRegularFile())
                throw new IOException("Invalid stop marker");
            Files.delete(p);
            syncDir(p);
        }catch(NoSuchFileException absent){}
        e.resumed=expected;
        if(e.requested.get()!=expected)throw new IOException("A newer stop was requested");
    }
}
