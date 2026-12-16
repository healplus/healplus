package br.org.redisus.heal.offline;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

public final class OfflineTools {
  static final JsonMapper JSON = JsonMapper.builder()
      .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
      .build();
  private static final String DEFAULT_TAXONOMY = "ml/configs/tissue_taxonomy_v0.json";
  private static final String DEFAULT_MASK_REVIEW = "ml/outputs/mask_review/review_status.csv";
  private static final String ALLOW_PREVIEWS = "allow-local-clinical-previews";
  private static final String USAGE = """
      Comandos disponíveis:
        fetch-artifact --uri URI --output ARQUIVO --sha256 HASH [--max-bytes N]
        audit-classification [--root DIR] [--output JSON] [--near-duplicate-distance N]
          [--fail-on-cross-label-conflict]
        validate-masks [--manifest JSONL] [--min-positive-ratio N] [--max-positive-ratio N]
        verify-yolo-dataset --root DIR [--classes N] [--include-test]
        evaluate-segmentation --ground-truth DIR --predictions DIR [--output JSON]
        audit-segmentation-dataset --dataset-root DIR [--image-dir DIR] [--mask-dir DIR]
          [--manifest ARQUIVO] [--taxonomy JSON] [--output-dir DIR] [--fail-on-blockers]
        review-segmentation-masks --dataset-root DIR --allow-local-clinical-previews
          [--image-dir DIR] [--mask-dir DIR] [--manifest ARQUIVO] [--taxonomy JSON]
          [--contact-sheet PNG] [--review-csv CSV] [--max-samples N] [--alpha N]
        vendor-fhir-schema [--archive ZIP] [--output JSON]
        evaluate-annotation-agreement --dataset-root DIR --manifest ARQUIVO
          [--taxonomy JSON] [--output-dir DIR] [--fail-on-invalid-pairs]
        create-multiclass-folds --dataset-root DIR --manifest ARQUIVO
          [--taxonomy JSON] [--folds N] [--seed N] [--output-dir DIR]
        setup-dataset-structure [--root DIR] [--no-test]
        prepare-dataset --images DIR --masks DIR --dataset-name NOME --license TEXTO
          [--split NOME] [--output JSONL]
        preprocess-experiment --input DIR [--output DIR] [--skip-ai] [--max-images N]
        convert-lutseg-mask --input PNG --output PNG --accept-research-only
        prepare-co2wounds-v2 [--root DIR] [--output-dir DIR] [--val-ratio N] [--seed N]
          [--accept-non-commercial-research-license]
      """;

  private OfflineTools() {}

  public static void main(String[] args) {
    var out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
    System.exit(run(args, out, System.err));
  }

  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length == 0 || args[0].equals("--help") || (args.length == 2 && args[1].equals("--help"))) {
      out.print(USAGE);
      return 0;
    }
    try {
      return switch (args[0]) {
        case "fetch-artifact" -> fetch(Options.parse(args, Set.of("uri", "output", "sha256", "max-bytes"), Set.of()));
        case "audit-classification" -> audit(Options.parse(args,
            Set.of("root", "output", "near-duplicate-distance"), Set.of("fail-on-cross-label-conflict")), out);
        case "validate-masks" -> validate(Options.parse(args,
            Set.of("manifest", "min-positive-ratio", "max-positive-ratio"), Set.of()), out);
        case "evaluate-segmentation" -> evaluate(Options.parse(args,
            Set.of("ground-truth", "predictions", "output"), Set.of()), out);
        case "verify-yolo-dataset" -> verifyYolo(Options.parse(args,
            Set.of("root", "classes"), Set.of("include-test")), out);
        case "audit-segmentation-dataset" -> auditSegmentation(Options.parse(args,
            Set.of("dataset-root", "image-dir", "mask-dir", "manifest", "taxonomy", "output-dir"),
            Set.of("fail-on-blockers")), out);
        case "review-segmentation-masks" -> reviewMasks(Options.parse(args,
            Set.of("dataset-root", "image-dir", "mask-dir", "manifest", "taxonomy",
                "contact-sheet", "review-csv", "max-samples", "alpha"), Set.of(ALLOW_PREVIEWS)), out);
        case "vendor-fhir-schema" -> vendor(Options.parse(args, Set.of("archive", "output"), Set.of()), out);
        case "evaluate-annotation-agreement" -> agreement(Options.parse(args,
            Set.of("dataset-root", "manifest", "taxonomy", "output-dir"), Set.of("fail-on-invalid-pairs")), out);
        case "create-multiclass-folds" -> folds(Options.parse(args,
            Set.of("dataset-root", "manifest", "taxonomy", "output-dir", "folds", "seed"), Set.of()), out);
        case "setup-dataset-structure" -> setup(Options.parse(args, Set.of("root"), Set.of("no-test")), out);
        case "prepare-dataset" -> prepare(Options.parse(args,
            Set.of("images", "masks", "dataset-name", "license", "split", "output"), Set.of()), out);
        case "preprocess-experiment" -> preprocess(Options.parse(args,
            Set.of("input", "output", "max-images"), Set.of("skip-ai")), out);
        case "convert-lutseg-mask" -> convertLutsegMask(Options.parse(args,
            Set.of("input", "output"), Set.of(LutsegMaskAdapter.ACCEPT_RESEARCH_ONLY)), out);
        case "prepare-co2wounds-v2" -> prepareCo2Wounds(Options.parse(args,
            Set.of("root", "output-dir", "val-ratio", "seed"),
            Set.of("accept-non-commercial-research-license")), out);
        default -> throw new ToolException("Comando desconhecido. Consulte --help.");
      };
    } catch (ToolException failure) {
      err.println(failure.getMessage());
    } catch (IOException | JacksonException | InvalidPathException failure) {
      err.println("Não foi possível ler ou gravar os arquivos. Verifique o formato e as permissões.");
    }
    return 1;
  }

  private static int fetch(Options options) throws IOException {
    ArtifactFetcher.fetch(options.required("uri"), Path.of(options.required("output")),
        options.required("sha256"), options.integer("max-bytes", 2L * 1024 * 1024 * 1024));
    return 0;
  }

  private static int audit(Options options, PrintStream out) throws IOException {
    long distance = options.integer("near-duplicate-distance", 3);
    if (distance < 0 || distance > Long.SIZE) {
      throw new ToolException("--near-duplicate-distance deve estar entre 0 e 64.");
    }
    var report = ClassificationAudit.audit(Path.of(options.value("root", "dataset/medetec_consolidated")),
        (int) distance);
    Reports.write(Path.of(options.value("output", "ml/outputs/dataset_audits/medetec_classification_audit.json")),
        report);
    Reports.print(out, Map.of("files", report.files(),
        "cross_label_exact_conflict_groups", report.crossLabelExactConflictGroups(),
        "near_duplicate_pairs", report.nearDuplicatePairs()));
    return options.has("fail-on-cross-label-conflict") && report.crossLabelExactConflictGroups() > 0 ? 2 : 0;
  }

  private static int validate(Options options, PrintStream out) throws IOException {
    double min = options.decimal("min-positive-ratio", 0.0005);
    double max = options.decimal("max-positive-ratio", 0.80);
    if (!Double.isFinite(min) || !Double.isFinite(max) || min < 0 || max > 1 || min > max) {
      throw new ToolException("Os limites de proporção devem estar em ordem e entre 0 e 1.");
    }
    var report = MaskValidation.validate(Path.of(options.value("manifest", "ml/datasets/manifest.jsonl")), min, max);
    Reports.print(out, report);
    return report.failures() == 0 ? 0 : 1;
  }

  private static int evaluate(Options options, PrintStream out) throws IOException {
    var report = SegmentationEvaluation.evaluate(Path.of(options.required("ground-truth")),
        Path.of(options.required("predictions")));
    Reports.write(Path.of(options.value("output", "ml/outputs/segmentation_metrics.json")), report);
    Reports.print(out, Map.of("matched", report.matched(), "missing", report.missing(), "micro", report.micro()));
    return 0;
  }

  private static int verifyYolo(Options options, PrintStream out) throws IOException {
    long classes = options.integer("classes", 1);
    if (classes < 1 || classes > Integer.MAX_VALUE) {
      throw new ToolException("Informe um número positivo de classes em --classes.");
    }
    var report = YoloDatasetVerification.verify(Path.of(options.required("root")), (int) classes,
        options.has("include-test"));
    Reports.print(out, report);
    return report.valid() ? 0 : 2;
  }

  private static int auditSegmentation(Options options, PrintStream out) throws IOException {
    Path taxonomy = Path.of(options.value("taxonomy", DEFAULT_TAXONOMY));
    Path manifest = options.has("manifest") ? Path.of(options.required("manifest")) : null;
    Path output = Path.of(options.value("output-dir", "ml/outputs/segmentation_audit"));
    var discovery = segmentationSamples(options, manifest);
    protectSegmentationInputs(SegmentationAuditOutputs.paths(output), discovery, options, manifest, taxonomy);
    var report = SegmentationDatasetAudit.audit(discovery, MaskTaxonomy.load(taxonomy));
    var files = SegmentationAuditOutputs.write(output, report);
    var blockers = (List<?>) report.get("release_blockers");
    Reports.print(out, Map.of("summary", report.get("summary"), "release_blockers", blockers, "outputs", files));
    return options.has("fail-on-blockers") && !blockers.isEmpty() ? 2 : 0;
  }

  private static int reviewMasks(Options options, PrintStream out) throws IOException {
    if (!options.has(ALLOW_PREVIEWS)) {
      throw new ToolException("Confirme o uso de um dispositivo local autorizado com --" + ALLOW_PREVIEWS + ".");
    }
    long count = options.integer("max-samples", 20);
    double alpha = options.decimal("alpha", 0.45);
    if (count < 1 || count > Integer.MAX_VALUE || !Double.isFinite(alpha) || alpha < 0 || alpha > 1) {
      throw new ToolException("--max-samples deve ser positivo e --alpha deve estar entre 0 e 1.");
    }
    Path taxonomy = Path.of(options.value("taxonomy", DEFAULT_TAXONOMY));
    Path manifest = options.has("manifest") ? Path.of(options.required("manifest")) : null;
    Path sheet = options.has("contact-sheet") ? Path.of(options.required("contact-sheet")) : null;
    Path decisions = Path.of(options.value("review-csv", DEFAULT_MASK_REVIEW));
    var discovery = segmentationSamples(options, manifest);
    protectSegmentationInputs(List.of(sheet == null ? decisions : sheet), discovery, options, manifest, taxonomy);
    var result = SegmentationMaskReview.review(discovery, MaskTaxonomy.load(taxonomy), (int) count, alpha, sheet, decisions);
    Reports.print(out, Map.of("prepared", result.prepared(), "invalid", result.invalid()));
    return 0;
  }

  private static SegmentationSamples.Discovery segmentationSamples(Options options, Path manifest) throws IOException {
    return SegmentationSamples.discover(Path.of(options.required("dataset-root")), options.value("image-dir", "images"),
        options.value("mask-dir", "masks"), manifest);
  }

  private static void protectSegmentationInputs(List<Path> outputs, SegmentationSamples.Discovery discovery,
      Options options, Path manifest, Path taxonomy) throws IOException {
    var inputs = new HashSet<Path>();
    inputs.add(taxonomy.toAbsolutePath().normalize());
    if (manifest != null) {
      inputs.add(manifest.toAbsolutePath().normalize());
    }
    var sourceDirectories = new HashSet<Path>();
    if (manifest == null) {
      Path root = Path.of(options.required("dataset-root"));
      for (String source : List.of(options.value("image-dir", "images"), options.value("mask-dir", "masks"))) {
        Path path = root.resolve(source).toAbsolutePath().normalize();
        sourceDirectories.add(path);
        if (Files.isDirectory(path)) {
          sourceDirectories.add(path.toRealPath());
        }
      }
    }
    for (var sample : discovery.samples()) {
      inputs.add(sample.imagePath().toAbsolutePath().normalize());
      if (sample.maskPath() != null) {
        inputs.add(sample.maskPath().toAbsolutePath().normalize());
      }
    }
    for (Path output : outputs) {
      Path target = output.toAbsolutePath().normalize();
      Path parent = target.getParent();
      Path physical = parent != null && Files.isDirectory(parent) ? parent.toRealPath().resolve(target.getFileName()) : target;
      if (inputs.contains(target) || sourceDirectories.stream().anyMatch(path -> physical.startsWith(path)
          || target.startsWith(path))) {
        throw new ToolException("Use caminhos diferentes para os dados de entrada e os arquivos de saída.");
      }
      if (Files.exists(target)) {
        for (Path input : inputs) {
          if (Files.exists(input) && Files.isSameFile(target, input)) {
            throw new ToolException("Use caminhos diferentes para os dados de entrada e os arquivos de saída.");
          }
        }
      }
    }
  }

  private static int vendor(Options options, PrintStream out) throws IOException {
    int count = FhirSchemaVendor.vendor(options.value("archive", null),
        Path.of(options.value("output", "heal_plus_redisus/config/fhir-export.schema.json")));
    out.printf("%d definições oficiais do FHIR R4 com SHA-256 verificado.%n", count);
    return 0;
  }

  private static int agreement(Options options, PrintStream out) throws IOException {
    var taxonomy = MaskTaxonomy.load(Path.of(options.value("taxonomy", DEFAULT_TAXONOMY)));
    var report = AnnotationAgreement.evaluate(Path.of(options.required("dataset-root")),
        Path.of(options.required("manifest")), taxonomy);
    var files = AnnotationAgreement.write(Path.of(options.value("output-dir", "ml/outputs/annotation_agreement")), report);
    Reports.print(out, Map.of("summary", report.summary(), "blockers", report.blockers(), "outputs", files));
    return options.has("fail-on-invalid-pairs") && !report.blockers().isEmpty() ? 2 : 0;
  }

  private static int folds(Options options, PrintStream out) throws IOException {
    var taxonomy = MaskTaxonomy.load(Path.of(options.value("taxonomy", DEFAULT_TAXONOMY)));
    long count = options.integer("folds", 5);
    if (count < 2 || count > Integer.MAX_VALUE) {
      throw new ToolException("Informe um número de folds entre 2 e " + Integer.MAX_VALUE + ".");
    }
    BigInteger seed;
    try {
      seed = new BigInteger(options.value("seed", "42"));
    } catch (NumberFormatException failure) {
      throw new ToolException("Informe um inteiro para --seed.");
    }
    var report = GroupedFolds.create(Path.of(options.required("dataset-root")), Path.of(options.required("manifest")),
        taxonomy, (int) count, seed);
    var files = GroupedFolds.write(Path.of(options.value("output-dir", "ml/outputs/multiclass_folds")), report);
    Reports.print(out, Map.of("summary", report.summary(), "warnings", report.warnings(), "outputs", files));
    return 0;
  }

  private static int setup(Options options, PrintStream out) throws IOException {
    TrainingLayout.create(Path.of(options.value("root", "dataset")), !options.has("no-test"));
    out.println("Estrutura de datasets YOLO e U-Net criada.");
    return 0;
  }

  private static int prepare(Options options, PrintStream out) throws IOException {
    var counts = BinaryDatasetManifest.write(Path.of(options.required("images")), Path.of(options.required("masks")),
        Path.of(options.value("output", "ml/datasets/manifest.jsonl")), options.required("dataset-name"),
        options.required("license"), options.value("split", "unsplit"));
    Reports.print(out, counts);
    return 0;
  }

  private static int preprocess(Options options, PrintStream out) throws IOException {
    long max = options.integer("max-images", Integer.MAX_VALUE);
    if (max < 0 || max > Integer.MAX_VALUE) {
      throw new ToolException("Informe um limite de imagens entre zero e " + Integer.MAX_VALUE + ".");
    }
    int processed = PreprocessingExperiment.run(Path.of(options.required("input")),
        Path.of(options.value("output", "outputs/preprocessing_experiments")), options.has("skip-ai"), (int) max);
    Reports.print(out, Map.of("processed_images", processed));
    return 0;
  }

  private static int convertLutsegMask(Options options, PrintStream out) throws IOException {
    if (!options.has(LutsegMaskAdapter.ACCEPT_RESEARCH_ONLY)) {
      throw new ToolException("Confirme o uso experimental com --" + LutsegMaskAdapter.ACCEPT_RESEARCH_ONLY + ".");
    }
    var summary = LutsegMaskAdapter.convert(
        Path.of(options.required("input")), Path.of(options.required("output")));
    Reports.print(out, summary);
    return 0;
  }

  private static int prepareCo2Wounds(Options options, PrintStream out) throws IOException {
    var result = Co2WoundsPreparation.prepare(
        Path.of(options.value("root", "data/external/co2wounds-v2")),
        Path.of(options.value("output-dir", "ml/datasets")),
        options.decimal("val-ratio", 0.20), options.value("seed", "42"),
        options.has("accept-non-commercial-research-license"));
    Reports.print(out, result.summary());
    return 0;
  }

  private record Options(Map<String, String> values) {

    static Options parse(String[] args, Set<String> valued, Set<String> flags) {
      var values = new HashMap<String, String>();
      for (int i = 1; i < args.length; i++) {
        String option = args[i];
        if (!option.startsWith("--")) {
          throw invalidOption();
        }
        int equals = option.indexOf('=');
        String name = option.substring(2, equals < 0 ? option.length() : equals);
        if (values.containsKey(name)) {
          throw invalidOption();
        }
        if (valued.contains(name)) {
          String value = equals >= 0 ? option.substring(equals + 1) : i + 1 < args.length ? args[++i] : "";
          if (value.isBlank() || (equals < 0 && value.startsWith("--"))) {
            throw new ToolException("Informe um valor para --" + name + ".");
          }
          values.put(name, value);
        } else if (equals < 0 && flags.contains(name)) {
          values.put(name, "");
        } else {
          throw invalidOption();
        }
      }
      return new Options(values);
    }

    private static ToolException invalidOption() {
      return new ToolException("Opção desconhecida ou repetida. Consulte --help.");
    }

    boolean has(String name) {
      return values.containsKey(name);
    }

    String value(String name, String fallback) {
      return values.getOrDefault(name, fallback);
    }

    String required(String name) {
      if (!has(name)) {
        throw new ToolException("Informe --" + name + ".");
      }
      return values.get(name);
    }

    long integer(String name, long fallback) {
      try {
        return Long.parseLong(value(name, Long.toString(fallback)));
      } catch (NumberFormatException failure) {
        throw new ToolException("Informe um inteiro para --" + name + ".");
      }
    }

    double decimal(String name, double fallback) {
      try {
        return Double.parseDouble(value(name, Double.toString(fallback)));
      } catch (NumberFormatException failure) {
        throw new ToolException("Informe um número para --" + name + ".");
      }
    }
  }
}
