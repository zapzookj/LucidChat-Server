package com.spring.aichat.service.promptlab;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * [프롬프트 실험실 1b 테스트] OpenRouter 흉내 로컬 서버 — 실제 {@code OpenRouterStreamClient}가 보낸 요청 본문 바이트를 그대로 잡는다.
 * 응답 상태와 SSE 본문은 테스트가 정한다. 127.0.0.1 임의 포트에만 바인딩한다.
 */
final class LocalSseServer implements AutoCloseable {

    static final String OK_SSE = "data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"scenes\\\":[]}\"}}]}\n\ndata: [DONE]\n\n";

    private final HttpServer server;
    final List<String> bodies = new CopyOnWriteArrayList<>();
    volatile int status = 200;
    volatile String responseBody = OK_SSE;

    LocalSseServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = responseBody.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", status == 200 ? "text/event-stream" : "application/json");
            ex.sendResponseHeaders(status, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
