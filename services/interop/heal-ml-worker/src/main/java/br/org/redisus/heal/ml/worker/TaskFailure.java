package br.org.redisus.heal.ml.worker;

/** Ends a Task without retry; {@link #reason()} is a stable code that is safe to log and store. */
public final class TaskFailure extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String reason;
  private final boolean rejected;

  public TaskFailure(String reason, boolean rejected) {
    super(reason, null, false, false);
    this.reason = reason;
    this.rejected = rejected;
  }

  public static TaskFailure failed(String reason) {
    return new TaskFailure(reason, false);
  }

  public static TaskFailure rejected(String reason) {
    return new TaskFailure(reason, true);
  }

  public String reason() {
    return reason;
  }

  public boolean rejected() {
    return rejected;
  }
}
