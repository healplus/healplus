package br.org.redisus.heal.gateway.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A SMART App Launch resource scope, v1 ({@code patient/Observation.read}) or v2 ({@code
 * patient/Observation.rs}). Granular v2 scopes with query parameters are not granted: the gateway
 * cannot enforce arbitrary search filters, so it fails closed.
 */
public record SmartScope(Context context, String resourceType, Set<Interaction> interactions) {

  public enum Context {
    PATIENT,
    USER,
    SYSTEM
  }

  public enum Interaction {
    CREATE('c'),
    READ('r'),
    UPDATE('u'),
    DELETE('d'),
    SEARCH('s');

    private final char letter;

    Interaction(char letter) {
      this.letter = letter;
    }

    char letter() {
      return letter;
    }
  }

  private static final Pattern SCOPE =
      Pattern.compile("^(patient|user|system)/(\\*|[A-Z][A-Za-z]{1,63})\\.(read|write|\\*|c?r?u?d?s?)$");

  public boolean grants(String type, Interaction interaction) {
    return ("*".equals(resourceType) || resourceType.equals(type)) && interactions.contains(interaction);
  }

  public static List<SmartScope> parse(Collection<String> rawScopes) {
    List<SmartScope> scopes = new ArrayList<>();
    for (String raw : rawScopes) {
      if (raw == null) {
        continue;
      }
      Matcher matcher = SCOPE.matcher(raw.trim());
      if (!matcher.matches() || matcher.group(3).isEmpty()) {
        continue;
      }
      Context context = Context.valueOf(matcher.group(1).toUpperCase(java.util.Locale.ROOT));
      scopes.add(new SmartScope(context, matcher.group(2), interactions(matcher.group(3))));
    }
    return List.copyOf(scopes);
  }

  private static Set<Interaction> interactions(String permission) {
    return switch (permission) {
      case "read" -> EnumSet.of(Interaction.READ, Interaction.SEARCH);
      case "write" -> EnumSet.of(Interaction.CREATE, Interaction.UPDATE, Interaction.DELETE);
      case "*" -> EnumSet.allOf(Interaction.class);
      default -> {
        EnumSet<Interaction> set = EnumSet.noneOf(Interaction.class);
        for (Interaction interaction : Interaction.values()) {
          if (permission.indexOf(interaction.letter()) >= 0) {
            set.add(interaction);
          }
        }
        yield set;
      }
    };
  }
}
