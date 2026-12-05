package messenger.server;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.Socket;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

import messenger.db.MessageDao;
import messenger.db.RoomDao;
import messenger.db.UserDao;
import messenger.exception.InvalidCommandException;
import messenger.exception.UsernameTakenException;
import messenger.model.Message;
import messenger.model.Room;
import messenger.model.User;

public class ClientHandler implements Runnable, Recipient {
    private static final int HISTORY_LIMIT = 20;
    private static final int MESSAGE_LIMIT = 500;

    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private ChatService chat;
    private UserDao users;
    private RoomDao rooms;
    private MessageDao messages;
    private User user;
    private volatile Room currentRoom;

    public ClientHandler(Socket socket, ChatService chat, UserDao users, RoomDao rooms, MessageDao messages) throws IOException {
        this.socket = socket;
        this.chat = chat;
        this.users = users;
        this.rooms = rooms;
        this.messages = messages;

        this.in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
    }

    @Override
    public void run() {
        CommandParser parser = new CommandParser();
        try (Socket connection = socket) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                Command command;
                try {
                    command = parser.parse(line);
                } catch (InvalidCommandException e) {
                    send("ERROR " + e.getMessage());
                    continue;
                }

                String name = command.getName();
                if (user == null
                        && !name.equals("REGISTER")
                        && !name.equals("LOGIN")
                        && !name.equals("QUIT")) {
                    send("ERROR Please log in first");
                    continue;
                }

                try {
                    switch (name) {
                        case "REGISTER" -> handleRegister(command);
                        case "LOGIN" -> handleLogin(command);
                        case "MSG" -> handleMsg(command);
                        case "HISTORY" -> handleHistory(command);
                        case "USERS" -> handleUsers(command);
                        case "JOIN" -> handleJoin(command);
                        case "ROOMS" -> handleRooms(command);
                        case "W" -> handleWhisper(command);
                        case "QUIT" -> {
                            handleQuit(command);
                            return;
                        }
                    }
                } catch (SQLException e) {
                    send("ERROR Database error");
                }
            }
        } catch (IOException e) {
            System.err.println("Client connection error: " + e.getMessage());
        } finally {
            logout();
        }
    }

    @Override
    public void send(String line) {
        out.println(line);
    }

    @Override
    public String getUsername() {
        return user == null ? null : user.getUsername();
    }


    @Override
    public String getCurrentRoom() {
        Room room = currentRoom;
        return room == null ? null : room.getName();
    }

    private void handleRegister(Command c) throws SQLException {
        if (user != null) {
            send("ERROR You are already logged in");
            return;
        }
        String username = c.getArg(0);
        String password = c.getArg(1);
        if (!username.matches("[A-Za-z0-9_]{3,30}")) {
            send("ERROR Username must be 3-30 letters, digits or _");
            return;
        }
        if (password.codePointCount(0, password.length()) < 4) {
            send("ERROR Password must be at least 4 characters");
            return;
        }
        try {
            users.register(username, password);
            send("OK Registered. Please log in.");
        } catch (UsernameTakenException e) {
            send("ERROR " + e.getMessage());
        }
    }

    private void handleLogin(Command c) throws SQLException {
        if (user != null) {
            send("ERROR You are already logged in");
            return;
        }

        String username = c.getArg(0);
        String password = c.getArg(1);
        User authenticatedUser = users.checkLogin(username, password);
        if (authenticatedUser == null) {
            send("ERROR Wrong username or password");
            return;
        }
        Room general = rooms.findByName("general");
        if (general == null) {
            throw new SQLException("Missing general room");
        }
        List<Message> history = messages.findLastInRoom(general.getId(), HISTORY_LIMIT);
        user = authenticatedUser;
        currentRoom = general;
        if (!chat.addOnline(this)) {
            user = null;
            currentRoom = null;
            send("ERROR " + authenticatedUser.getUsername() + " is already logged in");
            return;
        }
        String roomName = general.getName();
        send("OK Welcome " + getUsername() + "! You are in " + roomName + ". "
                + chat.countInRoom(roomName) + " online here.");
        sendHistory(history);
        chat.broadcastToRoom(roomName, "INFO " + getUsername() + " joined " + roomName, getUsername());
    }

    private void handleMsg(Command c) throws SQLException {
        String text = c.getArg(0);
        if (!messageFits(text)) {
            return;
        }
        Room room = currentRoom;
        Message message = messages.saveRoomMessage(user.getId(), room.getId(), text);
        chat.broadcastToRoom(room.getName(), "MSG " + message.format(), null);
    }

    private void handleHistory(Command c) throws SQLException {
        List<Message> history = messages.findLastInRoom(currentRoom.getId(), HISTORY_LIMIT);
        if (history.isEmpty()) {
            send("INFO No messages yet");
            return;
        }
        sendHistory(history);
    }

    private void sendHistory(List<Message> history) {
        for (Message message : history) {
            send("MSG " + message.format());
        }
    }

    private void handleUsers(Command c) {
        send("OK Online: " + String.join(", ", chat.onlineUsers()));
    }

    private void handleJoin(Command c) throws SQLException {
        String roomName = c.getArg(0);
        if (!roomName.matches("[A-Za-z0-9-]{2,30}")) {
            send("ERROR Room name must be 2-30 letters, digits or -");
            return;
        }
        roomName = roomName.toLowerCase(Locale.ROOT);
        if (roomName.equalsIgnoreCase(getCurrentRoom())) {
            send("ERROR You are already in " + roomName);
            return;
        }
        Room room = rooms.findOrCreate(roomName);
        List<Message> history = messages.findLastInRoom(room.getId(), HISTORY_LIMIT);
        String previousRoom = getCurrentRoom();
        String username = getUsername();
        currentRoom = room;
        chat.broadcastToRoom(previousRoom, "INFO " + username + " left " + previousRoom, username);
        send("OK You are now in " + room.getName());
        sendHistory(history);
        chat.broadcastToRoom(room.getName(), "INFO " + username + " joined " + room.getName(), username);
    }

    private void handleRooms(Command c) throws SQLException {
        List<String> names = rooms.findAll().stream().map(Room::getName).toList();
        send("OK Rooms: " + String.join(", ", names));
    }

    private void handleWhisper(Command c) throws SQLException {
        String target = c.getArg(0);
        String text = c.getArg(1);
        if (!messageFits(text)) {
            return;
        }
        User recipient = users.findByUsername(target);
        if (recipient == null) {
            send("ERROR User " + target + " not found");
            return;
        }
        if (recipient.getId() == user.getId()) {
            send("ERROR You cannot message yourself");
            return;
        }
        String recipientName = recipient.getUsername();
        if (!chat.isOnline(recipientName)) {
            send("ERROR " + recipientName + " is not online");
            return;
        }
        Message message = messages.savePrivateMessage(user.getId(), recipient.getId(), text);
        if (chat.sendPrivate(recipientName, "PRIVATE " + message.format())) {
            send("OK Sent to " + recipientName);
        } else {
            send("ERROR " + recipientName + " is not online");
        }
    }

    private boolean messageFits(String text) {
        if (text.codePointCount(0, text.length()) > MESSAGE_LIMIT) {
            send("ERROR Message is too long (max 500)");
            return false;
        }
        return true;
    }

    private void handleQuit(Command c) {
        send("OK Bye!");
    }

    private void logout() {
        if (user != null) {
            String username = getUsername();
            String roomName = getCurrentRoom();
            chat.removeOnline(username);
            user = null;
            currentRoom = null;
            chat.broadcastToRoom(roomName, "INFO " + username + " left " + roomName, username);
        }
    }
}
