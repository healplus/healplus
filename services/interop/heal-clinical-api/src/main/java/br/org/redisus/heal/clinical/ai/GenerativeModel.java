package br.org.redisus.heal.clinical.ai;

import java.util.Optional;

/** Server-side generative model. Empty when no provider is configured or every call failed. */
public interface GenerativeModel {

  boolean configured();

  Optional<String> generate(String prompt, String systemInstruction);
}
