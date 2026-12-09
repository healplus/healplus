package br.org.redisus.heal.wound;

import java.util.Arrays;
import org.opencv.core.CvType;
import org.opencv.core.Mat;

/**
 * Element-wise helpers mirroring the NumPy expressions of the Python analyzer. Images are kept as
 * flat row-major arrays: {@code u8} for 8-bit planes (values 0..255 in an int array for clarity),
 * {@code float[]} where NumPy used float32 and {@code double[]} where it used float64, so the
 * arithmetic happens in the same precision.
 */
final class Arrays2 {

  private Arrays2() {}

  /** 8-bit single channel Mat to unsigned values. */
  static int[] u8(Mat mat) {
    byte[] raw = new byte[(int) mat.total()];
    mat.get(0, 0, raw);
    int[] out = new int[raw.length];
    for (int i = 0; i < raw.length; i++) {
      out[i] = raw[i] & 0xFF;
    }
    return out;
  }

  /** 8-bit multi-channel Mat to interleaved unsigned values. */
  static int[] u8Interleaved(Mat mat) {
    byte[] raw = new byte[(int) (mat.total() * mat.channels())];
    mat.get(0, 0, raw);
    int[] out = new int[raw.length];
    for (int i = 0; i < raw.length; i++) {
      out[i] = raw[i] & 0xFF;
    }
    return out;
  }

  /** One channel of an interleaved 8-bit image. */
  static int[] channel(int[] interleaved, int channels, int index) {
    int[] out = new int[interleaved.length / channels];
    for (int i = 0; i < out.length; i++) {
      out[i] = interleaved[i * channels + index];
    }
    return out;
  }

  static Mat matU8(int[] values, int rows, int cols) {
    byte[] raw = new byte[values.length];
    for (int i = 0; i < values.length; i++) {
      raw[i] = (byte) values[i];
    }
    Mat mat = new Mat(rows, cols, CvType.CV_8UC1);
    mat.put(0, 0, raw);
    return mat;
  }

  static Mat matU8Interleaved(int[] values, int rows, int cols, int channels) {
    byte[] raw = new byte[values.length];
    for (int i = 0; i < values.length; i++) {
      raw[i] = (byte) values[i];
    }
    Mat mat = new Mat(rows, cols, CvType.makeType(CvType.CV_8U, channels));
    mat.put(0, 0, raw);
    return mat;
  }

  static float[] f32(Mat mat) {
    float[] out = new float[(int) mat.total()];
    mat.get(0, 0, out);
    return out;
  }

  static double[] f64(Mat mat) {
    double[] out = new double[(int) mat.total()];
    mat.get(0, 0, out);
    return out;
  }

  static Mat matF32(float[] values, int rows, int cols) {
    Mat mat = new Mat(rows, cols, CvType.CV_32FC1);
    mat.put(0, 0, values);
    return mat;
  }

  static Mat matF64(double[] values, int rows, int cols) {
    Mat mat = new Mat(rows, cols, CvType.CV_64FC1);
    mat.put(0, 0, values);
    return mat;
  }

  /** {@code arr.astype(np.float32)} of an 8-bit plane. */
  static Mat toF32(Mat u8) {
    Mat out = new Mat();
    u8.convertTo(out, CvType.CV_32F);
    return out;
  }

  static int count(int[] mask) {
    int n = 0;
    for (int v : mask) {
      if (v != 0) {
        n++;
      }
    }
    return n;
  }

  static double mean(int[] values) {
    double sum = 0;
    for (int v : values) {
      sum += v;
    }
    return values.length == 0 ? Double.NaN : sum / values.length;
  }

  /** Population standard deviation, as {@code np.std}. */
  static double std(int[] values) {
    double mean = mean(values);
    double acc = 0;
    for (int v : values) {
      double d = v - mean;
      acc += d * d;
    }
    return Math.sqrt(acc / values.length);
  }

  static double mean(float[] values) {
    double sum = 0;
    for (float v : values) {
      sum += v;
    }
    return sum / values.length;
  }

  static double std(float[] values) {
    double mean = mean(values);
    double acc = 0;
    for (float v : values) {
      double d = v - mean;
      acc += d * d;
    }
    return Math.sqrt(acc / values.length);
  }

  static double mean(double[] values) {
    double sum = 0;
    for (double v : values) {
      sum += v;
    }
    return sum / values.length;
  }

  static double max(double[] values) {
    double max = Double.NEGATIVE_INFINITY;
    for (double v : values) {
      max = Math.max(max, v);
    }
    return max;
  }

  static float max(float[] values) {
    float max = Float.NEGATIVE_INFINITY;
    for (float v : values) {
      max = Math.max(max, v);
    }
    return max;
  }

  /** {@code np.percentile(..., q)} with the default linear method. */
  static double percentile(double[] values, double q) {
    double[] sorted = values.clone();
    Arrays.sort(sorted);
    return interpolate(sorted, q);
  }

  /**
   * Float32 input: NumPy interpolates in float32, with the weight rounded to float32. Verified
   * bit-exact against NumPy 2 on random inputs.
   */
  static float percentile(float[] values, double q) {
    float[] sorted = values.clone();
    Arrays.sort(sorted);
    int n = sorted.length;
    double fraction = q / 100.0;
    double index = n * fraction + (1 - fraction) - 1;
    int lo = (int) Math.floor(index);
    int hi = Math.min(lo + 1, n - 1);
    double t = index - lo;
    float a = sorted[lo];
    float b = sorted[hi];
    float diff = b - a;
    return t >= 0.5 ? b - diff * (float) (1 - t) : a + diff * (float) t;
  }

  /** 8-bit input: NumPy promotes to float64. */
  static double percentile(int[] values, double q) {
    int[] sorted = values.clone();
    Arrays.sort(sorted);
    double[] widened = new double[sorted.length];
    for (int i = 0; i < sorted.length; i++) {
      widened[i] = sorted[i];
    }
    return interpolate(widened, q);
  }

  private static double interpolate(double[] sorted, double q) {
    int n = sorted.length;
    double fraction = q / 100.0;
    double index = n * fraction + (1 - fraction) - 1;
    int lo = (int) Math.floor(index);
    int hi = Math.min(lo + 1, n - 1);
    double t = index - lo;
    double a = sorted[lo];
    double b = sorted[hi];
    // NumPy's _lerp: switches form at t >= 0.5 for monotonic rounding.
    return t >= 0.5 ? b - (b - a) * (1 - t) : a + (b - a) * t;
  }

  /** {@code np.median} of 8-bit values (mean of the two middle values when even). */
  static double median(int[] values) {
    int[] sorted = values.clone();
    Arrays.sort(sorted);
    int n = sorted.length;
    return n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0;
  }

  static int[] select(int[] values, int[] mask) {
    int[] out = new int[count(mask)];
    int k = 0;
    for (int i = 0; i < values.length; i++) {
      if (mask[i] != 0) {
        out[k++] = values[i];
      }
    }
    return out;
  }

  static float[] select(float[] values, int[] mask) {
    float[] out = new float[count(mask)];
    int k = 0;
    for (int i = 0; i < values.length; i++) {
      if (mask[i] != 0) {
        out[k++] = values[i];
      }
    }
    return out;
  }

  static float[] select(float[] values, boolean[] mask) {
    int n = 0;
    for (boolean b : mask) {
      if (b) {
        n++;
      }
    }
    float[] out = new float[n];
    int k = 0;
    for (int i = 0; i < values.length; i++) {
      if (mask[i]) {
        out[k++] = values[i];
      }
    }
    return out;
  }

  /** Boolean array to a 0/255 plane, as {@code bool.astype(np.uint8) * 255}. */
  static int[] toMask(boolean[] values) {
    int[] out = new int[values.length];
    for (int i = 0; i < values.length; i++) {
      out[i] = values[i] ? 255 : 0;
    }
    return out;
  }
}
