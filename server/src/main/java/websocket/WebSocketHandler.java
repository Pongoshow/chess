package websocket;

import io.javalin.websocket.WsMessageContext;

public class WebSocketHandler {

    public void handleMessage(WsMessageContext ctx) {
        System.out.println("WebSocket message received:");
        System.out.println(ctx.message());
    }
}
