package br.org.redisus.heal.platform.storage;

public class ObjectNotFoundException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public ObjectNotFoundException() {
    super("Stored object not found");
  }
}
