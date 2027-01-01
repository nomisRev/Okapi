import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

class Probe {
    public static void main(String[] args) throws Exception {
        try (var server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
             var client = HttpClient.newHttpClient()) {
            var uri = URI.create("ws://localhost:" + server.getLocalPort() + "/chat");
            var result = client.newWebSocketBuilder()
                .header("DPoP", "one-use-placeholder")
                .buildAsync(uri, new WebSocket.Listener() {});

            server.setSoTimeout(3000);
            for (int attempt = 1; attempt <= 2; attempt++) {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    System.out.println("Attempt " + attempt + " " + in.readLine());
                    for (String line; (line = in.readLine()) != null && !line.isEmpty();) {
                        if (line.startsWith("DPoP:")) System.out.println(line);
                    }
                    // The peer received the whole request. Close without responding.
                } catch (java.net.SocketTimeoutException timeout) {
                    break;
                }
            }
            result.handle((socket, error) -> error).get(5, TimeUnit.SECONDS);
        }
    }
}
