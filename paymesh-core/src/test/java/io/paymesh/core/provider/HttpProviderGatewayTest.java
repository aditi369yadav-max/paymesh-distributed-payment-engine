package io.paymesh.core.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.ProviderState;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The classification that decides whether failing over is safe, checked against a real socket. */
class HttpProviderGatewayTest {

    private static HttpServer server;
    private static HttpProviderGateway gateway;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        reply("/providers/OK/", 200, "{\"state\":\"SUCCEEDED\"}", 0);
        reply("/providers/OK/settlements", 200, "{\"items\":[{\"reference\":\"r\",\"amountMinor\":500,"
                + "\"currency\":\"INR\",\"settledAt\":\"2026-01-01T00:00:00Z\"}]}", 0);
        reply("/providers/NO/", 200, "{\"state\":\"DECLINED\"}", 0);
        reply("/providers/FULL/", 200, "{\"state\":\"REJECTED\"}", 0);
        reply("/providers/BROKEN/", 500, "", 0);
        reply("/providers/GARBAGE/", 200, "not json", 0);
        reply("/providers/SLOW/", 200, "{\"state\":\"SUCCEEDED\"}", 1_500);
        server.start();
        gateway = gateway("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @Test
    void mapsAnswers() {
        assertEquals(AttemptOutcome.SUCCESS, charge("OK"));
        assertEquals(AttemptOutcome.DECLINED, charge("NO"));
        assertEquals(AttemptOutcome.REJECTED, charge("FULL"));
        assertEquals(ProviderState.SUCCEEDED, gateway.status("OK", "r"));
    }

    @Test
    void readsSettlementReportsAndSaysWhenItCannot() {
        assertEquals(500, gateway.settlements("OK").orElseThrow().get(0).amountMinor());
        assertEquals(true, gateway.settlements("BROKEN").isEmpty());
        assertEquals(true, gateway.settlements("GARBAGE").isEmpty());
    }

    @Test
    void anythingUnclearIsUnknown() {
        assertEquals(AttemptOutcome.UNKNOWN, charge("BROKEN"));
        assertEquals(AttemptOutcome.UNKNOWN, charge("GARBAGE"));
        assertEquals(AttemptOutcome.UNKNOWN, charge("SLOW"));
        assertEquals(ProviderState.UNREACHABLE, gateway.status("BROKEN", "r"));
        assertEquals(ProviderState.UNREACHABLE, gateway.voidReference("SLOW", "r"));
    }

    @Test
    void aRefusedConnectionWasNeverSent() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }   // nothing listens on it now
        HttpProviderGateway nobody = gateway("http://127.0.0.1:" + port);

        assertEquals(AttemptOutcome.NOT_SENT, nobody.charge("OK", "r", 500, "INR").outcome());
        assertEquals(ProviderState.UNREACHABLE, nobody.status("OK", "r"));
        assertEquals(false, nobody.healthy("OK"));
    }

    private static AttemptOutcome charge(String provider) {
        return gateway.charge(provider, "r", 500, "INR").outcome();
    }

    private static HttpProviderGateway gateway(String url) {
        return new HttpProviderGateway(url, Duration.ofMillis(500), Duration.ofMillis(500), new ObjectMapper());
    }

    private static void reply(String path, int status, String body, long delayMillis) {
        server.createContext(path, exchange -> {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
    }
}
