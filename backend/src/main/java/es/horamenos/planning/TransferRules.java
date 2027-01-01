package es.horamenos.planning;

import java.text.Normalizer;
import java.util.Locale;

import static es.horamenos.planning.PlanningModels.*;

/** Minutos mínimos necesarios para enlazar dos servicios en la misma isla. */
record TransferRules(int modeChangeMinutes, int sameModeMinutes) {

    int minutesBetween(Service previous, Service next) {
        if (previous.arrivalTerminal().equalsIgnoreCase(next.departureTerminal())) {
            return next.mode() == Mode.FLIGHT ? 60 : 20;
        }
        if (previous.destination() == null) {
            return previous.mode() != next.mode() ? modeChangeMinutes : sameModeMinutes;
        }
        return betweenTerminals(normalize(previous.arrivalTerminal()), normalize(next.departureTerminal()));
    }

    private static int betweenTerminals(String from, String to) {
        if (connects(from, to, "corralejo", "morro jable")) return 120;
        if (connects(from, to, "los cristianos", "santa cruz")) return 90;
        if (connects(from, to, "agaete", "las palmas")) return 90;
        boolean fromAirport = isAirport(from);
        if (fromAirport != isAirport(to)) return 120;
        return fromAirport ? 60 : 90;
    }

    private static boolean connects(String from, String to, String one, String other) {
        return (from.contains(one) && to.contains(other)) || (from.contains(other) && to.contains(one));
    }

    private static boolean isAirport(String terminal) {
        return terminal.matches(".*\\b(tfn|tfs|lpa|fue|ace|spc|gmz|vde)\\b.*")
            || terminal.contains("aeropuerto") || terminal.equals("gran canaria");
    }

    private static String normalize(String terminal) {
        return terminal == null ? "" : Normalizer.normalize(terminal, Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
