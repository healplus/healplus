package br.org.redisus.heal.gateway.takere;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
final class TakereWebhook {
  private final HttpClient client = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(3))
      .followRedirects(HttpClient.Redirect.NEVER)
      .build();

  /** Empty R4 rest-hook ping. The recipient retrieves the clinical result with a fresh SMART token. */
  int send(TakereSettings.Partner partner, UUID delivery, String task, String status)
      throws IOException, InterruptedException {
    long timestamp = Instant.now().getEpochSecond();
    String signed = timestamp + "\n" + delivery + "\n" + task + "\n" + status;
    HttpRequest request = HttpRequest.newBuilder(partner.endpoint())
        .timeout(Duration.ofSeconds(5))
        .header("X-Heal-Delivery", delivery.toString())
        .header("X-Heal-Task", task)
        .header("X-Heal-Status", status)
        .header("X-Heal-Timestamp", Long.toString(timestamp))
        .header("X-Heal-Signature", sign(partner.secret(), signed))
        .POST(HttpRequest.BodyPublishers.noBody()).build();
    var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (var ignored = response.body()) {
      return response.statusCode();
    }
  }

  private static String sign(String key, String message) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC signing unavailable");
    }
  }
}
