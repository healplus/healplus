package br.org.redisus.heal.wound;

import java.util.ArrayList;
import java.util.List;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.CLAHE;
import org.opencv.imgproc.Imgproc;
import org.opencv.photo.Photo;

/**
 * Lighting analysis and automatic correction, ported from {@code image_enhancer.py} with the
 * parameters of {@code create_medical_enhancer()}. Only the decisions that change the image are
 * ported; report-only metrics (light direction, quality score) are left out.
 */
final class ImageEnhancer {

  /** Lighting metrics that drive the corrections. */
  record Lighting(
      double meanBrightness,
      double uniformityScore,
      double contrastRatio,
      int colorTemperatureK,
      List<Rect> specularRegions,
      List<String> corrections) {}

  private ImageEnhancer() {}

  static Lighting analyze(Mat bgr) {
    int h = bgr.rows();
    int w = bgr.cols();
    int[] lab = Arrays2.u8Interleaved(Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab));
    int[] hsv = Arrays2.u8Interleaved(Cv.cvt(bgr, Imgproc.COLOR_BGR2HSV));
    int[] light = Arrays2.channel(lab, 3, 0);

    // NumPy works on the float32 L channel: float32 pairwise mean and float32 percentiles.
    float[] lightF = new float[light.length];
    for (int i = 0; i < light.length; i++) {
      lightF[i] = light[i];
    }
    double meanBrightness = WoundMasks.meanF32(lightF);
    float p5 = Arrays2.percentile(lightF, 5);
    float p95 = Arrays2.percentile(lightF, 95);
    double contrastRatio = (p95 - p5) / 255.0;

    int cellH = h / 4;
    int cellW = w / 4;
    double[] cells = new double[16];
    for (int i = 0; i < 4; i++) {
      for (int j = 0; j < 4; j++) {
        double sum = 0;
        for (int y = i * cellH; y < (i + 1) * cellH; y++) {
          for (int x = j * cellW; x < (j + 1) * cellW; x++) {
            sum += light[y * w + x];
          }
        }
        cells[i * 4 + j] = sum / ((double) cellH * cellW);
      }
    }
    double cellMean = Arrays2.mean(cells);
    double cellVar = 0;
    for (double c : cells) {
      cellVar += (c - cellMean) * (c - cellMean);
    }
    double uniformity = Math.clamp(1.0 - Math.sqrt(cellVar / cells.length) / (cellMean + 1e-6), 0.0, 1.0);

    int[] interleaved = Arrays2.u8Interleaved(bgr);
    double b = Arrays2.mean(Arrays2.channel(interleaved, 3, 0));
    double r = Arrays2.mean(Arrays2.channel(interleaved, 3, 2));
    double rbRatio = r / (b + 1e-6);
    int temperature = rbRatio > 1.5 ? 2800 : rbRatio > 1.2 ? 3200 : rbRatio > 0.9 ? 5500 : rbRatio > 0.7 ? 6500 : 8000;

    int specularCount = 0;
    int[] specular = new int[h * w];
    for (int i = 0; i < specular.length; i++) {
      if (hsv[i * 3 + 2] > 240 && hsv[i * 3 + 1] < 30) {
        specular[i] = 1;
        specularCount++;
      }
    }
    boolean hasSpecular = specularCount > h * w * 0.005;
    List<Rect> regions = new ArrayList<>();
    if (hasSpecular) {
      List<MatOfPoint> contours = Cv.externalContours(Arrays2.matU8(specular, h, w));
      for (int i = 0; i < Math.min(5, contours.size()); i++) {
        Rect rect = Imgproc.boundingRect(contours.get(i));
        if (rect.width * rect.height > 100) {
          regions.add(rect);
        }
      }
    }

    List<String> corrections = new ArrayList<>();
    if (meanBrightness < 80) {
      corrections.add("increase_brightness");
    } else if (meanBrightness > 200) {
      corrections.add("decrease_brightness");
    } else if (uniformity < 0.6) {
      corrections.add("correct_illumination");
    } else if (hasSpecular) {
      corrections.add("remove_specular");
    } else if (temperature < 3500 || temperature > 7000) {
      corrections.add("white_balance");
    }
    if (contrastRatio < 0.3) {
      corrections.add("enhance_contrast");
    }
    return new Lighting(meanBrightness, uniformity, contrastRatio, temperature, regions, List.copyOf(corrections));
  }

  static Mat correct(Mat bgr, Lighting lighting) {
    Mat result = bgr.clone();
    for (String correction : lighting.corrections()) {
      result = switch (correction) {
        case "increase_brightness" -> adjustBrightness(result, 1.3f);
        case "decrease_brightness" -> adjustBrightness(result, 0.8f);
        case "correct_illumination" -> correctUnevenIllumination(result);
        case "white_balance" -> whiteBalance(result);
        case "enhance_contrast" -> claheOnLightness(result);
        case "remove_specular" -> reduceSpecular(result, lighting.specularRegions());
        default -> result;
      };
    }
    return result;
  }

  private static Mat adjustBrightness(Mat bgr, float factor) {
    int[] lab = Arrays2.u8Interleaved(Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab));
    for (int i = 0; i < lab.length; i += 3) {
      float value = Math.clamp(lab[i] * factor, 0f, 255f);
      lab[i] = (int) value;
    }
    return Cv.cvt(Arrays2.matU8Interleaved(lab, bgr.rows(), bgr.cols(), 3), Imgproc.COLOR_Lab2BGR);
  }

  private static Mat correctUnevenIllumination(Mat bgr) {
    Mat labMat = Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab);
    int[] lab = Arrays2.u8Interleaved(labMat);
    int[] light = Arrays2.channel(lab, 3, 0);
    float[] lightF = new float[light.length];
    for (int i = 0; i < light.length; i++) {
      lightF[i] = light[i];
    }
    float[] background = Arrays2.f32(Cv.gaussian(Arrays2.matF32(lightF, bgr.rows(), bgr.cols()), 55, 0));
    for (int i = 0; i < light.length; i++) {
      float corrected = lightF[i] / (background[i] + 1e-6f) * 128f;
      lab[i * 3] = (int) Math.clamp(corrected, 0f, 255f);
    }
    return Cv.cvt(Arrays2.matU8Interleaved(lab, bgr.rows(), bgr.cols(), 3), Imgproc.COLOR_Lab2BGR);
  }

  /** Gray-world balance; the global mean is recomputed after each channel, as in Python. */
  private static Mat whiteBalance(Mat bgr) {
    int[] values = Arrays2.u8Interleaved(bgr);
    float[] result = new float[values.length];
    for (int i = 0; i < values.length; i++) {
      result[i] = values[i];
    }
    for (int c = 0; c < 3; c++) {
      double channelSum = 0;
      for (int i = c; i < result.length; i += 3) {
        channelSum += result[i];
      }
      float channelMean = (float) (channelSum / (result.length / 3));
      double allSum = 0;
      for (float v : result) {
        allSum += v;
      }
      float grayTarget = (float) (allSum / result.length);
      float ratio = grayTarget / (channelMean + 1e-6f);
      for (int i = c; i < result.length; i += 3) {
        result[i] = result[i] * ratio;
      }
    }
    int[] out = new int[values.length];
    for (int i = 0; i < out.length; i++) {
      out[i] = (int) Math.clamp(result[i], 0f, 255f);
    }
    return Arrays2.matU8Interleaved(out, bgr.rows(), bgr.cols(), 3);
  }

  private static Mat claheOnLightness(Mat bgr) {
    Mat lab = Cv.cvt(bgr, Imgproc.COLOR_BGR2Lab);
    List<Mat> planes = new ArrayList<>();
    Core.split(lab, planes);
    CLAHE clahe = Imgproc.createCLAHE(2.5, new Size(8, 8));
    Mat equalized = new Mat();
    clahe.apply(planes.get(0), equalized);
    planes.set(0, equalized);
    Mat merged = new Mat();
    Core.merge(planes, merged);
    return Cv.cvt(merged, Imgproc.COLOR_Lab2BGR);
  }

  private static Mat reduceSpecular(Mat bgr, List<Rect> regions) {
    if (regions.isEmpty()) {
      return bgr;
    }
    Mat mask = Cv.zeros(bgr.rows(), bgr.cols());
    for (Rect rect : regions) {
      Cv.fillRect(mask, rect.x, rect.y, rect.x + rect.width, rect.y + rect.height, 255);
    }
    Mat out = new Mat();
    Photo.inpaint(bgr, mask, out, 5, Photo.INPAINT_TELEA);
    return out;
  }
}
