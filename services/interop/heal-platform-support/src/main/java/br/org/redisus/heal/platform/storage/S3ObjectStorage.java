package br.org.redisus.heal.platform.storage;

import java.net.URI;
import java.util.Map;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

/**
 * S3-compatible implementation (AWS S3, Supabase Storage S3 endpoint, SeaweedFS in development).
 * Credentials come from the standard AWS provider chain (environment, profile or workload
 * identity), never from configuration files in the repository.
 */
public final class S3ObjectStorage implements ObjectStorage, AutoCloseable {

  static final String SHA256_METADATA = "heal-sha256";

  private final S3Client client;
  private final String bucket;
  private final boolean serverSideEncryption;

  public S3ObjectStorage(S3Client client, String bucket, boolean serverSideEncryption) {
    this.client = client;
    this.bucket = bucket;
    this.serverSideEncryption = serverSideEncryption;
  }

  public static S3ObjectStorage create(
      String endpoint, String region, String bucket, boolean pathStyle, boolean serverSideEncryption) {
    var builder =
        S3Client.builder()
            .region(Region.of(region))
            .credentialsProvider(DefaultCredentialsProvider.builder().build())
            .httpClientBuilder(UrlConnectionHttpClient.builder())
            .forcePathStyle(pathStyle);
    if (endpoint != null && !endpoint.isBlank()) {
      builder.endpointOverride(URI.create(endpoint));
    }
    return new S3ObjectStorage(builder.build(), bucket, serverSideEncryption);
  }

  @Override
  public StoredObject put(String prefix, byte[] content, String contentType) {
    return putAt(new ObjectRef(bucket, ObjectStorage.newKey(prefix)), content, contentType);
  }

  @Override
  public StoredObject putAt(ObjectRef ref, byte[] content, String contentType) {
    String sha256 = ObjectStorage.sha256Hex(content);
    var request =
        PutObjectRequest.builder()
            .bucket(ref.bucket())
            .key(ref.key())
            .contentType(contentType)
            .contentLength((long) content.length)
            .metadata(Map.of(SHA256_METADATA, sha256));
    if (serverSideEncryption) {
      request.serverSideEncryption(ServerSideEncryption.AES256);
    }
    client.putObject(request.build(), RequestBody.fromBytes(content));
    return new StoredObject(ref, contentType, content.length, sha256);
  }

  @Override
  public byte[] getVerified(ObjectRef ref, String expectedSha256) {
    ResponseBytes<GetObjectResponse> response;
    try {
      response = client.getObjectAsBytes(GetObjectRequest.builder().bucket(ref.bucket()).key(ref.key()).build());
    } catch (NoSuchKeyException e) {
      throw new ObjectNotFoundException();
    }
    byte[] content = response.asByteArray();
    ObjectStorage.verify(content, expectedSha256);
    return content;
  }

  @Override
  public void delete(ObjectRef ref) {
    client.deleteObject(DeleteObjectRequest.builder().bucket(ref.bucket()).key(ref.key()).build());
  }

  @Override
  public void close() {
    client.close();
  }
}
