package br.org.redisus.heal.offline;

import java.math.BigInteger;
import java.util.Collections;
import java.util.List;

/** Matches the seeded CPython Random.shuffle used by archived dataset splits. */
final class PythonShuffle {
  private final int[] state = new int[624];
  private int index = state.length;

  private PythonShuffle(BigInteger seed) {
    BigInteger magnitude = seed.abs();
    int[] words = new int[Math.max(1, (magnitude.bitLength() + 31) / 32)];
    for (int i = 0; i < words.length; i++) {
      words[i] = magnitude.intValue();
      magnitude = magnitude.shiftRight(32);
    }

    state[0] = 19650218;
    for (int i = 1; i < state.length; i++) {
      state[i] = 1812433253 * mix(state[i - 1]) + i;
    }
    int position = 1;
    for (int i = 0; i < Math.max(state.length, words.length); i++) {
      int word = i % words.length;
      state[position] = (state[position] ^ (1664525 * mix(state[position - 1]))) + words[word] + word;
      position = advance(position);
    }
    for (int i = 0; i < state.length - 1; i++) {
      state[position] = (state[position] ^ (1566083941 * mix(state[position - 1]))) - position;
      position = advance(position);
    }
    state[0] = 0x80000000;
  }

  static void shuffle(List<?> values, BigInteger seed) {
    var random = new PythonShuffle(seed);
    for (int i = values.size() - 1; i > 0; i--) {
      Collections.swap(values, i, random.below(i + 1));
    }
  }

  private static int mix(int value) {
    return value ^ (value >>> 30);
  }

  private int advance(int position) {
    if (position + 1 < state.length) {
      return position + 1;
    }
    state[0] = state[state.length - 1];
    return 1;
  }

  private int below(int bound) {
    int bits = Integer.SIZE - Integer.numberOfLeadingZeros(bound);
    int value;
    do {
      value = next() >>> (Integer.SIZE - bits);
    } while (value >= bound);
    return value;
  }

  private int next() {
    if (index == state.length) {
      for (int i = 0; i < state.length; i++) {
        int combined = (state[i] & 0x80000000) | (state[(i + 1) % state.length] & 0x7fffffff);
        int twist = (combined & 1) == 1 ? 0x9908b0df : 0;
        state[i] = state[(i + 397) % state.length] ^ (combined >>> 1) ^ twist;
      }
      index = 0;
    }
    int value = state[index++];
    value ^= value >>> 11;
    value ^= (value << 7) & 0x9d2c5680;
    value ^= (value << 15) & 0xefc60000;
    return value ^ (value >>> 18);
  }
}
