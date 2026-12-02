package client;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.websocket.*;
import websocket.commands.UserGameCommand;
import websocket.messages.*;

import java.io.IOException;
import java.net.URI;

@ClientEndpoint
public class WebsocketCommunicator {

    private final Gson gson = new Gson();
    private final ServerMessageObserver observer;
    private volatile Session session;

    public WebsocketCommunicator(int port,
                                 ServerMessageObserver observer)
            throws DeploymentException, IOException {

        this.observer = observer;

        URI uri = URI.create("ws://localhost:" + port + "/ws");

        WebSocketContainer container =
                ContainerProvider.getWebSocketContainer();

        session = container.connectToServer(this, uri);
    }

    @OnOpen
    public void onOpen(Session session) {
        this.session = session;
        session.setMaxIdleTimeout(0);

        System.out.println("WebSocket connected successfully.");
    }

    @OnMessage
    public void onMessage(String message) {
        try {
            JsonObject json = JsonParser.parseString(message)
                    .getAsJsonObject();

            String type = json.get("serverMessageType")
                    .getAsString();

            ServerMessage result = switch (type) {
                case "LOAD_GAME" ->
                        gson.fromJson(message, LoadGameMessage.class);

                case "NOTIFICATION" ->
                        gson.fromJson(message, NotificationMessage.class);

                case "ERROR" ->
                        gson.fromJson(message, ErrorMessage.class);

                default -> null;
            };

            if (result != null) {
                observer.notify(result);
            }

        } catch (RuntimeException e) {
            System.out.println("Error reading server message.");
        }
    }

    @OnClose
    public void onClose(Session closedSession) {
        if (session == closedSession) {
            session = null;
        }
    }

    @OnError
    public void onError(Throwable error) {
        System.out.println("WebSocket connection error: "
                + error.getMessage());
    }

    public void send(UserGameCommand command) throws IOException {
        Session current = session;

        if (current == null || !current.isOpen()) {
            throw new IOException("Not connected to game server");
        }

        current.getBasicRemote().sendText(gson.toJson(command));
    }

    public void close() throws IOException {
        Session current = session;

        if (current != null && current.isOpen()) {
            current.close();
        }

        session = null;
    }
}
