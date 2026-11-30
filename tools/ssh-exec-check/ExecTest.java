import com.jcraft.jsch.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Mirrors the app's SSH-exec transport: run hermes, feed stdin, stream stdout lines. */
public class ExecTest {
    public static void main(String[] args) throws Exception {
        String keyFile = args[0];
        String query = args[1];
        long t0 = System.currentTimeMillis();

        JSch jsch = new JSch();
        jsch.addIdentity(keyFile);
        Session s = jsch.getSession("root", "127.0.0.1", 2222);
        s.setConfig("StrictHostKeyChecking", "no");
        s.setConfig("PreferredAuthentications", "publickey");
        s.connect(15000);
        System.out.println("[" + (System.currentTimeMillis() - t0) + "ms] connected");

        // 1. resolve the binary the way the app does
        String bin = run(s, "sh -lc 'command -v hermes 2>/dev/null || command -v hermes-agent 2>/dev/null'", null, t0);
        bin = bin.trim();
        System.out.println("[" + (System.currentTimeMillis() - t0) + "ms] bin=" + bin);

        // 2. one turn, streaming
        String cmd = "'" + bin + "' chat --format stream-json --oneshot --query-file -";
        int code = runStreaming(s, cmd, query, t0);
        s.disconnect();
        System.out.println("exit=" + code);
    }

    static String run(Session s, String cmd, String stdin, long t0) throws Exception {
        StringBuilder out = new StringBuilder();
        runChannel(s, cmd, stdin, t0, line -> out.append(line).append('\n'));
        return out.toString();
    }

    static int runStreaming(Session s, String cmd, String stdin, long t0) throws Exception {
        final int[] code = {-1};
        runChannel(s, cmd, stdin, t0, line -> System.out.println("[" + (System.currentTimeMillis() - t0) + "ms] " + abbreviate(line)));
        return code[0];
    }

    interface LineSink { void accept(String line); }

    static int runChannel(Session s, String cmd, String stdin, long t0, LineSink sink) throws Exception {
        ChannelExec ch = (ChannelExec) s.openChannel("exec");
        ch.setCommand(cmd);
        ch.setPty(false);
        if (stdin != null) ch.setInputStream(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)));
        InputStream err = ch.getErrStream();
        ch.connect(15000);
        Thread et = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(err, StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) {
                    if (!l.isBlank()) System.out.println("   [stderr " + (System.currentTimeMillis() - t0) + "ms] " + abbreviate(l));
                }
            } catch (IOException ignored) {}
        });
        et.setDaemon(true);
        et.start();

        try (BufferedReader r = new BufferedReader(new InputStreamReader(ch.getInputStream(), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) sink.accept(l);
        }
        et.join(2000);
        int code = ch.getExitStatus();
        long deadline = System.currentTimeMillis() + 3000;
        while (code < 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            code = ch.getExitStatus();
        }
        ch.disconnect();
        return code;
    }

    static String abbreviate(String s) {
        return s.length() > 180 ? s.substring(0, 180) + "…" : s;
    }
}