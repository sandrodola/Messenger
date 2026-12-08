package messenger.server;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class ChatServiceTest {
    private final ChatService chat = new ChatService();
    private final Peer luka = new Peer("luka", "general");
    private final Peer nino = new Peer("nino", "general");
    private final Peer ana = new Peer("ana", "games");

    private static class Peer implements Recipient {
        private final String username;
        private final String room;
        private final List<String> inbox = new ArrayList<>();

        Peer(String username, String room) {
            this.username = username;
            this.room = room;
        }

        @Override
        public String getUsername() {
            return username;
        }

        @Override
        public String getCurrentRoom() {
            return room;
        }

        @Override
        public void send(String line) {
            inbox.add(line);
        }
    }

    @Test
    void duplicateLoginPreservesOriginalRecipient() {
        assertTrue(chat.addOnline(luka));
        assertFalse(chat.addOnline(new Peer("luka", "games")));
        assertTrue(chat.sendPrivate("luka", "hello"));
        assertEquals(List.of("hello"), luka.inbox);
    }

    @Test
    void privateMessageFailsAfterLogout() {
        chat.addOnline(luka);
        chat.removeOnline("luka");
        assertFalse(chat.isOnline("luka"));
        assertFalse(chat.sendPrivate("luka", "offline"));
    }

    @Test
    void broadcastRespectsRoomAndOptionalExclusion() {
        chat.addOnline(luka);
        chat.addOnline(nino);
        chat.addOnline(ana);
        chat.broadcastToRoom("general", "first", "luka");
        chat.broadcastToRoom("general", "second", null);
        assertEquals(List.of("second"), luka.inbox);
        assertEquals(List.of("first", "second"), nino.inbox);
        assertTrue(ana.inbox.isEmpty());
        assertEquals(2, chat.countInRoom("general"));
    }

    @Test
    void onlineUsersReturnsIndependentSortedSnapshot() {
        chat.addOnline(nino);
        chat.addOnline(ana);
        var snapshot = chat.onlineUsers();
        var expected = List.of("ana (games)", "nino (general)");
        assertEquals(expected, snapshot);
        chat.removeOnline("ana");
        assertEquals(expected, snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertEquals(List.of("nino (general)"), chat.onlineUsers());
    }
}
