package br.org.redisus.heal.wound;

/** Loads the OpenCV natives bundled in the openpnp artifact once per JVM. */
public final class OpenCv {

  private static volatile boolean loaded;

  private OpenCv() {}

  public static void load() {
    if (!loaded) {
      synchronized (OpenCv.class) {
        if (!loaded) {
          nu.pattern.OpenCV.loadLocally();
          loaded = true;
        }
      }
    }
  }
}
