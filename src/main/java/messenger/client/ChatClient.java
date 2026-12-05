package messenger.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class ChatClient {
    public static void main(String[] args) {
        try (Socket socket = new Socket("localhost", 5000)) {
            var in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            var out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            System.out.println("Connected to localhost:5000");

            Thread listener = new Thread(new ServerListener(in));
            listener.start();

            Thread keyboard = new Thread(() -> sendCommands(socket, out));
            keyboard.setDaemon(true);
            keyboard.start();

            listener.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ConnectException e) {
            System.err.println("Cannot connect to localhost:5000. Is the server running?");
        } catch (IOException e) {
            System.err.println("Client connection error: " + e.getMessage());
        }
    }

    private static void sendCommands(Socket socket, PrintWriter out) {
        var keyboard = new BufferedReader(new InputStreamReader(System.in));
        try {
            String line;
            while ((line = keyboard.readLine()) != null) {
                out.println(line);
                if (line.strip().equalsIgnoreCase("QUIT")) {
                    return;
                }
            }
            socket.shutdownOutput();
        } catch (IOException e) {
            if (!socket.isClosed()) {
                System.err.println("Could not send keyboard input: " + e.getMessage());
                try {
                    socket.close();
                } catch (IOException closeError) {
                    System.err.println("Could not close client socket: " + closeError.getMessage());
                }
            }
        }
    }
}
