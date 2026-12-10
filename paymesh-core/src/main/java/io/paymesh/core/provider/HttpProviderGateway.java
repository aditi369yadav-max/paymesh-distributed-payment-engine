package io.paymesh.core.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.ProviderState;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Turns HTTP into what we actually know. Only a failure to connect proves the request never left;
 * every other failure leaves the outcome unknown.
 */
public final class HttpProviderGateway implements ProviderGateway {

    private final String baseUrl;
    private final Duration readTimeout;
    private final ObjectMapper mapper;
    private final HttpClient client;

    public HttpProviderGateway(String baseUrl, Duration connectTimeout, Duration readTimeout, ObjectMapper mapper) {
        this.baseUrl = baseUrl;
        this.readTimeout = readTimeout;
        this.mapper = mapper;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
    }

    @Override
    public ChargeResult charge(String provider, String reference, long amountMinor, String currency) {
        try {
            String body = mapper.writeValueAsString(
                    Map.of("reference", reference, "amountMinor", amountMinor, "currency", currency));
            HttpResponse<String> response = send(request("/providers/" + provider + "/charges")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)));
            if (response.statusCode() != 200) {
                return new ChargeResult(AttemptOutcome.UNKNOWN, "HTTP_" + response.statusCode());
            }
            return switch (mapper.readTree(response.body()).path("state").asText()) {
                case "SUCCEEDED" -> new ChargeResult(AttemptOutcome.SUCCESS, null);
                case "DECLINED" -> new ChargeResult(AttemptOutcome.DECLINED, "DECLINED");
                case "REJECTED", "VOIDED" -> new ChargeResult(AttemptOutcome.REJECTED, "REJECTED");
                default -> new ChargeResult(AttemptOutcome.UNKNOWN, "BAD_RESPONSE");
            };
        } catch (ConnectException | HttpConnectTimeoutException e) {
            return new ChargeResult(AttemptOutcome.NOT_SENT, "CONNECT_FAILED");
        } catch (IOException e) {
            return new ChargeResult(AttemptOutcome.UNKNOWN, "NO_ANSWER");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ChargeResult(AttemptOutcome.UNKNOWN, "INTERRUPTED");
        }
    }

    @Override
    public ProviderState status(String provider, String reference) {
        return state(request("/providers/" + provider + "/charges/" + reference).GET());
    }

    @Override
    public ProviderState voidReference(String provider, String reference) {
        return state(request("/providers/" + provider + "/charges/" + reference + "/void")
                .POST(HttpRequest.BodyPublishers.noBody()));
    }

    @Override
    public boolean healthy(String provider) {
        return ok(request("/providers/" + provider + "/health").GET())
                .map(body -> {
                    try {
                        return mapper.readTree(body).path("available").asBoolean(false);
                    } catch (IOException e) {
                        return false;
                    }
                })
                .orElse(false);
    }

    @Override
    public boolean injectFailure(String provider, String mode) {
        return post("/providers/" + provider + "/failure?mode=" + mode);
    }

    @Override
    public boolean recover(String provider) {
        return post("/providers/" + provider + "/recovery");
    }

    @Override
    public boolean reset() {
        return post("/reset");
    }

    @Override
    public Optional<List<Settlement>> settlements(String provider) {
        return ok(request("/providers/" + provider + "/settlements").GET()).flatMap(body -> {
            try {
                JsonNode items = mapper.readTree(body).path("items");
                if (!items.isArray()) {
                    return Optional.empty();
                }
                List<Settlement> records = new ArrayList<>();
                for (JsonNode item : items) {
                    records.add(new Settlement(item.path("reference").asText(), item.path("amountMinor").asLong(),
                            item.path("currency").asText(), Instant.parse(item.path("settledAt").asText())));
                }
                return Optional.of(records);
            } catch (IOException | DateTimeParseException e) {
                return Optional.empty();
            }
        });
    }

    @Override
    public boolean tamperSettlement(String provider, String reference, long amountMinor) {
        return post("/providers/" + provider + "/charges/" + reference + "/tamper?amountMinor=" + amountMinor);
    }

    private boolean post(String path) {
        return ok(request(path).POST(HttpRequest.BodyPublishers.noBody())).isPresent();
    }

    private ProviderState state(HttpRequest.Builder request) {
        return ok(request).map(body -> {
            try {
                return ProviderState.valueOf(mapper.readTree(body).path("state").asText());
            } catch (IOException | IllegalArgumentException e) {
                return ProviderState.UNREACHABLE;
            }
        }).orElse(ProviderState.UNREACHABLE);
    }

    /** Body of a 200 answer, or empty for anything else. */
    private Optional<String> ok(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = send(request);
            return response.statusCode() == 200 ? Optional.of(response.body()) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(readTimeout);
    }
}
