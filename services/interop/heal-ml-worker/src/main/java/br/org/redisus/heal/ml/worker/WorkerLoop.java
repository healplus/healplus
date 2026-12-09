package br.org.redisus.heal.ml.worker;

import br.org.redisus.heal.ml.store.StoreException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Single polling thread: requeue stale Tasks, process one, back off while idle or unavailable. */
public class WorkerLoop {

  private static final Logger LOG = LoggerFactory.getLogger("heal.ml_worker");

  private final MlWorker worker;
  private final Duration idleDelay;
  private volatile boolean running;
  private Thread thread;

  public WorkerLoop(MlWorker worker, Duration idleDelay) {
    this.worker = worker;
    this.idleDelay = idleDelay;
  }

  public synchronized void start() {
    if (thread != null) {
      return;
    }
    running = true;
    thread = Thread.ofPlatform().name("heal-ml-worker").daemon(false).start(this::run);
  }

  public synchronized void stop() throws InterruptedException {
    running = false;
    if (thread != null) {
      thread.interrupt();
      thread.join(Duration.ofSeconds(30));
      thread = null;
    }
  }

  private void run() {
    while (running) {
      boolean processed;
      try {
        worker.requeueStale();
        processed = worker.runOnce();
      } catch (StoreException e) {
        LOG.warn("FHIR store unavailable: HTTP {}", e.status());
        processed = false;
      } catch (RuntimeException e) {
        LOG.warn("Worker iteration failed: {}", e.getClass().getSimpleName());
        processed = false;
      }
      if (!processed) {
        try {
          Thread.sleep(idleDelay);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }
}
