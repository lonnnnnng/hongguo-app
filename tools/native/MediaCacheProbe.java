// long: 真机只执行 APK 原生库验收，不操作播放界面；请求由手机本地服务器计数，验证 JNI 分段确实复用。
import com.duanju.player.playback.LibrempegSession;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

public final class MediaCacheProbe {
    private static byte[] digest(Path path) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (LibrempegSession session = new LibrempegSession()) {
            session.open(path.toString(), null, "");
            LibrempegSession.Packet packet;
            while ((packet = session.read()) != null) {
                sha.update(ByteBuffer.allocate(16).putInt(packet.track).putLong(packet.timeUs).putInt(packet.flags).array());
                sha.update(packet.data);
            }
        }
        return sha.digest();
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        for (int episode : new int[]{47, 48, 49}) {
            byte[] encrypted = Files.readAllBytes(root.resolve("episode" + episode + "-encrypted.mp4"));
            String spade = Files.readString(root.resolve("episode" + episode + ".spade.txt")).trim();
            Path raw = Files.createTempFile(root, "range-", ".tmp");
            Path output = root.resolve("episode" + episode + "-cached.mp4");
            try (MediaNetworkFaultProbe.FaultServer server = new MediaNetworkFaultProbe.FaultServer(encrypted, "none")) {
                String url = "http://127.0.0.1:" + server.server.getLocalPort() + "/video";
                LibrempegSession.allowBackground(true);
                try (LibrempegSession.RangeCache cache = new LibrempegSession.RangeCache(raw.toString(), url, 64 * 1024 * 1024)) {
                    try (LibrempegSession playback = new LibrempegSession()) {
                        playback.open(url, spade, "", cache, false);
                        for (int i = 0; i < 12; ++i) playback.read();
                        playback.seek(17_300_000); playback.read();
                    }
                    try (LibrempegSession filler = new LibrempegSession()) {
                        filler.open(url, spade, "", cache, true);
                        if (!filler.completeCache().equals(raw.toString())) throw new AssertionError("Wrong raw path");
                    }
                    long[] progress = cache.status();
                    if (progress[0] != encrypted.length || progress[1] != encrypted.length || progress[2] != 0)
                        throw new AssertionError("Cache coverage incomplete");
                    LibrempegSession.allowBackground(false);
                    try (LibrempegSession offline = new LibrempegSession()) {
                        offline.open(raw.toString(), spade, "", cache, false);
                        offline.remux(output.toString());
                    }
                    if (!Arrays.equals(digest(output), digest(root.resolve("episode" + episode + "-kotlin-clear.mp4"))))
                        throw new AssertionError("Remux packet digest differs");
                    int expected = (encrypted.length + 524287) / 524288;
                    if (server.requests.get() != expected || new HashSet<>(server.ranges).size() != expected)
                        throw new AssertionError("Duplicate Range download: " + server.requests);
                    System.out.println(new JSONObject().put("episode", episode).put("passed", true)
                        .put("requests", server.requests.get()).put("sourceBytes", encrypted.length).put("cacheBytes", Files.size(output)));
                }
                if (Files.exists(raw)) throw new AssertionError("Raw cache leaked after close");
            }
        }
    }
}
