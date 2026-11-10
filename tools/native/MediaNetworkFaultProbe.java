// long: 在 Android 本机制造 TCP RST，避免 ADB 转发将 reset 改成 EOF，误判原生重试策略。
import com.duanju.player.playback.LibrempegSession;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

public final class MediaNetworkFaultProbe {
    static final class FaultServer implements Closeable {
        final ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final AtomicInteger requests = new AtomicInteger();
        final List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        final Thread worker;
        FaultServer(byte[] bytes, String fault) throws IOException {
            worker = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket connection = server.accept()) {
                        connection.setSoTimeout(3000);
                        BufferedReader input = new BufferedReader(new InputStreamReader(connection.getInputStream()));
                        String line, range = null;
                        while ((line = input.readLine()) != null && !line.isEmpty())
                            if (line.startsWith("Range: bytes=")) range = line.substring("Range: bytes=".length());
                        if (range == null) throw new IOException("Range missing");
                        ranges.add(range);
                        int request = requests.incrementAndGet();
                        String[] parts = range.split("-");
                        int start = Integer.parseInt(parts[0]), end = Math.min(Integer.parseInt(parts[1]), bytes.length - 1);
                        if (fault.equals("reset-open") && request == 1) { connection.setSoLinger(true, 0); continue; }
                        OutputStream output = connection.getOutputStream();
                        if (fault.equals("503-always") || (fault.equals("503-twice") && request <= 2)) {
                            output.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
                            continue;
                        }
                        if (fault.equals("403")) {
                            output.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
                            continue;
                        }
                        int size = end - start + 1;
                        output.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + start + "-" + end + "/" + bytes.length
                            + "\r\nContent-Length: " + size + "\r\nConnection: close\r\n\r\n").getBytes());
                        if (fault.equals("reset-body") && request == 1) {
                            output.write(bytes, start, size / 2);
                            output.flush();
                            connection.setSoLinger(true, 0);
                            continue;
                        }
                        output.write(bytes, start, size - (fault.equals("truncated") ? 1 : 0));
                    } catch (IOException ignored) { /* long: 客户端拒绝或取消时允许连接退出，下一请求由同一故障计数器处理。 */ }
                }
            }, "media-local-fault");
            worker.start();
        }
        String url() { return "http://127.0.0.1:" + server.getLocalPort() + "/media"; }
        public void close() throws IOException {
            server.close();
            try { worker.join(4000); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
    }
    static String packets(String source) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        int count = 0;
        try (LibrempegSession session = new LibrempegSession()) {
            session.open(source, null, "");
            LibrempegSession.Packet packet;
            while ((packet = session.read()) != null) {
                sha.update(ByteBuffer.allocate(16).putInt(packet.track).putLong(packet.timeUs).putInt(packet.data.length).array());
                sha.update(packet.data);
                count++;
            }
        }
        return count + ":" + Base64.getEncoder().encodeToString(sha.digest());
    }
    public static void main(String[] args) throws Exception {
        byte[] original = Files.readAllBytes(Path.of(args[0]));
        int moov = 0;
        while (ByteBuffer.wrap(original, moov + 4, 4).getInt() != 0x6d6f6f76) moov += ByteBuffer.wrap(original, moov, 4).getInt();
        byte[] bytes = new byte[original.length + 700000];
        System.arraycopy(original, 0, bytes, 0, moov);
        ByteBuffer.wrap(bytes, moov, 8).putInt(700000).putInt(0x66726565);
        System.arraycopy(original, moov, bytes, moov + 700000, original.length - moov);
        String baseline = packets(args[0]);
        for (String fault : new String[]{"reset-open", "reset-body", "503-twice", "503-always", "403", "truncated", "cancel-backoff"}) {
            try (FaultServer server = new FaultServer(bytes, fault.equals("cancel-backoff") ? "503-always" : fault)) {
                boolean recovered = false;
                String error = "";
                if (fault.equals("cancel-backoff")) {
                    try (LibrempegSession session = new LibrempegSession()) {
                        Thread cancel = new Thread(() -> {
                            while (server.requests.get() == 0) {
                                try { Thread.sleep(5); } catch (InterruptedException ignored) { return; }
                            }
                            try { Thread.sleep(60); } catch (InterruptedException ignored) { return; }
                            session.cancel();
                        });
                        cancel.start();
                        try { session.open(server.url(), null, ""); throw new AssertionError("Cancel accepted"); }
                        catch (IOException expected) { error = expected.getMessage(); }
                        finally { cancel.join(); }
                        if (server.requests.get() != 1) throw new AssertionError("Cancel retried");
                    }
                } else {
                    try { recovered = packets(server.url()).equals(baseline); }
                    catch (IOException expected) { error = expected.getMessage(); }
                    boolean success = fault.startsWith("reset-") || fault.equals("503-twice");
                    if (recovered != success) throw new AssertionError(fault + ": " + error);
                    if (fault.equals("503-always") && server.requests.get() != 3) throw new AssertionError("Unbounded retry");
                    if ((fault.equals("403") || fault.equals("truncated")) && server.requests.get() != 1) throw new AssertionError("Non-retryable retried");
                    if (success && !server.ranges.get(0).equals(server.ranges.get(1))) throw new AssertionError("Retry changed offset");
                }
                System.out.println(new JSONObject().put("case", fault).put("passed", true).put("recovered", recovered).put("requests", server.requests.get()));
            }
        }
    }
}
