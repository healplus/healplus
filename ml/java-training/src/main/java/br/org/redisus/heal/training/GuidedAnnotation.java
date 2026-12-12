package br.org.redisus.heal.training;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.*;

/** Local review window. Closing never approves a mask or starts an incomplete training stage. */
final class GuidedAnnotation {
  private final GuidedWorkspace workspace;
  private final List<String> order;
  private final int target;
  private final JDialog dialog =
      new JDialog((Frame) null, "Heal+ · Revisão local de máscaras", true);
  private final JLabel status = new JLabel(), feedback = new JLabel(" ");
  private final Canvas source = new Canvas(), binary = new Canvas(), overlay = new Canvas();
  private GuidedWorkspace.Item item;
  private GuidedMask mask;
  private boolean erase, reviewed;
  private int index;

  static Path choose() throws Exception {
    return onDesktop(
        () -> {
          var chooser = new JFileChooser();
          chooser.setDialogTitle("Selecione a pasta autorizada de imagens");
          chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
          if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION)
            throw new IOException("Pasta não selecionada.");
          return chooser.getSelectedFile().toPath();
        });
  }

  static void run(GuidedWorkspace workspace, int target, boolean suggestions) throws Exception {
    if (workspace.approvedCount() >= target) return;
    onDesktop(
        () -> {
          var review = new GuidedAnnotation(workspace, target, suggestions);
          try {
            review.load();
            review.dialog.setVisible(true);
          } finally {
            review.dialog.dispose();
          }
          return true;
        });
  }

  private static <T> T onDesktop(java.util.concurrent.Callable<T> action) throws Exception {
    if (GraphicsEnvironment.isHeadless())
      throw new TrainingFailure(
          "A revisão exige uma sessão gráfica local. Para dados já revisados, use train-guided.");
    var task = new FutureTask<>(action);
    if (SwingUtilities.isEventDispatchThread()) task.run();
    else SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private GuidedAnnotation(GuidedWorkspace workspace, int target, boolean suggestions) {
    this.workspace = workspace;
    this.target = target;
    var items = new ArrayList<>(workspace.items());
    if (suggestions)
      items.sort(
          Comparator.comparing(
                  (GuidedWorkspace.Item i) -> !i.status().equals("pseudo_pending_review"))
              .thenComparingDouble(
                  i ->
                      ((Number) workspace.record(i.id()).getOrDefault("pseudo_confidence", 1.0))
                          .doubleValue())
              .thenComparing(GuidedWorkspace.Item::id));
    order = items.stream().map(GuidedWorkspace.Item::id).toList();
    while (index < items.size() && items.get(index).status().equals("approved")) index++;
    var content = new JPanel(new BorderLayout(8, 8));
    content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
    var views = new JPanel(new GridLayout(1, 3, 8, 0));
    for (var view : List.of(source, binary, overlay)) {
      String name =
          view == source ? "Contorne a região" : view == binary ? "Máscara" : "Sobreposição";
      view.setBorder(BorderFactory.createTitledBorder(name));
      view.getAccessibleContext().setAccessibleName(name);
      views.add(view);
    }
    var buttons = new JPanel(new GridLayout(0, 4, 4, 4));
    action(buttons, "Adicionar", () -> mode(false), "INSERT", "PLUS", "ADD", "shift EQUALS");
    action(buttons, "Apagar", () -> mode(true), "E");
    action(
        buttons,
        "Desfazer",
        () -> {
          mask.undo();
          render();
        },
        "control Z",
        "BACK_SPACE");
    action(
        buttons,
        "Limpar",
        () -> {
          mask.clear();
          render();
        },
        "DELETE");
    action(buttons, "Anterior", () -> navigate(-1), "alt LEFT");
    action(buttons, "Pendente", () -> save(false), "N", "alt RIGHT");
    action(buttons, "Aprovar e próxima", () -> save(true), "A");
    action(buttons, "Sair", dialog::dispose, "Q", "ESCAPE");
    var bottom = new JPanel(new BorderLayout(0, 6));
    bottom.add(feedback, BorderLayout.NORTH);
    bottom.add(buttons, BorderLayout.CENTER);
    bottom.add(
        new JLabel(
            "Arraste para desenhar ou use as setas, Espaço para pontos e Enter para fechar o"
                + " contorno."),
        BorderLayout.SOUTH);
    content.add(status, BorderLayout.NORTH);
    content.add(views);
    content.add(bottom, BorderLayout.SOUTH);
    dialog.setContentPane(content);
    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
    var screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
    dialog.setSize(Math.min(screen.width, 1300), Math.min(screen.height, 700));
    dialog.setLocationRelativeTo(null);
    source.installDrawing();
  }

  private void action(JPanel panel, String text, Runnable handler, String... keys) {
    var button = new JButton(text);
    button.addActionListener(e -> handler.run());
    panel.add(button);
    for (var key : keys)
      panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), text);
    panel
        .getActionMap()
        .put(
            text,
            new AbstractAction() {
              public void actionPerformed(ActionEvent e) {
                handler.run();
              }
            });
  }

  private void mode(boolean erase) {
    this.erase = erase;
    render();
    source.requestFocusInWindow();
  }

  private void load() throws IOException {
    var next =
        workspace.items().stream()
            .filter(i -> i.id().equals(order.get(index)))
            .findFirst()
            .orElseThrow();
    BufferedImage image = br.org.redisus.heal.offline.MulticlassDatasetAccess.readRgb(next.image());
    var nextMask = GuidedMask.load(next, image);
    reviewed =
        (!Files.isRegularFile(next.humanMask()) && next.status().equals("pseudo_pending_review"))
            || "human_reviewed_pseudo".equals(workspace.record(next.id()).get("provenance"));
    item = next;
    mask = nextMask;
    source.image = image;
    source.points.clear();
    source.cursor = null;
    feedback.setText(reviewed ? "Sugestão do modelo. Confira e corrija antes de aprovar." : " ");
    render();
    SwingUtilities.invokeLater(source::requestFocusInWindow);
  }

  private void render() {
    binary.image = mask.display();
    overlay.image = AugmentationGrid.overlay(source.image, mask.pixels(), GuidedMask.COLORS);
    status.setText(
        "Imagem "
            + (index + 1)
            + " de "
            + order.size()
            + "     ·     "
            + workspace.approvedCount()
            + " de "
            + target
            + " aprovadas     ·     "
            + (erase ? "Apagar" : "Adicionar")
            + "     ·     "
            + (reviewed
                ? "Sugestão em revisão"
                : item.status().equals("approved") ? "Aprovada" : "Anotação manual"));
    dialog.repaint();
  }

  private void navigate(int offset) {
    int previous = index;
    index = Math.floorMod(index + offset, order.size());
    try {
      load();
    } catch (IOException | RuntimeException failure) {
      index = previous;
      feedback.setText("Não foi possível abrir a amostra. Confira a imagem e a máscara.");
    }
  }

  private void save(boolean approve) {
    if (!source.points.isEmpty()) {
      feedback.setText("Feche o contorno com Enter antes de continuar.");
      return;
    }
    try {
      workspace.saveHuman(
          item, mask.pixels(), approve, reviewed ? "human_reviewed_pseudo" : "human_manual");
      if (workspace.approvedCount() >= target) {
        dialog.dispose();
        return;
      }
      for (int n = 1; n <= order.size(); n++) {
        if (!"approved"
            .equals(workspace.record(order.get((index + n) % order.size())).get("status"))) {
          navigate(n);
          return;
        }
      }
    } catch (IOException | IllegalArgumentException | TrainingFailure failure) {
      feedback.setText(
          "Não foi possível salvar. Para aprovar, cubra de 0,05% a 95% da imagem. Confira também a"
              + " permissão de escrita.");
    }
  }

  private final class Canvas extends JPanel {
    private BufferedImage image;
    private final List<Point> points = new ArrayList<>();
    private Point cursor;

    private Rectangle boundsForImage() {
      var inset = getInsets();
      int w = Math.max(1, getWidth() - inset.left - inset.right),
          h = Math.max(1, getHeight() - inset.top - inset.bottom);
      double scale = Math.min((double) w / image.getWidth(), (double) h / image.getHeight());
      int width = Math.max(1, (int) Math.round(image.getWidth() * scale)),
          height = Math.max(1, (int) Math.round(image.getHeight() * scale));
      return new Rectangle(
          inset.left + (w - width) / 2, inset.top + (h - height) / 2, width, height);
    }

    private void append(MouseEvent e) {
      var b = boundsForImage();
      int x =
          Math.clamp((long) (e.getX() - b.x) * image.getWidth() / b.width, 0, image.getWidth() - 1);
      int y =
          Math.clamp(
              (long) (e.getY() - b.y) * image.getHeight() / b.height, 0, image.getHeight() - 1);
      var p = new Point(x, y);
      if (points.isEmpty() || !points.getLast().equals(p)) points.add(p);
      repaint();
    }

    private void finish() {
      boolean changed = mask.trace(points, erase);
      points.clear();
      feedback.setText(
          changed
              ? "Contorno aplicado. Confira a sobreposição."
              : "Desenhe um contorno com pelo menos três pontos.");
      render();
    }

    private void installDrawing() {
      setFocusable(true);
      var draw =
          new MouseAdapter() {
            public void mousePressed(MouseEvent e) {
              if (SwingUtilities.isLeftMouseButton(e) && boundsForImage().contains(e.getPoint())) {
                requestFocusInWindow();
                cursor = null;
                points.clear();
                append(e);
              }
            }

            public void mouseDragged(MouseEvent e) {
              if (!points.isEmpty() && SwingUtilities.isLeftMouseButton(e)) append(e);
            }

            public void mouseReleased(MouseEvent e) {
              if (!points.isEmpty() && SwingUtilities.isLeftMouseButton(e)) {
                append(e);
                finish();
              }
            }
          };
      addMouseListener(draw);
      addMouseMotionListener(draw);
      addKeyListener(
          new KeyAdapter() {
            public void keyPressed(KeyEvent e) {
              if (e.isAltDown() || e.isControlDown()) return;
              if (cursor == null) cursor = new Point(image.getWidth() / 2, image.getHeight() / 2);
              int step = e.isShiftDown() ? 10 : 1;
              switch (e.getKeyCode()) {
                case KeyEvent.VK_LEFT -> cursor.x -= step;
                case KeyEvent.VK_RIGHT -> cursor.x += step;
                case KeyEvent.VK_UP -> cursor.y -= step;
                case KeyEvent.VK_DOWN -> cursor.y += step;
                case KeyEvent.VK_SPACE -> points.add(new Point(cursor));
                case KeyEvent.VK_ENTER -> finish();
                default -> {
                  return;
                }
              }
              cursor.x = Math.clamp(cursor.x, 0, image.getWidth() - 1);
              cursor.y = Math.clamp(cursor.y, 0, image.getHeight() - 1);
              e.consume();
              repaint();
            }
          });
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (image == null) return;
      Rectangle b = boundsForImage();
      graphics.drawImage(image, b.x, b.y, b.width, b.height, null);
      graphics.setColor(erase ? Color.ORANGE : Color.CYAN);
      Point previous = null;
      for (Point p : points) {
        var q = project(p, b);
        if (previous != null) graphics.drawLine(previous.x, previous.y, q.x, q.y);
        else graphics.fillOval(q.x - 2, q.y - 2, 5, 5);
        previous = q;
      }
      if (cursor != null) {
        var p = project(cursor, b);
        graphics.drawLine(p.x - 6, p.y, p.x + 6, p.y);
        graphics.drawLine(p.x, p.y - 6, p.x, p.y + 6);
      }
    }

    private Point project(Point p, Rectangle b) {
      return new Point(
          b.x + (int) ((long) p.x * b.width / image.getWidth()),
          b.y + (int) ((long) p.y * b.height / image.getHeight()));
    }
  }
}
