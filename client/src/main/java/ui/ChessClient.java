package ui;

import client.ServerFacade;
import client.ServerFacadeException;
import model.GameData;

import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

import client.ServerMessageObserver;
import chess.ChessGame;
import websocket.commands.UserGameCommand;
import websocket.messages.*;

import chess.ChessMove;
import chess.ChessPosition;
import chess.ChessPiece;
import websocket.commands.MakeMoveCommand;

import java.util.Collection;
import java.util.Set;
import java.util.HashSet;

public class ChessClient implements ServerMessageObserver {

    private final GameplayCommands gameplay;
    private final ServerFacade facade;
    private final BoardRenderer boardRenderer = new BoardRenderer();
    private final Scanner scanner = new Scanner(System.in);

    private enum State {
        SIGNEDOUT,
        SIGNEDIN,
        INGAME,
        QUIT
    }
    private Integer currentGameID;
    private String playerColor;
    private volatile ChessGame currentGame;
    private State state = State.SIGNEDOUT;
    private String authToken;
    private String loggedInUsername;
    private List<GameData> listedGames = new ArrayList<>();

    public ChessClient(int port) {
        facade = new ServerFacade(port);
        gameplay = new GameplayCommands(facade, boardRenderer, scanner);
    }

    public void run() {
        System.out.println("Welcome to Chess!");
        help();

        while (state != State.QUIT) {
            System.out.print("\n>>> ");

            if (!scanner.hasNextLine()) {
                break;
            }

            String input = scanner.nextLine().trim().toLowerCase();

            try {
                if (state == State.SIGNEDOUT) {
                    handlePrelogin(input);
                } else if (state == State.SIGNEDIN) {
                    handlePostlogin(input);
                } else if (state == State.INGAME) {
                    handleGameplay(input);
                }
            } catch (ServerFacadeException e) {
                System.out.println("Error: " + e.getMessage());
            }
        }

        System.out.println("Goodbye!");
    }

    // PRELOGIN COMMANDS
    private void handlePrelogin(String input) {
        switch (input) {
            case "help" -> help();
            case "register" -> register();
            case "login" -> login();
            case "quit" -> state = State.QUIT;
            default -> System.out.println("Unknown command. Type help.");
        }
    }

    // POSTLOGIN COMMANDS
    private void handlePostlogin(String input) {
        switch (input) {
            case "help" -> help();
            case "logout" -> logout();
            case "create game" -> createGame();
            case "list games" -> listGames();
            case "play game" -> playGame();
            case "observe game" -> observeGame();
            case "quit" -> state = State.QUIT;
            default -> System.out.println("Unknown command. Type help.");
        }
    }

    // REGISTER
    private void register() {
        System.out.print("Username: ");
        String username = scanner.nextLine().trim();

        System.out.print("Password: ");
        String password = scanner.nextLine();

        System.out.print("Email: ");
        String email = scanner.nextLine().trim();

        if (username.isBlank() || password.isBlank() || email.isBlank()) {
            System.out.println("Username, password, and email cannot be blank.");
            return;
        }

        var auth = facade.register(username, password, email);

        authToken = auth.authToken();
        loggedInUsername = username.trim();
        state = State.SIGNEDIN;

        System.out.println("Successfully registered! Welcome, " + username);
        help();
    }

    // LOGIN
    private void login() {
        System.out.print("Username: ");
        String username = scanner.nextLine();

        System.out.print("Password: ");
        String password = scanner.nextLine();

        var auth = facade.login(username, password);

        authToken = auth.authToken();
        loggedInUsername = username.trim();
        state = State.SIGNEDIN;

        System.out.println("Successfully logged in! Welcome, " + username);
        help();
    }

    // LOGOUT
    private void logout() {
        facade.logout(authToken);

        authToken = null;
        loggedInUsername = null;
        listedGames.clear();
        state = State.SIGNEDOUT;

        System.out.println("Successfully logged out!");
        help();
    }

    // CREATE GAME
    private void createGame() {
        System.out.print("Game name: ");
        String gameName = scanner.nextLine().trim();

        if (gameName.isEmpty()) {
            System.out.println("Game name cannot be empty.");
            return;
        }

        facade.createGame(gameName, authToken);

        System.out.println("Game created successfully!");
    }

    // LIST GAMES
    private void listGames() {
        listedGames = new ArrayList<>(facade.listGames(authToken));

        if (listedGames.isEmpty()) {
            System.out.println("No games available.");
            return;
        }

        System.out.println("Available Games:");

        for (int i = 0; i < listedGames.size(); i++) {
            GameData game = listedGames.get(i);

            String white = game.whiteUsername() == null
                    ? "Open" : game.whiteUsername();

            String black = game.blackUsername() == null
                    ? "Open" : game.blackUsername();

            System.out.printf("%d. %s | White: %s | Black: %s%n",
                    i + 1, game.gameName(), white, black);
        }
    }

    // SELECT GAME
    private GameData selectGame() {
        listGames();

        if (listedGames.isEmpty()) {
            return null;
        }

        System.out.print("Game number: ");
        String input = scanner.nextLine().trim();

        try {
            int number = Integer.parseInt(input);

            if (number < 1 || number > listedGames.size()) {
                System.out.println("Invalid game number.");
                return null;
            }

            return listedGames.get(number - 1);

        } catch (NumberFormatException e) {
            System.out.println("Please enter a valid number.");
            return null;
        }
    }

    // PLAY GAME (also reconnects to an existing player seat)
    private void playGame() {
        GameData game = selectGame();

        if (game == null) {
            return;
        }

        if (loggedInUsername == null) {
            System.out.println("Please log in first.");
            return;
        }

        // Players whose names already occupy a seat should reconnect
        // with WebSocket CONNECT, not call the HTTP join endpoint again.
        if (loggedInUsername.equals(game.whiteUsername())) {
            System.out.println("Rejoining " + game.gameName() + " as WHITE...");
            startGame(game, "WHITE");
            return;
        }

        if (loggedInUsername.equals(game.blackUsername())) {
            System.out.println("Rejoining " + game.gameName() + " as BLACK...");
            startGame(game, "BLACK");
            return;
        }

        System.out.print("Choose color (WHITE/BLACK): ");
        String color = scanner.nextLine().trim().toUpperCase();

        if (!color.equals("WHITE") && !color.equals("BLACK")) {
            System.out.println("Invalid color.");
            return;
        }

        String occupant = color.equals("WHITE")
                ? game.whiteUsername() : game.blackUsername();

        if (occupant != null && !occupant.isBlank()) {
            System.out.println("That color is already taken by " + occupant + ".");
            return;
        }

        // Claim a new seat only when this player does not already own one.
        facade.joinGame(game.gameID(), color, authToken);

        System.out.println("Successfully joined " +
                game.gameName() + " as " + color);

        startGame(game, color);
    }

    // OBSERVE GAME
    private void observeGame() {
        GameData game = selectGame();

        if (game == null) {
            return;
        }

        System.out.println("Observing " + game.gameName());

        startGame(game, "OBSERVER");
    }

    // HELP
    private void help() {
        if (state == State.SIGNEDOUT) {
            System.out.println("""
                Available commands:
                help       - Show commands
                register   - Create an account
                login      - Log into an account
                quit       - Exit Chess
                """);

        } else if (state == State.SIGNEDIN) {
            System.out.println("""
                Available commands:
                help          - Show commands
                create game   - Create a game
                list games    - List games
                play game     - Join a game
                observe game  - Observe a game
                logout        - Log out
                quit          - Exit Chess
                """);

        } else if (state == State.INGAME) {
            System.out.println("""
            Gameplay commands:
            help     - Show gameplay commands
            move     - Make a chess move
            redraw   - Redraw the chessboard
            highlight   - Highlight legal moves for a piece
            resign   - Forfeit the game
            reconnect  - Reconnect after a lost connection
            leave    - Leave the game
            """);
        }
    }

    //NOTIFY
    @Override
    public void notify(ServerMessage message) {

        if (state != State.INGAME) {
            return;
        }

        if (message instanceof LoadGameMessage load) {
            currentGame = load.getGame();

            System.out.println("\nGame updated!");
            redrawBoard();

        } else if (message instanceof NotificationMessage notification) {
            System.out.println("\n" + notification.getMessage());

        } else if (message instanceof ErrorMessage error) {
            System.out.println("\n" + error.getErrorMessage());
        }
    }


    private void startGame(GameData game, String color) {
        currentGameID = game.gameID();
        playerColor = color;
        currentGame = null;

        try {
            facade.openGameSocket(this);
            state = State.INGAME;

            UserGameCommand command = new UserGameCommand(
                    UserGameCommand.CommandType.CONNECT,
                    authToken,
                    currentGameID
            );

            facade.sendGameCommand(command);

            System.out.println("Connected to " + game.gameName());
            help();

        } catch (ServerFacadeException e) {
            state = State.SIGNEDIN;
            currentGameID = null;
            playerColor = null;
            currentGame = null;
            facade.closeGameSocket();
            throw e;
        }
    }

    //REDRAW
    private void redrawBoard() {
        ChessGame game = currentGame;

        if (game == null) {
            System.out.println("Waiting for game data...");
            return;
        }

        boolean blackPerspective = "BLACK".equals(playerColor);

        boardRenderer.draw(game.getBoard(), blackPerspective);
    }

    private void handleGameplay(String input) {
        switch (input) {
            case "help" -> help();
            case "redraw" -> redrawBoard();
            case "move" -> gameplay.makeMove(
                    currentGame, playerColor, currentGameID, authToken);
            case "resign" -> gameplay.resign(
                    playerColor, currentGameID, authToken);
            case "highlight" -> gameplay.highlight(
                    currentGame, playerColor);
            case "leave" -> leaveGame();
            case "reconnect" -> reconnectGame();
            default -> System.out.println("Unknown game command. Type help.");
        }
    }

    //RECONNECT TO GAME
    private void reconnectGame() {
        if (currentGameID == null || authToken == null) {
            System.out.println("No game to reconnect to.");
            return;
        }

        try {
            facade.closeGameSocket();
            facade.openGameSocket(this);

            UserGameCommand command = new UserGameCommand(
                    UserGameCommand.CommandType.CONNECT,
                    authToken,
                    currentGameID
            );

            facade.sendGameCommand(command);

            System.out.println("Reconnected to game!");

        } catch (ServerFacadeException e) {
            System.out.println(
                    "Could not reconnect: " + e.getMessage()
            );
        }
    }

    private void leaveGame() {
        UserGameCommand command = new UserGameCommand(
                UserGameCommand.CommandType.LEAVE,
                authToken,
                currentGameID
        );

        facade.sendGameCommand(command);
        facade.closeGameSocket();

        currentGameID = null;
        currentGame = null;
        playerColor = null;
        state = State.SIGNEDIN;

        System.out.println("You left the game.");
        help();
    }
}