package ui;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import client.ServerFacade;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;

import java.util.Collection;
import java.util.HashSet;
import java.util.Scanner;
import java.util.Set;

/** Console input and rendering commands used while playing a chess game. */
public class GameplayCommands {
    private final ServerFacade facade;
    private final BoardRenderer boardRenderer;
    private final Scanner scanner;

    public GameplayCommands(ServerFacade facade, BoardRenderer boardRenderer, Scanner scanner) {
        this.facade = facade;
        this.boardRenderer = boardRenderer;
        this.scanner = scanner;
    }

    public void makeMove(ChessGame game, String playerColor, Integer gameID, String authToken) {
        if ("OBSERVER".equals(playerColor)) {
            System.out.println("Observers cannot make moves.");
            return;
        }
        if (game == null) {
            System.out.println("Waiting for game data...");
            return;
        }

        try {
            System.out.print("Starting square (e.g. e2): ");
            ChessPosition start = parsePosition(scanner.nextLine());
            System.out.print("Ending square (e.g. e4): ");
            ChessPosition end = parsePosition(scanner.nextLine());

            ChessPiece.PieceType promotion = promotionFor(game, start, end);

            ChessMove move = new ChessMove(start, end, promotion);
            facade.sendGameCommand(new MakeMoveCommand(authToken, gameID, move));
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
    }

    private ChessPiece.PieceType promotionFor(ChessGame game, ChessPosition start, ChessPosition end) {
        ChessPiece piece = game.getBoard().getPiece(start);
        if (piece == null || piece.getPieceType() != ChessPiece.PieceType.PAWN ||
                (end.getRow() != 1 && end.getRow() != 8)) {
            return null;
        }

        System.out.print("Promote to (QUEEN/ROOK/BISHOP/KNIGHT): ");
        try {
            ChessPiece.PieceType promotion = ChessPiece.PieceType.valueOf(
                    scanner.nextLine().trim().toUpperCase());
            if (promotion == ChessPiece.PieceType.KING || promotion == ChessPiece.PieceType.PAWN) {
                throw new IllegalArgumentException("Invalid promotion piece.");
            }
            return promotion;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid promotion piece.");
        }
    }

    public void resign(String playerColor, Integer gameID, String authToken) {
        if ("OBSERVER".equals(playerColor)) {
            System.out.println("Observers cannot resign.");
            return;
        }
        System.out.print("Are you sure you want to resign? (yes/no): ");
        String answer = scanner.nextLine().trim().toLowerCase();
        if (!"yes".equals(answer)) {
            System.out.println("Resignation cancelled.");
            return;
        }
        facade.sendGameCommand(new UserGameCommand(
                UserGameCommand.CommandType.RESIGN, authToken, gameID));
    }

    public void highlight(ChessGame game, String playerColor) {
        if (game == null) {
            System.out.println("Waiting for game data...");
            return;
        }
        try {
            System.out.print("Select a square (e.g. e7): ");
            ChessPosition position = parsePosition(scanner.nextLine());
            Collection<ChessMove> moves = game.validMoves(position);
            if (moves == null || moves.isEmpty()) {
                System.out.println("No legal moves from that square.");
                return;
            }
            Set<ChessPosition> highlighted = new HashSet<>();
            highlighted.add(position);
            for (ChessMove move : moves) {
                highlighted.add(move.getEndPosition());
            }
            boardRenderer.draw(game.getBoard(), "BLACK".equals(playerColor), highlighted);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
    }

    private ChessPosition parsePosition(String input) {
        String square = input.trim().toLowerCase();
        if (!square.matches("[a-h][1-8]")) {
            throw new IllegalArgumentException("Invalid square. Enter something like e2 or a7.");
        }
        return new ChessPosition(square.charAt(1) - '0', square.charAt(0) - 'a' + 1);
    }
}
