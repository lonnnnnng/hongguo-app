// SPDX-License-Identifier: GPL-3.0-only
package com.duanju.player.playback;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** long: 每个加载任务持有独立 native 会话；取消只撤销句柄，在途调用仍保有安全的引用。 */
public final class LibrempegSession implements Closeable {
    static { System.loadLibrary("hongguo_bvc2"); }
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "media-native-interrupt");
        thread.setDaemon(true);
        return thread;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    private final AtomicLong handle = new AtomicLong(nativeCreate());

    private interface Operation<T> { T run(long id) throws IOException; }

    private <T> T call(Operation<T> operation) throws IOException {
        long id = handle.get();
        Thread caller = Thread.currentThread();
        if (id == 0 || caller.isInterrupted()) throw new IOException("媒体任务已取消");
        // long: Media3 Loader 通过 Thread.interrupt 取消，JNI 阻塞期间必须将它转为 AVIO interrupt。
        var watch = TIMER.scheduleAtFixedRate(() -> { if (caller.isInterrupted()) nativeCancel(id); }, 0, 20, TimeUnit.MILLISECONDS);
        try {
            T result = operation.run(id);
            if (handle.get() != id || caller.isInterrupted()) throw new IOException("媒体任务已取消");
            return result;
        } finally { watch.cancel(false); }
    }

    public void open(String url, String spade, String caFile) throws IOException {
        call(id -> { nativeOpen(id, url, spade, caFile); return null; });
    }
    public void open(String url, String spade, String caFile, RangeCache cache, boolean background) throws IOException {
        call(id -> { nativeOpenCached(id, url, spade, caFile, cache == null ? 0 : cache.id(), background); return null; });
    }
    public String completeCache() throws IOException { return call(LibrempegSession::nativeCompleteCache); }
    public static void allowBackground(boolean allowed) { nativeAllowBackground(allowed); }

    /** long: 一个播放源跨 seek 共享分段，原生会话保有引用，关闭拥有者不会提前删除在途读取的文件。 */
    public static final class RangeCache implements Closeable {
        private final AtomicLong handle;
        public RangeCache(String path, String url) throws IOException {
            // long: 单集缓存不再受用户配置的容量上限约束；保留 long 类型最大值作原生接口边界。
            handle = new AtomicLong(nativeCacheCreate(path, url, Long.MAX_VALUE));
        }
        private long id() throws IOException {
            long id = handle.get();
            if (id == 0) throw new IOException("播放缓存已关闭");
            return id;
        }
        public long[] status() throws IOException { return nativeCacheStatus(id()); }
        @Override public void close() { long id = handle.getAndSet(0); if (id != 0) nativeCacheClose(id); }
    }
    public String metadata() throws IOException { return call(LibrempegSession::nativeMetadata); }
    public Packet read() throws IOException { return call(LibrempegSession::nativeRead); }
    public void seek(long timeUs) throws IOException { call(id -> { nativeSeek(id, timeUs); return null; }); }
    public void remux(String target) throws IOException { call(id -> { nativeRemux(id, target); return null; }); }
    public void cancel() { long id = handle.get(); if (id != 0) nativeCancel(id); }
    @Override public void close() { long id = handle.getAndSet(0); if (id != 0) nativeClose(id); }

    public static final class Packet {
        public final int track;
        public final long timeUs;
        public final int flags;
        public final byte[] data;
        public Packet(int track, long timeUs, int flags, byte[] data) {
            this.track = track; this.timeUs = timeUs; this.flags = flags; this.data = data;
        }
    }
    private static native long nativeCreate();
    private static native void nativeOpenCached(long id, String url, String spade, String caFile, long cache, boolean background) throws IOException;
    private static native String nativeCompleteCache(long id) throws IOException;
    private static native long nativeCacheCreate(String path, String url, long limit) throws IOException;
    private static native long[] nativeCacheStatus(long id) throws IOException;
    private static native void nativeCacheClose(long id);
    private static native void nativeAllowBackground(boolean allowed);
    private static native void nativeOpen(long id, String url, String spade, String caFile) throws IOException;
    private static native String nativeMetadata(long id) throws IOException;
    private static native Packet nativeRead(long id) throws IOException;
    private static native void nativeSeek(long id, long timeUs) throws IOException;
    private static native void nativeRemux(long id, String target) throws IOException;
    private static native void nativeCancel(long id);
    private static native void nativeClose(long id);
}
