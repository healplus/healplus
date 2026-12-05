package br.org.redisus.heal.platform.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ObjectStorageTest {

  private final InMemoryObjectStorage storage = new InMemoryObjectStorage("heal-clinical");

  @Test
  void storesUnderRandomKeysAndVerifiesOnRead() {
    StoredObject stored = storage.put("images", new byte[] {1, 2, 3}, "image/jpeg");
    assertThat(stored.ref().key()).startsWith("images/");
    assertThat(stored.size()).isEqualTo(3);
    assertThat(storage.getVerified(stored.ref(), stored.sha256())).containsExactly(1, 2, 3);
  }

  @Test
  void refusesTamperedContent() {
    StoredObject stored = storage.put("images", new byte[] {1, 2, 3}, "image/jpeg");
    storage.overwriteForTest(stored.ref(), new byte[] {9});
    assertThatThrownBy(() -> storage.getVerified(stored.ref(), stored.sha256())).isInstanceOf(IntegrityException.class);
    assertThatThrownBy(() -> storage.getVerified(stored.ref(), null)).isInstanceOf(IntegrityException.class);
  }

  @Test
  void urnRoundTripRejectsTraversal() {
    StoredObject stored = storage.put("masks", new byte[] {1}, "image/png");
    assertThat(ObjectRef.parse(stored.ref().toUrn())).isEqualTo(stored.ref());
    assertThatThrownBy(() -> ObjectRef.parse("urn:heal:object:heal-clinical:../etc/passwd"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ObjectRef.parse("https://example.org/x")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ObjectStorage.newKey("Patient 1")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void missingObjectsAreReported() {
    ObjectRef ref = new ObjectRef("heal-clinical", "images/00000000-0000-0000-0000-000000000000");
    assertThatThrownBy(() -> storage.getVerified(ref, "x")).isInstanceOf(ObjectNotFoundException.class);
  }
}
