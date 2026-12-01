package websocket;

import chess.*;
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

    // HANDLE INCOMING COMMANDS
    public synchronized void handleMessage(WsMessageContext ctx) {
        try {
            JsonObject json = JsonParser.parseString(
                    ctx.message()).getAsJsonObject();

            String type = json.get("commandType").getAsString();

            switch (type) {
                case "CONNECT" -> connect(ctx, json);
                case "MAKE_MOVE" -> makeMove(ctx, json);
                case "LEAVE" -> leave(ctx, json);
                case "RESIGN" -> resign(ctx, json);
                default -> sendError(ctx, "Unknown command");
            }

        } catch (DataAccessException e) {
            sendError(ctx, "Database access failed");

        } catch (RuntimeException e) {
            sendError(ctx, "Invalid command");
        }
    }

    // CONNECT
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

        ctx.send(gson.toJson(new LoadGameMessage(game.game())));

        String notification;

        if (role.equals("OBSERVER")) {
            notification = username + " joined as an observer";
        } else {
            notification = username + " joined as " + role;
        }

        connections.broadcastOthers(
                gameID,
                ctx.sessionId(),
                gson.toJson(new NotificationMessage(notification))
        );
    }

    // MAKE MOVE
    private void makeMove(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {

        String authToken = json.get("authToken").getAsString();
        int gameID = json.get("gameID").getAsInt();

        AuthData auth = authDAO.getAuth(authToken);
        ConnectionManager.Connection connection =
                connections.get(ctx.sessionId());

        if (auth == null || connection == null) {
            sendError(ctx, "Not authenticated or connected");
            return;
        }

        if (connection.gameID() != gameID ||
                !connection.username().equals(auth.username())) {
            sendError(ctx, "Invalid game connection");
            return;
        }

        if (connection.role().equals("OBSERVER")) {
            sendError(ctx, "Observers cannot make moves");
            return;
        }

        GameData game = gameDAO.getGame(gameID);

        if (game == null || game.game() == null) {
            sendError(ctx, "Game not found");
            return;
        }

        ChessGame chessGame = game.game();
        //Make sure end game if resigned
        if (chessGame.isResigned()) {
            sendError(ctx, "Game has ended by resignation");
            return;
        }

        // Make sure the player still owns their assigned color.
        ChessGame.TeamColor playerColor =
                connection.role().equals("WHITE")
                        ? ChessGame.TeamColor.WHITE
                        : ChessGame.TeamColor.BLACK;

        String assignedUsername = playerColor == ChessGame.TeamColor.WHITE
                ? game.whiteUsername()
                : game.blackUsername();

        if (!auth.username().equals(assignedUsername)) {
            sendError(ctx, "You are not a player in this game");
            return;
        }

        // Reject moves after checkmate or stalemate.
        ChessGame.TeamColor currentTurn = chessGame.getTeamTurn();

        if (chessGame.isInCheckmate(currentTurn) ||
                chessGame.isInStalemate(currentTurn)) {
            sendError(ctx, "Game is already over");
            return;
        }

        // Verify it is this player's turn.
        if (currentTurn != playerColor) {
            sendError(ctx, "It is not your turn");
            return;
        }

        ChessMove move = gson.fromJson(
                json.get("move"), ChessMove.class);

        if (move == null) {
            sendError(ctx, "Missing chess move");
            return;
        }

        // Let the existing ChessGame validate and apply the move.
        try {
            chessGame.makeMove(move);

        } catch (InvalidMoveException e) {
            sendError(ctx, "Illegal move");
            return;
        }

        // Save the updated chessboard to MySQL.
        GameData updatedGame = new GameData(
                game.gameID(),
                game.whiteUsername(),
                game.blackUsername(),
                game.gameName(),
                chessGame
        );

        gameDAO.updateGame(updatedGame);

        // Everyone receives the updated board.
        connections.broadcast(
                gameID,
                gson.toJson(new LoadGameMessage(chessGame))
        );

        // Other participants receive the move notification.
        String description = auth.username() + " moved " +
                squareName(move.getStartPosition()) + " to " +
                squareName(move.getEndPosition());

        connections.broadcastOthers(
                gameID,
                ctx.sessionId(),
                gson.toJson(new NotificationMessage(description))
        );

        // Check for check, checkmate, or stalemate.
        checkGameStatus(gameID, chessGame);
    }
    //LEAVE
    private void leave(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {

        String authToken = json.get("authToken").getAsString();
        int gameID = json.get("gameID").getAsInt();

        AuthData auth = authDAO.getAuth(authToken);
        ConnectionManager.Connection connection =
                connections.get(ctx.sessionId());

        if (auth == null || connection == null) {
            sendError(ctx, "Not authenticated or connected");
            return;
        }

        if (connection.gameID() != gameID ||
                !connection.username().equals(auth.username())) {
            sendError(ctx, "Invalid game connection");
            return;
        }

        GameData game = gameDAO.getGame(gameID);

        if (game == null) {
            sendError(ctx, "Game not found");
            return;
        }

        String username = auth.username();

        // Remove the player from their assigned slot.
        if (connection.role().equals("WHITE") &&
                username.equals(game.whiteUsername())) {

            GameData updated = new GameData(
                    gameID,
                    null,
                    game.blackUsername(),
                    game.gameName(),
                    game.game()
            );

            gameDAO.updateGame(updated);

        } else if (connection.role().equals("BLACK") &&
                username.equals(game.blackUsername())) {

            GameData updated = new GameData(
                    gameID,
                    game.whiteUsername(),
                    null,
                    game.gameName(),
                    game.game()
            );

            gameDAO.updateGame(updated);
        }

        // Stop sending messages to this connection.
        connections.remove(ctx.sessionId());

        // Notify everyone remaining in the game.
        String message = username + " left the game";

        connections.broadcastOthers(
                gameID,
                ctx.sessionId(),
                gson.toJson(new NotificationMessage(message))
        );
    }
    //RESIGN
    private void resign(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {

        String authToken = json.get("authToken").getAsString();
        int gameID = json.get("gameID").getAsInt();

        AuthData auth = authDAO.getAuth(authToken);
        ConnectionManager.Connection connection =
                connections.get(ctx.sessionId());

        if (auth == null || connection == null) {
            sendError(ctx, "Not authenticated or connected");
            return;
        }

        if (connection.gameID() != gameID ||
                !connection.username().equals(auth.username())) {
            sendError(ctx, "Invalid game connection");
            return;
        }

        if (connection.role().equals("OBSERVER")) {
            sendError(ctx, "Observers cannot resign");
            return;
        }

        GameData game = gameDAO.getGame(gameID);

        if (game == null || game.game() == null) {
            sendError(ctx, "Game not found");
            return;
        }

        String username = auth.username();

        // Verify this user still occupies their player slot.
        boolean isWhite = connection.role().equals("WHITE") &&
                username.equals(game.whiteUsername());

        boolean isBlack = connection.role().equals("BLACK") &&
                username.equals(game.blackUsername());

        if (!isWhite && !isBlack) {
            sendError(ctx, "You are not a player in this game");
            return;
        }

        ChessGame chessGame = game.game();
        ChessGame.TeamColor turn = chessGame.getTeamTurn();

        if (chessGame.isResigned() ||
                chessGame.isInCheckmate(turn) ||
                chessGame.isInStalemate(turn)) {
            sendError(ctx, "Game is already over");
            return;
        }

        // End the game.
        chessGame.resign();

        GameData updated = new GameData(
                game.gameID(),
                game.whiteUsername(),
                game.blackUsername(),
                game.gameName(),
                chessGame
        );

        gameDAO.updateGame(updated);

        // Everyone, including the resigning player, gets notified.
        connections.broadcast(
                gameID,
                gson.toJson(new NotificationMessage(
                        username + " resigned from the game"
                ))
        );
    }

    // CHECK GAME STATUS AFTER MOVE
    private void checkGameStatus(int gameID, ChessGame game) {

        ChessGame.TeamColor opponent = game.getTeamTurn();

        String player = opponent == ChessGame.TeamColor.WHITE
                ? "White" : "Black";

        String message = null;

        if (game.isInCheckmate(opponent)) {
            message = player + " is in checkmate!";

        } else if (game.isInStalemate(opponent)) {
            message = "Game ended in stalemate!";

        } else if (game.isInCheck(opponent)) {
            message = player + " is in check!";
        }

        if (message != null) {
            connections.broadcast(
                    gameID,
                    gson.toJson(new NotificationMessage(message))
            );
        }
    }

    // CONVERT CHESS POSITION TO e2, e4, ETC.
    private String squareName(ChessPosition position) {
        char column = (char) ('a' + position.getColumn() - 1);
        return column + Integer.toString(position.getRow());
    }

    // REMOVE DISCONNECTED CLIENT
    public void removeConnection(String sessionID) {
        connections.remove(sessionID);
    }

    // SEND ERROR
    private void sendError(WsContext ctx, String reason) {
        ctx.send(gson.toJson(
                new ErrorMessage("Error: " + reason)
        ));
    }
}
