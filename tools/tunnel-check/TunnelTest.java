import com.jcraft.jsch.*;
import java.io.*;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.Base64;

/** Mirrors the app's SshTunnel: TOFU pinning + loopback forward + HTTP probe. */
public class TunnelTest {

    static class Pinned implements HostKeyRepository {
        final String pinned;
        String observed = "";
        String type = "";
        boolean pinnedNow = false;
        Pinned(String p) { pinned = p; }

        public int check(String host, byte[] key) {
            if (key == null) return NOT_INCLUDED;
            observed = fp(key);
            if (pinned == null || pinned.isEmpty()) { pinnedNow = true; return OK; }
            return pinned.equals(observed) ? OK : CHANGED;
        }
        public void add(HostKey hk, UserInfo ui) {
            if (hk == null) return;
            type = hk.getType();
            if (observed.isEmpty()) {
                try { observed = fp(Base64.getDecoder().decode(hk.getKey())); } catch (Exception ignored) {}
            }
        }
        public void remove(String h, String t) {}
        public void remove(String h, String t, byte[] k) {}
        public String getKnownHostsRepositoryID() { return "hermes-pinned"; }
        public HostKey[] getHostKey() { return new HostKey[0]; }
        public HostKey[] getHostKey(String h, String t) { return new HostKey[0]; }
    }

    static String fp(byte[] key) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(key);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(d);
        } catch (Exception e) { return "err"; }
    }

    public static void main(String[] args) throws Exception {
        String keyFile = args[0];
        String pinned = args.length > 1 && !args[1].equals("-") ? args[1] : null;

        JSch jsch = new JSch();
        jsch.addIdentity(keyFile);
        Pinned repo = new Pinned(pinned);
        jsch.setHostKeyRepository(repo);

        Session s = jsch.getSession("root", "127.0.0.1", 2222);
        boolean havePin = pinned != null && !pinned.isEmpty();
        s.setConfig("StrictHostKeyChecking", havePin ? "yes" : "no");
        s.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive");
        s.setServerAliveInterval(20000);
        try {
            s.connect(15000);
        } catch (Exception e) {
            System.out.println("CONNECT_FAILED: " + e.getMessage());
            System.out.println("OFFERED: " + repo.observed);
            System.exit(3);
        }

        int local = -1;
        for (int candidate : new int[]{0, 18642, 18643}) {
            try { local = s.setPortForwardingL("127.0.0.1", candidate, "127.0.0.1", 18642); break; }
            catch (Exception ignored) {}
        }
        System.out.println("TUNNEL_LOCAL_PORT: " + local);
        System.out.println("FINGERPRINT: " + repo.observed);
        System.out.println("TYPE: " + (s.getHostKey() != null ? s.getHostKey().getType() : repo.type));
        System.out.println("JUST_PINNED: " + repo.pinnedNow);

        try (Socket sock = new Socket("127.0.0.1", local)) {
            sock.setSoTimeout(5000);
            sock.getOutputStream().write("GET /health HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes());
            sock.getOutputStream().flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream()));
            String line; StringBuilder body = new StringBuilder();
            while ((line = r.readLine()) != null) body.append(line).append('\n');
            System.out.println("HTTP_OK: " + body.toString().contains("200"));
            System.out.println("BODY: " + body.toString().replace("\n", " ").trim());
        }
        s.disconnect();
    }
}
