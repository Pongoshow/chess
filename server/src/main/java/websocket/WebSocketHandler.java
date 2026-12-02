package websocket;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import chess.InvalidMoveException;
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
    private final ConnectionManager connections = new ConnectionManager();
    private final Gson gson = new Gson();

    public WebSocketHandler(AuthDAO authDAO, GameDAO gameDAO) {
        this.authDAO = authDAO;
        this.gameDAO = gameDAO;
    }

    public synchronized void handleMessage(WsMessageContext ctx) {
        try {
            JsonObject json = JsonParser.parseString(ctx.message()).getAsJsonObject();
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

        String notification = role.equals("OBSERVER")
                ? username + " joined as an observer"
                : username + " joined as " + role;
        connections.broadcastOthers(gameID, ctx.sessionId(),
                gson.toJson(new NotificationMessage(notification)));
    }

    // Authentication, active session and game lookup are shared by
    // MAKE_MOVE, LEAVE and RESIGN.
    private record CommandData(AuthData auth, GameData game,
                               ConnectionManager.Connection connection) {
    }

    private CommandData verifyCommand(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {
        String authToken = json.get("authToken").getAsString();
        int gameID = json.get("gameID").getAsInt();
        AuthData auth = authDAO.getAuth(authToken);
        ConnectionManager.Connection connection = connections.get(ctx.sessionId());

        if (auth == null || connection == null) {
            sendError(ctx, "Not authenticated or connected");
            return null;
        }
        if (connection.gameID() != gameID
                || !connection.username().equals(auth.username())) {
            sendError(ctx, "Invalid game connection");
            return null;
        }

        GameData game = gameDAO.getGame(gameID);
        if (game == null || game.game() == null) {
            sendError(ctx, "Game not found");
            return null;
        }
        return new CommandData(auth, game, connection);
    }

    private boolean ownsSeat(CommandData data) {
        String username = data.auth().username();
        String role = data.connection().role();
        GameData game = data.game();
        return (role.equals("WHITE") && username.equals(game.whiteUsername()))
                || (role.equals("BLACK") && username.equals(game.blackUsername()));
    }

    private boolean gameIsOver(ChessGame game) {
        ChessGame.TeamColor turn = game.getTeamTurn();
        return game.isResigned()
                || game.isInCheckmate(turn)
                || game.isInStalemate(turn);
    }

    private void saveGame(GameData original, ChessGame chessGame)
            throws DataAccessException {
        gameDAO.updateGame(new GameData(
                original.gameID(),
                original.whiteUsername(),
                original.blackUsername(),
                original.gameName(),
                chessGame));
    }

    private void makeMove(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {
        CommandData data = verifyCommand(ctx, json);
        if (data == null) {
            return;
        }
        if (!ownsSeat(data)) {
            sendError(ctx, "You are not a player in this game");
            return;
        }

        GameData game = data.game();
        ChessGame chessGame = game.game();
        if (chessGame.isResigned()) {
            sendError(ctx, "Game has ended by resignation");
            return;
        }
        if (gameIsOver(chessGame)) {
            sendError(ctx, "Game is already over");
            return;
        }

        ChessGame.TeamColor playerColor = data.connection().role().equals("WHITE")
                ? ChessGame.TeamColor.WHITE : ChessGame.TeamColor.BLACK;
        if (chessGame.getTeamTurn() != playerColor) {
            sendError(ctx, "It is not your turn");
            return;
        }

        ChessMove move = gson.fromJson(json.get("move"), ChessMove.class);
        if (move == null) {
            sendError(ctx, "Missing chess move");
            return;
        }
        try {
            chessGame.makeMove(move);
        } catch (InvalidMoveException e) {
            sendError(ctx, "Illegal move");
            return;
        }

        saveGame(game, chessGame);
        int gameID = game.gameID();
        connections.broadcast(gameID, gson.toJson(new LoadGameMessage(chessGame)));
        String description = data.auth().username() + " moved "
                + squareName(move.getStartPosition()) + " to "
                + squareName(move.getEndPosition());
        connections.broadcastOthers(gameID, ctx.sessionId(),
                gson.toJson(new NotificationMessage(description)));
        checkGameStatus(gameID, chessGame);
    }

    private void leave(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {
        CommandData data = verifyCommand(ctx, json);
        if (data == null) {
            return;
        }
        GameData game = data.game();
        String username = data.auth().username();
        String role = data.connection().role();
        int gameID = game.gameID();

        if (role.equals("WHITE") && username.equals(game.whiteUsername())) {
            gameDAO.updateGame(new GameData(gameID, null, game.blackUsername(),
                    game.gameName(), game.game()));
        } else if (role.equals("BLACK") && username.equals(game.blackUsername())) {
            gameDAO.updateGame(new GameData(gameID, game.whiteUsername(), null,
                    game.gameName(), game.game()));
        }

        connections.remove(ctx.sessionId());
        connections.broadcastOthers(gameID, ctx.sessionId(),
                gson.toJson(new NotificationMessage(username + " left the game")));
    }

    private void resign(WsMessageContext ctx, JsonObject json)
            throws DataAccessException {
        CommandData data = verifyCommand(ctx, json);
        if (data == null) {
            return;
        }
        if (data.connection().role().equals("OBSERVER")) {
            sendError(ctx, "Observers cannot resign");
            return;
        }
        if (!ownsSeat(data)) {
            sendError(ctx, "You are not a player in this game");
            return;
        }

        GameData game = data.game();
        ChessGame chessGame = game.game();
        if (gameIsOver(chessGame)) {
            sendError(ctx, "Game is already over");
            return;
        }

        chessGame.resign();
        saveGame(game, chessGame);
        connections.broadcast(game.gameID(), gson.toJson(new NotificationMessage(
                data.auth().username() + " resigned from the game")));
    }

    private void checkGameStatus(int gameID, ChessGame game) {
        ChessGame.TeamColor opponent = game.getTeamTurn();
        String player = opponent == ChessGame.TeamColor.WHITE ? "White" : "Black";
        String message = null;

        if (game.isInCheckmate(opponent)) {
            message = player + " is in checkmate!";
        } else if (game.isInStalemate(opponent)) {
            message = "Game ended in stalemate!";
        } else if (game.isInCheck(opponent)) {
            message = player + " is in check!";
        }
        if (message != null) {
            connections.broadcast(gameID,
                    gson.toJson(new NotificationMessage(message)));
        }
    }

    private String squareName(ChessPosition position) {
        char column = (char) ('a' + position.getColumn() - 1);
        return column + Integer.toString(position.getRow());
    }

    public void removeConnection(String sessionID) {
        connections.remove(sessionID);
    }

    private void sendError(WsContext ctx, String reason) {
        ctx.send(gson.toJson(new ErrorMessage("Error: " + reason)));
    }
}
