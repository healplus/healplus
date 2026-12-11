package br.org.redisus.heal.training;

final class TrainingFailure extends RuntimeException {
  TrainingFailure(String message) {
    super(message);
  }
}
