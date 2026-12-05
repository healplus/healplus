package br.org.redisus.heal.platform.storage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Test and local-development implementation; contents are lost on restart. */
public final class InMemoryObjectStorage implements ObjectStorage {

  private final String bucket;
  private final Map<ObjectRef, byte[]> objects = new ConcurrentHashMap<>();

  public InMemoryObjectStorage(String bucket) {
    this.bucket = bucket;
  }

  @Override
  public StoredObject put(String prefix, byte[] content, String contentType) {
    return putAt(new ObjectRef(bucket, ObjectStorage.newKey(prefix)), content, contentType);
  }

  @Override
  public StoredObject putAt(ObjectRef ref, byte[] content, String contentType) {
    objects.put(ref, content.clone());
    return new StoredObject(ref, contentType, content.length, ObjectStorage.sha256Hex(content));
  }

  @Override
  public byte[] getVerified(ObjectRef ref, String expectedSha256) {
    byte[] content = objects.get(ref);
    if (content == null) {
      throw new ObjectNotFoundException();
    }
    ObjectStorage.verify(content, expectedSha256);
    return content.clone();
  }

  @Override
  public void delete(ObjectRef ref) {
    objects.remove(ref);
  }

  public boolean contains(ObjectRef ref) {
    return objects.containsKey(ref);
  }

  public int size() {
    return objects.size();
  }

  /** Test hook to simulate tampering at rest. */
  public void overwriteForTest(ObjectRef ref, byte[] content) {
    objects.put(ref, content.clone());
  }
}
