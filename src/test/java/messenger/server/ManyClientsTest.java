package messenger.server;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import messenger.db.DaoTestSupport;
import messenger.db.MessageDao;
import messenger.db.UserDao;
import org.junit.jupiter.api.RepeatedTest;
import static org.junit.jupiter.api.Assertions.*;

public class ManyClientsTest extends DaoTestSupport {
    private static final int PORT = 5555;
    private static final int CLIENTS = 10;
    private static final int MESSAGES_PER_CLIENT = 100;

    @RepeatedTest(5)
    void everyClientReceivesEveryStoredMessage() throws Exception {
        var users = new UserDao(db);
        Set<String> expected = new HashSet<>();
        for (int client = 0; client < CLIENTS; client++) {
            String username = "user" + client;
            users.register(username, "pass");
            for (int message = 0; message < MESSAGES_PER_CLIENT; message++) {
                expected.add(username + ": message-" + message);
            }
        }

        var peers = new ArrayList<Socket>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Void> server = workers.submit(() -> {
                new ChatServer(PORT, db).start();
                return null;
            });
            try {
                var start = new CountDownLatch(1);
                var readyToQuit = new CyclicBarrier(CLIENTS);
                var results = new ArrayList<Future<Set<String>>>();
                for (int i = 0; i < CLIENTS; i++) {
                    Socket socket = connect(server);
                    peers.add(socket);
                    socket.setSoTimeout(10_000);
                    var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    var out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
                    String username = "user" + i;
                    out.println("LOGIN " + username + " pass");
                    String welcome = "OK Welcome " + username + "! You are in general. " + peers.size() + " online here.";
                    assertEquals(welcome, in.readLine());
                    results.add(workers.submit(() -> sendAndReceiveMessages(in, out, start, readyToQuit)));
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                start.countDown();
                for (var result : results) {
                    long remaining = deadline - System.nanoTime();
                    assertEquals(expected, result.get(remaining, TimeUnit.NANOSECONDS));
                }
                assertEquals(expected.size(), new MessageDao(db).count());
            } finally {
                server.cancel(true);
                workers.shutdownNow();
                for (Socket peer : peers) {
                    peer.close();
                }
            }
        }
    }

    private static Set<String> sendAndReceiveMessages(BufferedReader in, PrintWriter out, CountDownLatch start,
                                                       CyclicBarrier readyToQuit) throws Exception {
        start.await();
        for (int i = 0; i < MESSAGES_PER_CLIENT; i++) {
            out.println("MSG message-" + i);
        }
        out.println("USERS");
        Set<String> received = new HashSet<>();
        String line;
        while ((line = in.readLine()) != null) {
            if (line.startsWith("MSG ")) {
                assertTrue(line.matches("MSG \\[\\d{2}:\\d{2}\\] .+"));
                String senderAndText = line.substring(line.indexOf("] ") + 2);
                assertTrue(received.add(senderAndText), "Duplicate: " + line);
            } else if (line.startsWith("OK Online: ")) {
                readyToQuit.await(10, TimeUnit.SECONDS);
                out.println("QUIT");
            } else if (line.equals("OK Bye!")) {
                return received;
            } else {
                assertTrue(line.startsWith("INFO "), line);
            }
        }
        throw new EOFException("Disconnected before QUIT acknowledgement");
    }

    private static Socket connect(Future<Void> server) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (true) {
            if (server.isDone()) {
                server.get();
            }
            try {
                return new Socket("127.0.0.1", PORT);
            } catch (ConnectException e) {
                if (System.nanoTime() >= deadline) {
                    throw e;
                }
                Thread.sleep(20);
            }
        }
    }
}
