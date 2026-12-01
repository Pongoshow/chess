package websocket;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import io.javalin.websocket.WsContext;
import io.javalin.websocket.WsMessageContext;
import model.AuthData;
import model.GameData;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

public class WebSocketHandler {

    private final AuthDAO authDAO;
    private final GameDAO gameDAO;
    private final ConnectionManager connections =
            new ConnectionManager();

    private final Gson gson = new Gson();

    public WebSocketHandler(AuthDAO authDAO, GameDAO gameDAO) {
        this.authDAO = authDAO;
        this.gameDAO = gameDAO;
    }

    public void handleMessage(WsMessageContext ctx) {
        try {
            JsonObject json = JsonParser.parseString(
                    ctx.message()).getAsJsonObject();

            String type = json.get("commandType").getAsString();

            switch (type) {
                case "CONNECT" -> connect(ctx, json);

                case "MAKE_MOVE", "LEAVE", "RESIGN" ->
                        sendError(ctx, "Command not implemented yet");

                default -> sendError(ctx, "Unknown command");
            }

        } catch (DataAccessException e) {
            sendError(ctx, "Database access failed");

        } catch (RuntimeException e) {
            sendError(ctx, "Invalid command");
        }
    }

    private void connect(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {

        String authToken = json.get("authToken").getAsString();
        int gameID = json.get("gameID").getAsInt();

        AuthData auth = authDAO.getAuth(authToken);

        if (auth == null) {
            sendError(ctx, "Invalid authentication token");
            return;
        }

        GameData game = gameDAO.getGame(gameID);

        if (game == null) {
            sendError(ctx, "Game not found");
            return;
        }

        String username = auth.username();
        String role;

        if (username.equals(game.whiteUsername())) {
            role = "WHITE";
        } else if (username.equals(game.blackUsername())) {
            role = "BLACK";
        } else {
            role = "OBSERVER";
        }

        connections.add(ctx, gameID, username, role);

        // Send the current board to the connecting user.
        LoadGameMessage loadMessage =
                new LoadGameMessage(game.game());

        ctx.send(gson.toJson(loadMessage));

        // Notify everyone else in this game.
        String notification;

        if (role.equals("OBSERVER")) {
            notification = username + " joined as an observer";
        } else {
            notification = username + " joined as " + role;
        }

        NotificationMessage message =
                new NotificationMessage(notification);

        connections.broadcastOthers(
                gameID,
                ctx.sessionId(),
                gson.toJson(message)
        );
    }

    public void removeConnection(String sessionID) {
        connections.remove(sessionID);
    }

    private void sendError(WsContext ctx, String reason) {
        ErrorMessage error =
                new ErrorMessage("Error: " + reason);

        ctx.send(gson.toJson(error));
    }
}
