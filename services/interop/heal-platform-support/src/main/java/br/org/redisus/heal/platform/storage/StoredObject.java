package br.org.redisus.heal.platform.storage;

/** Metadata of a stored object; the SHA-256 is the custody hash checked on every read. */
public record StoredObject(ObjectRef ref, String contentType, long size, String sha256) {}
