package br.org.redisus.heal.ml.quality;

/** Loads the OpenCV natives bundled in the openpnp artifact once per JVM. */
final class OpenCvRuntime {

  private static volatile boolean loaded;

  private OpenCvRuntime() {}

  static void load() {
    if (!loaded) {
      synchronized (OpenCvRuntime.class) {
        if (!loaded) {
          nu.pattern.OpenCV.loadLocally();
          loaded = true;
        }
      }
    }
  }
}
