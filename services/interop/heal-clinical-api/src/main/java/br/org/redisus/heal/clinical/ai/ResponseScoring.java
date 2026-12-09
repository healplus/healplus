package br.org.redisus.heal.clinical.ai;

/** Port of {@code _score_chat_response}: favours longer, structured Markdown answers. */
final class ResponseScoring {

  private ResponseScoring() {}

  static double chat(String text) {
    if (text == null || text.isEmpty()) {
      return -1.0;
    }
    String stripped = text.strip();
    if (stripped.length() < 10) {
      return 0.0;
    }
    double score = 1.0;
    if (stripped.contains("\n-") || stripped.contains("\n*")) {
      score += 2.0;
    }
    if (stripped.contains("###") || stripped.contains("##")) {
      score += 1.5;
    }
    if (stripped.contains("**")) {
      score += 1.0;
    }
    return score + Math.min(stripped.length() / 500.0, 1.5);
  }
}
