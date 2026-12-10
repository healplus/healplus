package br.org.redisus.heal.offline;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class ArtifactFetcher {
  private static final int TIMEOUT_MILLIS = 30_000;
  private static final int MAX_REDIRECTS = 5;

  private ArtifactFetcher() {}

  static void fetch(String source, Path destination, String expectedHex, long maxBytes) throws IOException {
    byte[] expected = expectedDigest(expectedHex);
    if (maxBytes <= 0) {
      throw new ToolException("--max-bytes deve ser positivo.");
    }
    URI uri = sourceUri(source, true);
    Path target = destination.toAbsolutePath().normalize();
    Path temporary = null;
    try {
      Files.createDirectories(target.getParent());
      temporary = Files.createTempFile(target.getParent(), ".heal-artifact-", ".part");
      MessageDigest digest = sha256();
      try (InputStream sourceStream = open(uri); var output = Files.newOutputStream(temporary)) {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        int length;
        while ((length = sourceStream.read(buffer)) != -1) {
          if (length > maxBytes - total) {
            throw new ToolException("O artefato excede o limite de tamanho.");
          }
          total += length;
          digest.update(buffer, 0, length);
          output.write(buffer, 0, length);
        }
      }
      if (!MessageDigest.isEqual(expected, digest.digest())) {
        throw new ToolException("O SHA-256 do artefato difere do manifesto.");
      }
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      temporary = null;
    } finally {
      if (temporary != null) {
        Files.deleteIfExists(temporary);
      }
    }
  }

  private static byte[] expectedDigest(String hex) {
    String value = hex.strip();
    if (value.length() != 64) {
      throw new ToolException("O SHA-256 esperado deve ter 64 caracteres hexadecimais.");
    }
    try {
      return HexFormat.of().parseHex(value);
    } catch (IllegalArgumentException failure) {
      throw new ToolException("O SHA-256 esperado deve ter 64 caracteres hexadecimais.");
    }
  }

  static URI sourceUri(String value, boolean allowLocal) {
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException failure) {
      throw new ToolException("URI do artefato inválida.");
    }
    if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new ToolException("A URI do artefato não pode conter credenciais, parâmetros ou fragmento.");
    }
    if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null) {
      return uri;
    }
    if (allowLocal && "file".equalsIgnoreCase(uri.getScheme()) && uri.getRawAuthority() == null
        && uri.getRawPath() != null && !uri.getRawPath().startsWith("//")) {
      return uri;
    }
    throw new ToolException("Use uma URI HTTPS ou file:// para um arquivo local.");
  }

  static InputStream open(URI uri) throws IOException {
    if ("file".equalsIgnoreCase(uri.getScheme())) {
      return Files.newInputStream(Path.of(uri));
    }
    for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
      var connection = (HttpURLConnection) uri.toURL().openConnection();
      connection.setInstanceFollowRedirects(false);
      connection.setConnectTimeout(TIMEOUT_MILLIS);
      connection.setReadTimeout(TIMEOUT_MILLIS);
      boolean handedOff = false;
      try {
        int status = connection.getResponseCode();
        if (status == HttpURLConnection.HTTP_OK) {
          InputStream stream = connection.getInputStream();
          handedOff = true;
          return new FilterInputStream(stream) {
            @Override
            public void close() throws IOException {
              try {
                super.close();
              } finally {
                connection.disconnect();
              }
            }
          };
        }
        if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
          throw new ToolException("O servidor recusou o download do artefato.");
        }
        String location = connection.getHeaderField("Location");
        if (location == null || location.isBlank()) {
          throw new ToolException("Redirecionamento sem destino válido.");
        }
        uri = resolveRedirect(uri, location);
      } finally {
        if (!handedOff) {
          connection.disconnect();
        }
      }
    }
    throw new ToolException("O servidor excedeu o limite de redirecionamentos.");
  }

  static URI resolveRedirect(URI base, String location) {
    try {
      return sourceUri(base.resolve(location).toString(), false);
    } catch (IllegalArgumentException failure) {
      throw new ToolException("Redirecionamento com URI inválida.");
    }
  }

  static String sha256(Path path) throws IOException {
    var digest = sha256();
    try (var input = new DigestInputStream(Files.newInputStream(path), digest)) {
      input.transferTo(java.io.OutputStream.nullOutputStream());
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 indisponível", failure);
    }
  }
}
