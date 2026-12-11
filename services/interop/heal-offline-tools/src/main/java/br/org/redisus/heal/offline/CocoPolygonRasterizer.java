package br.org.redisus.heal.offline;

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Grayscale polygon filling adapted from Pillow's Draw.c to preserve legacy COCO mask pixels.
 * Copyright 1996–2006 Fredrik Lundh. Copyright 1997–2006 Secret Labs AB.
 * See META-INF/licenses/Pillow.txt.
 */
final class CocoPolygonRasterizer {
  private CocoPolygonRasterizer() {}

  static void fill(BufferedImage mask, double[] coordinates) {
    for (double value : coordinates) {
      if (!Double.isFinite(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
        throw new ToolException("As coordenadas do polígono COCO precisam ser números finitos.");
      }
    }
    WritableRaster raster = mask.getRaster();
    var edges = new ArrayList<Edge>();
    int firstRow = raster.getHeight() - 1;
    int lastRow = 0;
    int length = coordinates.length;
    for (int point = 0; point < length; point += 2) {
      int next = (point + 2) % length;
      // ImageDraw converts polygon vertices to integers before filling.
      int x1 = (int) coordinates[point];
      int y1 = (int) coordinates[point + 1];
      int x2 = (int) coordinates[next];
      int y2 = (int) coordinates[next + 1];
      if (next == 0 && x1 == x2 && y1 == y2) {
        continue;
      }
      firstRow = Math.min(firstRow, Math.min(y1, y2));
      lastRow = Math.max(lastRow, Math.max(y1, y2));
      if (y1 == y2) {
        drawSpan(raster, y1, Math.min(x1, x2), Math.max(x1, x2));
      } else {
        float slope = (float) ((long) x2 - x1) / ((long) y2 - y1);
        edges.add(new Edge(x1, y1, Math.min(y1, y2), Math.max(y1, y2), slope));
      }
    }
    float[] crossings = new float[edges.size() * 2];
    int upperBound = Math.min(raster.getHeight(), lastRow);
    for (int row = Math.max(0, firstRow); row <= upperBound; row++) {
      int count = 0;
      for (int i = 0; i < edges.size(); i++) {
        Edge edge = edges.get(i);
        if (!edge.intersects(row)) {
          continue;
        }
        float crossing = edge.xAt(row);
        if (row == edge.upper() && row < upperBound) {
          crossings[count++] = crossing;
        } else if (edge.endpoint(row) && edge.slope() != 0) {
          crossing = connectCorner(edges, i, row, crossing);
        }
        crossings[count++] = crossing;
      }
      Arrays.sort(crossings, 0, count);
      for (int i = 1; i < count; i += 2) {
        int start = roundAway(crossings[i - 1]);
        float end = crossings[i];
        int finish = (int) Math.copySign(Math.ceil(Math.abs(end) - 0.5f), end);
        drawSpan(raster, row, start, finish);
      }
    }
  }

  private static float connectCorner(List<Edge> edges, int index, int row, float crossing) {
    Edge edge = edges.get(index);
    int adjacent = row == edge.upper() ? row - 1 : row + 1;
    for (int i = 0; i < index; i++) {
      Edge previous = edges.get(i);
      if (!previous.endpoint(row) || previous.slope() == 0 || !previous.intersects(adjacent)
          || roundAway(crossing) != roundAway(previous.xAt(row))) {
        continue;
      }
      float first = edge.xAt(adjacent);
      float second = previous.xAt(adjacent);
      float rightEdge = Math.max(first, second);
      float leftEdge = Math.min(first, second);
      if (crossing > rightEdge + 1) {
        return roundAway(rightEdge) + 1f;
      }
      if (crossing < leftEdge - 1) {
        return roundAway(leftEdge) - 1f;
      }
      break;
    }
    return crossing;
  }

  private static int roundAway(float value) {
    return (int) Math.copySign(Math.floor(Math.abs(value) + 0.5f), value);
  }

  private static void drawSpan(WritableRaster raster, int row, int from, int to) {
    if (row < 0 || row >= raster.getHeight()) {
      return;
    }
    int last = Math.min(to, raster.getWidth() - 1);
    for (int column = Math.max(from, 0); column <= last; column++) {
      raster.setSample(column, row, 0, 255);
    }
  }

  private record Edge(int x, int y, int lower, int upper, float slope) {
    boolean intersects(int row) {
      return row >= lower && row <= upper;
    }

    boolean endpoint(int row) {
      return row == lower || row == upper;
    }

    float xAt(int row) {
      return ((long) row - y) * slope + x;
    }
  }
}
