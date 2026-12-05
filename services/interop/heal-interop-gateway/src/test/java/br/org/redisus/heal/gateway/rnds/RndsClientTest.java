package br.org.redisus.heal.gateway.rnds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.org.redisus.heal.gateway.rnds.RndsException.Kind;
import ca.uhn.fhir.context.FhirContext;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Composition;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RndsClientTest {

  private static final String PROFILE = "https://fhir.saude.gov.br/r4/StructureDefinition/BRRegistroAtendimentoClinico-2.0";
  private static final String TOKEN_OK = "{\"access_token\":\"tok-1\",\"expires_in\":1800000}";

  @TempDir Path dir;
  private RndsSettings settings;
  private FakeTransport transport;
  private RndsClient client;

  @BeforeEach
  void setUp() throws IOException {
    settings = homologation(dir);
    transport = new FakeTransport();
    RndsTokenProvider tokens =
        new RndsTokenProvider(settings, transport, Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC));
    client = new RndsClient(settings, tokens, transport, FhirContext.forR4Cached());
  }

  @Test
  void submitsDocumentWithRndsHeadersAndReturnsLocation() {
    transport.reply(200, TOKEN_OK, Map.of());
    transport.reply(201, "", Map.of("Location", List.of("https://ehr-services.hmg.saude.gov.br/api/fhir/r4/Bundle/abc")));

    RndsClient.Submission submission = client.submitDocument(document(), "12345678901");

    assertThat(submission.location()).endsWith("/Bundle/abc");
    FakeTransport.Call post = transport.calls.get(1);
    assertThat(post.uri()).isEqualTo(URI.create("https://ehr-services.hmg.saude.gov.br/api/fhir/r4/Bundle"));
    assertThat(post.headers()).containsEntry("Authorization", "12345678901")
        .containsEntry("X-Authorization-Server", "Bearer tok-1");
    assertThat(transport.calls.get(0).uri().getHost()).isEqualTo("ehr-auth-hmg.saude.gov.br");
  }

  @Test
  void refreshesTokenOnceOn401() {
    transport.reply(200, TOKEN_OK, Map.of());
    transport.reply(401, "", Map.of());
    transport.reply(200, "{\"access_token\":\"tok-2\",\"expires_in\":1800}", Map.of());
    transport.reply(201, "", Map.of("Location", List.of("/api/fhir/r4/Bundle/abc")));

    client.submitDocument(document(), "123456789012345");

    assertThat(transport.calls).hasSize(4);
    assertThat(transport.calls.get(3).headers()).containsEntry("X-Authorization-Server", "Bearer tok-2");
  }

  @Test
  void reportsOnlyKnownOperationOutcomeCodes() {
    transport.reply(200, TOKEN_OK, Map.of());
    transport.reply(422,
        "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"code\":\"invariant\",\"diagnostics\":\"Paciente Fulano\"},{\"code\":\"<script>\"}]}",
        Map.of());

    assertThatThrownBy(() -> client.submitDocument(document(), "12345678901"))
        .isInstanceOfSatisfying(RndsException.class, e -> {
          assertThat(e.kind()).isEqualTo(Kind.SERVER_REJECTED);
          assertThat(e.outcomeCodes()).containsExactly("invariant");
          assertThat(e.getMessage()).doesNotContain("Fulano");
        });
  }

  @Test
  void locationOnForeignHostLeavesStateUnknown() {
    transport.reply(200, TOKEN_OK, Map.of());
    transport.reply(201, "", Map.of("Location", List.of("https://evil.example/Bundle/abc")));

    assertThatThrownBy(() -> client.submitDocument(document(), "12345678901"))
        .isInstanceOfSatisfying(RndsException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNKNOWN_SUBMISSION_STATE));
  }

  @Test
  void transportFailureAfterSendLeavesStateUnknown() {
    transport.reply(200, TOKEN_OK, Map.of());
    transport.failNext = true;

    assertThatThrownBy(() -> client.submitDocument(document(), "12345678901"))
        .isInstanceOfSatisfying(RndsException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNKNOWN_SUBMISSION_STATE));
  }

  @Test
  void rejectsInvalidDocumentsAndProfessionalBeforeAnyCall() {
    Bundle wrongProfile = document();
    ((Composition) wrongProfile.getEntryFirstRep().getResource()).getMeta().getProfile().clear();
    Bundle collection = document().setType(Bundle.BundleType.COLLECTION);

    assertThatThrownBy(() -> client.submitDocument(wrongProfile, "12345678901"))
        .isInstanceOfSatisfying(RndsException.class, e -> assertThat(e.kind()).isEqualTo(Kind.BUNDLE_VALIDATION));
    assertThatThrownBy(() -> client.submitDocument(collection, "12345678901")).isInstanceOf(RndsException.class);
    assertThatThrownBy(() -> client.submitDocument(document(), "abc")).isInstanceOf(RndsException.class);
    assertThat(transport.calls).isEmpty();
  }

  @Test
  void tokenLifetimeAcceptsMillisecondsAndSeconds() {
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    assertThat(RndsTokenProvider.lifetime(json.readTree("1800000"))).isEqualTo(Duration.ofMinutes(30));
    assertThat(RndsTokenProvider.lifetime(json.readTree("1800"))).isEqualTo(Duration.ofMinutes(30));
    assertThatThrownBy(() -> RndsTokenProvider.lifetime(json.readTree("5"))).isInstanceOf(RndsException.class);
  }

  @Test
  void settingsEnforceEnvironmentRules() throws IOException {
    Path cert = Files.writeString(dir.resolve("c.pem"), "x");
    Path key = Files.writeString(dir.resolve("k.pem"), "x");

    assertThatThrownBy(() -> new RndsSettings(RndsSettings.Environment.PRODUCTION, "123", cert, key, List.of(PROFILE),
        "SP", false, null, null)).isInstanceOf(RndsException.class);
    assertThatThrownBy(() -> new RndsSettings(RndsSettings.Environment.HOMOLOGATION, "123", cert, key, List.of(PROFILE),
        "SP", false, null, null)).isInstanceOf(RndsException.class);
    assertThatThrownBy(() -> new RndsSettings(RndsSettings.Environment.HOMOLOGATION, "123", Path.of("c.pem"), key,
        List.of(PROFILE), null, false, null, null)).isInstanceOf(RndsException.class);

    RndsSettings production = new RndsSettings(RndsSettings.Environment.PRODUCTION, "123", cert, key, List.of(PROFILE),
        "sp", true, null, Duration.ofSeconds(10));
    assertThat(production.bundleUrl()).isEqualTo(URI.create("https://sp-ehr-services.saude.gov.br/api/fhir/r4/Bundle"));
  }

  static RndsSettings homologation(Path dir) throws IOException {
    Path cert = Files.writeString(dir.resolve("cert.pem"), "placeholder");
    Path key = Files.writeString(dir.resolve("key.pem"), "placeholder");
    return new RndsSettings(RndsSettings.Environment.HOMOLOGATION, "1234567", cert, key, List.of(PROFILE), null,
        false, null, null);
  }

  private Bundle document() {
    Bundle bundle = new Bundle().setType(Bundle.BundleType.DOCUMENT);
    bundle.getIdentifier().setSystem(settings.bundleIdentifierSystem()).setValue("local-doc-1");
    Composition composition = new Composition();
    composition.getMeta().addProfile(PROFILE);
    composition.setStatus(Composition.CompositionStatus.FINAL);
    composition.setSubject(new Reference("Patient/p1"));
    bundle.addEntry().setFullUrl("urn:uuid:5b1f0f47-29c3-4ac4-a0a3-4c4e6f0a7c11").setResource(composition);
    return bundle;
  }

  static final class FakeTransport implements RndsTransport {
    record Call(String method, URI uri, Map<String, String> headers) {}

    final List<Call> calls = new ArrayList<>();
    final Deque<Response> replies = new ArrayDeque<>();
    boolean failNext;

    void reply(int status, String body, Map<String, List<String>> headers) {
      replies.add(new Response(status, headers, body));
    }

    @Override
    public Response send(String method, URI uri, Map<String, String> headers, String body) throws IOException {
      calls.add(new Call(method, uri, Map.copyOf(headers)));
      if (failNext && "POST".equals(method)) {
        throw new IOException("connection reset");
      }
      return replies.removeFirst();
    }
  }
}
