package br.org.redisus.heal.offline;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/** Local-only human review of indexed segmentation masks. */
final class SegmentationMaskReview {
  private static final int MAX_SIDE = 420;

  private SegmentationMaskReview() {}

  record Result(int prepared, int invalid) {}

  static Result review(
      SegmentationSamples.Discovery discovery,
      MaskTaxonomy taxonomy,
      int maxSamples,
      double alpha,
      Path contactSheet,
      Path reviewCsv)
      throws IOException {
    if (maxSamples <= 0 || !Double.isFinite(alpha) || alpha < 0 || alpha > 1) {
      throw new IllegalArgumentException("Amostras e opacidade fora do intervalo permitido.");
    }
    if (contactSheet == null && reviewCsv == null) {
      throw new IllegalArgumentException("Informe um CSV para a revisão interativa.");
    }
    if (contactSheet == null && java.awt.GraphicsEnvironment.isHeadless()) {
      throw new ToolException(
          "A revisão interativa requer ambiente gráfico. Use --contact-sheet para salvar um mosaico"
              + " PNG.");
    }
    if (contactSheet != null && !DatasetImages.extension(contactSheet).equals("png")) {
      throw new ToolException("A folha de contato deve usar a extensão PNG.");
    }
    Map<String, Decision> prior =
        contactSheet != null || reviewCsv == null ? Map.of() : readDecisions(reviewCsv);
    List<SegmentationSamples.Sample> candidates =
        discovery.samples().stream().limit(maxSamples).toList();
    boolean sheetMode = contactSheet != null;
    List<ReviewImage> images = new ArrayList<>();
    int invalid = 0;
    for (var sample : candidates) {
      try {
        ReviewImage image = load(sample, taxonomy, alpha);
        images.add(image);
      } catch (IOException | IllegalArgumentException failure) {
        invalid++;
      }
    }
    if (images.isEmpty()) {
      throw new ToolException("Nenhum par válido foi encontrado para revisão.");
    }
    if (sheetMode) {
      writeContactSheet(images, contactSheet);
    } else {
      boolean completed = images.stream().allMatch(image -> prior.containsKey(image.sampleId()));
      openReview(images, reviewCsv, completed);
    }
    return new Result(images.size(), invalid);
  }

  record ReviewImage(
      String sampleId,
      BufferedImage original,
      IndexedMask mask,
      BufferedImage coloredMask,
      BufferedImage overlay) {}

  static BufferedImage overlay(
      BufferedImage source, IndexedMask mask, MaskTaxonomy taxonomy, double alpha) {
    if (source.getWidth() != mask.width()
        || source.getHeight() != mask.height()
        || !Double.isFinite(alpha)
        || alpha < 0
        || alpha > 1) {
      throw new IllegalArgumentException("Imagem, máscara ou opacidade inválida.");
    }
    var output =
        new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < source.getHeight(); y++) {
      for (int x = 0; x < source.getWidth(); x++) {
        int rgb = source.getRGB(x, y) & 0xffffff;
        int value = Byte.toUnsignedInt(mask.values()[y * mask.width() + x]);
        if (value != 0) rgb = blend(rgb, taxonomy.color(value), alpha);
        output.setRGB(x, y, rgb);
      }
    }
    return output;
  }

  private static int blend(int base, int color, double alpha) {
    int r = channel((base >>> 16) & 255, (color >>> 16) & 255, alpha);
    int g = channel((base >>> 8) & 255, (color >>> 8) & 255, alpha);
    int b = channel(base & 255, color & 255, alpha);
    return (r << 16) | (g << 8) | b;
  }

  private static int channel(int base, int color, double alpha) {
    return (int) Math.max(0, Math.min(255, (float) (1 - alpha) * base + (float) alpha * color));
  }

  static ReviewImage load(SegmentationSamples.Sample sample, MaskTaxonomy taxonomy, double alpha)
      throws IOException {
    if (sample.maskPath() == null) throw new IOException("mask_missing");
    BufferedImage original =
        orient(
            rgb(DatasetImages.read(sample.imagePath())),
            SegmentationAuditProperties.exifOrientation(sample.imagePath()));
    IndexedMask mask = IndexedMask.read(sample.maskPath());
    if (mask.width() != original.getWidth() || mask.height() != original.getHeight()) {
      throw new IOException("mask_dimensions_mismatch");
    }
    for (byte raw : mask.values()) {
      int value = Byte.toUnsignedInt(raw);
      if (!taxonomy.valid(value) && value != taxonomy.ignoreIndex()) {
        throw new IOException("mask_value_outside_taxonomy");
      }
    }
    return preview(sample.sampleId(), original, mask, taxonomy, alpha);
  }

  private static ReviewImage preview(
      String sampleId,
      BufferedImage original,
      IndexedMask mask,
      MaskTaxonomy taxonomy,
      double alpha) {
    double scale =
        Math.min(1d, (double) MAX_SIDE / Math.max(original.getWidth(), original.getHeight()));
    int width = Math.max(1, (int) Math.round(original.getWidth() * scale));
    int height = Math.max(1, (int) Math.round(original.getHeight() * scale));
    BufferedImage sourceSmall = resize(original, width, height, false);
    BufferedImage coloredSmall = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    BufferedImage overlaySmall = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    byte[] maskSmall = new byte[width * height];
    for (int y = 0; y < height; y++) {
      int sy = Math.min(mask.height() - 1, (int) ((long) y * mask.height() / height));
      for (int x = 0; x < width; x++) {
        int sx = Math.min(mask.width() - 1, (int) ((long) x * mask.width() / width));
        int value = Byte.toUnsignedInt(mask.values()[sy * mask.width() + sx]);
        maskSmall[y * width + x] = (byte) value;
        int maskColor = taxonomy.color(value);
        coloredSmall.setRGB(x, y, maskColor);
        int sourceColor = sourceSmall.getRGB(x, y) & 0xffffff;
        overlaySmall.setRGB(x, y, value == 0 ? sourceColor : blend(sourceColor, maskColor, alpha));
      }
    }
    return new ReviewImage(
        sampleId,
        sourceSmall,
        new IndexedMask(width, height, maskSmall),
        coloredSmall,
        overlaySmall);
  }

  private static BufferedImage resize(
      BufferedImage source, int width, int height, boolean nearest) {
    BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = result.createGraphics();
    try {
      graphics.setRenderingHint(
          java.awt.RenderingHints.KEY_INTERPOLATION,
          nearest
              ? java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
              : java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      graphics.drawImage(source, 0, 0, width, height, null);
    } finally {
      graphics.dispose();
    }
    return result;
  }

  private static void writeContactSheet(List<ReviewImage> images, Path destination)
      throws IOException {
    int cellW = MAX_SIDE, cellH = MAX_SIDE + 34, gap = 14;
    long widthLong = (long) cellW * 3 + gap * 4;
    long heightLong = (long) images.size() * (cellH + gap) + gap;
    if (heightLong > Integer.MAX_VALUE || widthLong * heightLong > 40_000_000L) {
      throw new IOException("contact_sheet_pixel_limit");
    }
    int width = (int) widthLong;
    int height = (int) heightLong;
    var sheet = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = sheet.createGraphics();
    try {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, width, height);
      g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
      for (int row = 0; row < images.size(); row++) {
        var item = images.get(row);
        int y = gap + row * (cellH + gap);
        BufferedImage[] parts = {item.original(), item.coloredMask(), item.overlay()};
        String[] labels = {"Imagem original", "Máscara indexada", "Overlay"};
        for (int col = 0; col < 3; col++) {
          int x = gap + col * (cellW + gap);
          g.setColor(Color.BLACK);
          g.drawString(labels[col] + (col == 0 ? " · " + item.sampleId() : ""), x, y + 15);
          g.drawImage(fit(parts[col], cellW, MAX_SIDE), x, y + 22, null);
        }
      }
    } finally {
      g.dispose();
    }
    try (var bytes = new ByteArrayOutputStream()) {
      if (!ImageIO.write(sheet, "png", bytes)) {
        throw new IOException("contact_sheet_write_failed");
      }
      Reports.writeBytes(destination, bytes.toByteArray());
    }
  }

  private static BufferedImage fit(BufferedImage source, int maxW, int maxH) {
    double scale =
        Math.min(
            1, Math.min((double) maxW / source.getWidth(), (double) maxH / source.getHeight()));
    int w = Math.max(1, (int) Math.round(source.getWidth() * scale));
    int h = Math.max(1, (int) Math.round(source.getHeight() * scale));
    var result = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    var g = result.createGraphics();
    try {
      g.drawImage(source, 0, 0, w, h, null);
    } finally {
      g.dispose();
    }
    return result;
  }

  private static void openReview(List<ReviewImage> images, Path csv, boolean completed)
      throws IOException {
    Path path = csv.toAbsolutePath().normalize();
    Map<String, Decision> existing = readDecisions(path);
    var decisions = new LinkedHashMap<>(existing);
    var stateRef = new AtomicReference<ReviewWindow>();
    try {
      SwingUtilities.invokeAndWait(
          () -> {
            ReviewWindow state = new ReviewWindow(images, path, decisions, completed);
            stateRef.set(state);
            state.show();
          });
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Revisão interrompida antes da abertura da janela.", e);
    } catch (java.lang.reflect.InvocationTargetException e) {
      throw new IOException("Não foi possível abrir a janela de revisão.", e.getCause());
    }
    CountDownLatch closed = stateRef.get().closed;
    try {
      closed.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      SwingUtilities.invokeLater(() -> stateRef.get().frame.dispose());
      throw new IOException("Revisão interrompida.", e);
    }
  }

  private static final class ReviewWindow {
    final List<ReviewImage> images;
    final Path csv;
    final Map<String, Decision> decisions;
    final boolean completed;
    final CountDownLatch closed = new CountDownLatch(1);
    int index;
    final JFrame frame = new JFrame("Revisão local de máscaras");
    final JLabel status = new JLabel(" ", JLabel.CENTER);
    final JPanel pictures = new JPanel(new GridLayout(1, 3, 12, 0));

    ReviewWindow(
        List<ReviewImage> images, Path csv, Map<String, Decision> decisions, boolean completed) {
      this.images = images;
      this.csv = csv;
      this.decisions = decisions;
      this.completed = completed;
      for (int i = 0; i < images.size(); i++) {
        if (!decisions.containsKey(images.get(i).sampleId())) {
          index = i;
          break;
        }
      }
    }

    void show() {
      frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
      frame.addWindowListener(
          new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
              closed.countDown();
            }
          });
      frame.setLayout(new BorderLayout(8, 8));
      pictures.setBorder(BorderFactory.createEmptyBorder(10, 10, 0, 10));
      frame.add(pictures, BorderLayout.CENTER);
      frame.add(status, BorderLayout.NORTH);
      JPanel actions = new JPanel();
      JButton previous = button("Anterior", "Voltar à amostra anterior", () -> move(-1));
      JButton next = button("Próxima", "Avançar para a próxima amostra", () -> move(1));
      actions.add(previous);
      actions.add(button("Aprovar", "Aprovar a máscara atual", () -> decide("approved", "")));
      actions.add(
          button(
              "Revisar",
              "Marcar para revisão profissional",
              () -> decide("requires_review", "annotation_disagreement")));
      actions.add(
          button(
              "Inválida",
              "Marcar imagem ou máscara inválida",
              () -> decide("invalid", "invalid_image_or_mask")));
      actions.add(next);
      actions.add(button("Fechar", "Fechar a revisão", frame::dispose));
      frame.add(actions, BorderLayout.SOUTH);
      bind(KeyEvent.VK_LEFT, "previous", () -> move(-1));
      bind(KeyEvent.VK_RIGHT, "next", () -> move(1));
      bind(KeyEvent.VK_A, "approve", () -> decide("approved", ""));
      bind(KeyEvent.VK_R, "review", () -> decide("requires_review", "annotation_disagreement"));
      bind(KeyEvent.VK_I, "invalid", () -> decide("invalid", "invalid_image_or_mask"));
      bind(KeyEvent.VK_N, "forward", () -> move(1));
      bind(KeyEvent.VK_P, "backward", () -> move(-1));
      bind(KeyEvent.VK_Q, "close", frame::dispose);
      bind(KeyEvent.VK_ESCAPE, "escape", frame::dispose);
      frame.setMinimumSize(new Dimension(1000, 580));
      frame.setSize(1250, 720);
      frame.setLocationByPlatform(true);
      draw();
      frame.setVisible(true);
    }

    JButton button(String text, String accessible, Runnable action) {
      JButton button = new JButton(text);
      button.getAccessibleContext().setAccessibleName(accessible);
      button.addActionListener(e -> action.run());
      return button;
    }

    void bind(int key, String name, Runnable action) {
      frame
          .getRootPane()
          .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
          .put(KeyStroke.getKeyStroke(key, 0), name);
      frame
          .getRootPane()
          .getActionMap()
          .put(
              name,
              new AbstractAction() {
                public void actionPerformed(java.awt.event.ActionEvent e) {
                  action.run();
                }
              });
    }

    void move(int amount) {
      index = Math.max(0, Math.min(images.size() - 1, index + amount));
      draw();
    }

    void draw() {
      pictures.removeAll();
      var item = images.get(index);
      BufferedImage[] parts = {item.original(), item.coloredMask(), item.overlay()};
      String[] names = {"Imagem original", "Máscara indexada", "Overlay"};
      for (int i = 0; i < parts.length; i++) {
        JLabel view = new JLabel(new ImageIcon(fit(parts[i], 390, 500)));
        view.setVerticalTextPosition(JLabel.TOP);
        view.setHorizontalTextPosition(JLabel.CENTER);
        view.setText(names[i]);
        view.getAccessibleContext().setAccessibleName(names[i] + ", amostra " + item.sampleId());
        pictures.add(new JScrollPane(view));
      }
      Decision prior = decisions.get(item.sampleId());
      String previous =
          prior == null
              ? "pendente"
              : prior.status() + (prior.reason().isBlank() ? "" : " (" + prior.reason() + ")");
      String progress =
          completed ? "Seleção concluída. Decisões existentes podem ser corrigidas. · " : "";
      status.setText(
          progress
              + "Amostra pseudônima "
              + item.sampleId()
              + " · "
              + (index + 1)
              + "/"
              + images.size()
              + " · decisão atual: "
              + previous);
      frame.revalidate();
      frame.repaint();
    }

    void decide(String status, String reason) {
      String sampleId = images.get(index).sampleId();
      try {
        saveDecision(csv, sampleId, status, reason);
        decisions.clear();
        decisions.putAll(readDecisions(csv));
        move(1);
      } catch (IOException failure) {
        javax.swing.JOptionPane.showMessageDialog(
            frame,
            "Não foi possível salvar a decisão. Verifique o acesso ao arquivo e tente novamente.",
            "Falha ao salvar",
            javax.swing.JOptionPane.ERROR_MESSAGE);
      }
    }
  }

  record Decision(String status, String reason) {}

  static Map<String, Decision> readDecisions(Path path) throws IOException {
    if (!Files.exists(path)) {
      return Map.of();
    }
    var found = new LinkedHashMap<String, Decision>();
    for (var row : DatasetManifest.records(path)) {
      String id = row.path("sample_id").asString("");
      String status = row.path("review_status").asString("");
      if (!id.matches("sample-[a-f0-9]{16}")
          || !List.of("approved", "requires_review", "invalid").contains(status)) {
        throw new IOException("CSV de revisão contém identificador ou estado inválido.");
      }
      found.put(id, new Decision(status, row.path("reason_code").asString("")));
    }
    return found;
  }

  static synchronized void saveDecision(Path path, String sampleId, String status, String reason)
      throws IOException {
    if (sampleId == null
        || !sampleId.matches("sample-[a-f0-9]{16}")
        || !List.of("approved", "requires_review", "invalid").contains(status)) {
      throw new IllegalArgumentException("Identificador ou estado da decisão inválido.");
    }
    Map<String, Decision> current = new LinkedHashMap<>(readDecisions(path));
    current.put(sampleId, new Decision(status, reason == null ? "" : reason));
    StringBuilder csv = new StringBuilder("sample_id,review_status,reason_code\r\n");
    current.forEach(
        (id, value) -> csv.append(Reports.csvRow(List.of(id, value.status(), value.reason()))));
    Reports.writeText(path, csv);
  }

  private static BufferedImage rgb(BufferedImage image) {
    if (image.getType() == BufferedImage.TYPE_INT_RGB) {
      return image;
    }
    var output = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
    boolean grayscale =
        image.getColorModel().getNumColorComponents() == 1
            && !(image.getColorModel() instanceof java.awt.image.IndexColorModel);
    for (int y = 0; y < image.getHeight(); y++) {
      for (int x = 0; x < image.getWidth(); x++) {
        int color = image.getRGB(x, y);
        if (grayscale) {
          int intensity = Math.min(255, image.getRaster().getSample(x, y, 0));
          color = intensity * 0x010101;
        }
        output.setRGB(x, y, color);
      }
    }
    return output;
  }

  private static BufferedImage orient(BufferedImage image, int orientation) {
    if (orientation == 1) return image;
    int w = image.getWidth(), h = image.getHeight();
    boolean swap = orientation >= 5 && orientation <= 8;
    var out = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        int dx = x, dy = y;
        switch (orientation) {
          case 2 -> dx = w - 1 - x;
          case 3 -> {
            dx = w - 1 - x;
            dy = h - 1 - y;
          }
          case 4 -> dy = h - 1 - y;
          case 5 -> {
            dx = y;
            dy = x;
          }
          case 6 -> {
            dx = h - 1 - y;
            dy = x;
          }
          case 7 -> {
            dx = h - 1 - y;
            dy = w - 1 - x;
          }
          case 8 -> {
            dx = y;
            dy = w - 1 - x;
          }
          default -> {}
        }
        out.setRGB(dx, dy, image.getRGB(x, y));
      }
    return out;
  }
}
