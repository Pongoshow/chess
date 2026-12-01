package websocket;

import io.javalin.websocket.WsContext;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ConnectionManager {

    public record Connection(
            int gameID,
            String username,
            String role,
            WsContext context
    ) {
    }

    private final Map<String, Connection> connections =
            new ConcurrentHashMap<>();

    public void add(WsContext ctx, int gameID,
                    String username, String role) {

        Connection connection =
                new Connection(gameID, username, role, ctx);

        connections.put(ctx.sessionId(), connection);
    }

    public Connection get(String sessionID) {
        return connections.get(sessionID);
    }

    public void remove(String sessionID) {
        connections.remove(sessionID);
    }

    public void broadcast(int gameID, String message) {
        broadcastOthers(gameID, null, message);
    }

    public void broadcastOthers(int gameID,
                                String excludedSession,
                                String message) {

        for (var entry : connections.entrySet()) {
            String sessionID = entry.getKey();
            Connection connection = entry.getValue();

            if (connection.gameID() != gameID) {
                continue;
            }

            if (sessionID.equals(excludedSession)) {
                continue;
            }

            try {
                connection.context().send(message);
            } catch (Exception e) {
                connections.remove(sessionID);
            }
        }
    }
}
