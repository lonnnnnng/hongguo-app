// long: 仅在显式设备验收时运行，读取 APK 中真实 JNI；媒体与密钥只放在设备临时测试目录。
import com.duanju.player.playback.LibrempegSession;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.net.ssl.*;
import org.json.*;

public final class MediaJniProbe {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        String mode = args[1];
        String location = args[2].endsWith(".url.txt") ? new String(Files.readAllBytes(Path.of(args[2])), java.nio.charset.StandardCharsets.UTF_8).trim() : args[2];
        String spade = args[3].equals("-") ? null : new String(Files.readAllBytes(Path.of(args[3])), java.nio.charset.StandardCharsets.UTF_8).trim();
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        TreeSet<String> roots = new TreeSet<>();
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager trust) for (var cert : trust.getAcceptedIssuers()) roots.add(Base64.getEncoder().encodeToString(cert.getEncoded()));
        }
        StringBuilder pem = new StringBuilder();
        for (String cert : roots) {
            pem.append("-----BEGIN CERTIFICATE-----\n");
            for (int i = 0; i < cert.length(); i += 64) pem.append(cert, i, Math.min(cert.length(), i + 64)).append('\n');
            pem.append("-----END CERTIFICATE-----\n");
        }
        Path ca = root.resolve("android-roots.pem");
        Files.write(ca, pem.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        try (LibrempegSession session = new LibrempegSession()) {
            if (mode.equals("cancel-open") || mode.equals("close-open")) {
                Thread caller = Thread.currentThread();
                long started = System.nanoTime();
                Thread cancel = new Thread(() -> {
                    try { Thread.sleep(200); } catch (InterruptedException ignored) { }
                    if (mode.equals("cancel-open")) caller.interrupt(); else session.close();
                });
                cancel.start();
                boolean rejected = false;
                try { session.open(location, spade, ca.toString()); }
                catch (IOException expected) { rejected = true; }
                finally { Thread.interrupted(); cancel.join(); }
                if (!rejected) throw new AssertionError("Cancelled native open succeeded");
                System.out.println(new JSONObject().put("cancelled", true).put("elapsedMs", (System.nanoTime() - started) / 1_000_000));
                return;
            }
            session.open(location, spade, ca.toString());
            JSONObject meta = new JSONObject(session.metadata());
            System.out.println(new JSONObject().put("metadata", meta).put("trustedRoots", roots.size()));
            if (mode.equals("remux")) {
                session.remux(args[4]);
                try (RandomAccessFile output = new RandomAccessFile(args[4], "rw")) { output.getFD().sync(); }
                System.out.println(new JSONObject().put("remuxBytes", Files.size(Path.of(args[4]))));
            } else {
                if (args.length > 4) session.seek(Long.parseLong(args[4]));
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                LibrempegSession.Packet packet;
                while ((packet = session.read()) != null) {
                    byte[] digest = sha.digest(packet.data);
                    StringBuilder hex = new StringBuilder();
                    for (byte b : digest) hex.append(String.format("%02x", b));
                    System.out.println(new JSONObject().put("packet", packet.track).put("ptsUs", packet.timeUs)
                        .put("size", packet.data.length).put("sha256", hex.toString()));
                }
            }
        }
    }
}
