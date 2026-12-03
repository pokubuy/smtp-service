package org.pokubuy.notifications;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class TestSmtpServer implements Closeable {
    private final ServerSocket server;
    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final AtomicInteger transientFailures = new AtomicInteger();

    TestSmtpServer() {
        try {
            server = new ServerSocket(0, 16, InetAddress.ofLiteral("127.0.0.1"));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        Thread.startVirtualThread(this::serve);
    }

    int port() {
        return server.getLocalPort();
    }

    String nextMessage() throws InterruptedException {
        return messages.poll(5, TimeUnit.SECONDS);
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(5000);
                handle(socket);
            } catch (IOException exception) {
                if (!server.isClosed()) {
                    throw new UncheckedIOException(exception);
                }
            }
        }
    }

    private void handle(Socket socket) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        var writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
        reply(writer, "220 test-smtp ESMTP");
        for (String line; (line = reader.readLine()) != null; ) {
            if (line.equals("QUIT")) {
                reply(writer, "221 Closing");
                return;
            }
            if (line.equals("DATA")) {
                reply(writer, "354 End with dot");
                var message = new StringBuilder();
                while ((line = reader.readLine()) != null && !line.equals(".")) {
                    message.append(line).append("\r\n");
                }
                messages.add(message.toString());
            }
            if (line == null) {
                return;
            }
            if (line.startsWith("RCPT TO:<reject@") || line.startsWith("RCPT TO:<exhaust@")) {
                reply(writer, line.startsWith("RCPT TO:<reject@") ? "550 Mailbox unknown" : "451 Try later");
            } else if (line.startsWith("RCPT TO:<retry@") && transientFailures.getAndIncrement() < 2) {
                reply(writer, "451 Try later");
            } else {
                reply(writer, "250 OK");
            }
        }
    }

    private static void reply(BufferedWriter writer, String response) throws IOException {
        writer.write(response + "\r\n");
        writer.flush();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
